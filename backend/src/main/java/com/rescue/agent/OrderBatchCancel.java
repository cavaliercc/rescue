package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.util.PlatformTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 批量取消测试单：先挑出候选订单，逐单走 {@link OrderClosing} 的「取消订单」预检（客服账号 agentStaffCancel），
 * 一张确认卡列出要取消的和跳过的，确认后逐单执行，单个失败不打断整批。
 *
 * <p>候选三种来源：
 * <ul>
 *   <li>{@code caseIds}：用户直接给的单号；</li>
 *   <li>{@code agent}（默认）：AI助手 create_orders 建的单，从操作记录（{@link ActionLog}）里按确认日期找——最安全，
 *       不会碰到平台上别人的单；</li>
 *   <li>{@code platform}：平台订单列表按报案日期找（可按来源机构过滤），能覆盖多订单发起页等别处建的单。</li>
 * </ul>
 * 已结束（36 / 38 / 40）的单自然跳过；本系统还有模拟在跑 / 暂停的单默认跳过（可能是别人正在用），要取消得明确说。
 */
@Slf4j
@Component
public class OrderBatchCancel {

    static final int MAX_ORDERS = 30;
    /** 平台列表最多翻这么多行找候选 */
    static final int MAX_SCAN = 300;
    private static final Pattern CREATED = Pattern.compile("订单号 (\\d{13})");
    private static final Set<Integer> ENDED = Set.of(36, 38, 40);

    private final OrderClosing closing;
    private final ActionLog actionLog;
    private final ExternalOrderController orders;
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "batch-cancel");
        t.setDaemon(true);
        return t;
    });

    public OrderBatchCancel(OrderClosing closing, ActionLog actionLog, ExternalOrderController orders) {
        this.closing = closing;
        this.actionLog = actionLog;
        this.orders = orders;
    }

    public record Params(List<String> caseIds, String source, String beginDate, String endDate, Integer caseFromOrgId,
                         boolean includeRunning, String reason, String subReason, String remark) {
    }

    public record Skip(String caseId, String why) {
    }

    public record Plan(String scope, List<OrderClosing.Plan> cancel, List<Skip> skipped, boolean truncated) {

        public String title() {
            return "批量取消 " + cancel.size() + " 单";
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("范围：" + scope);
            OrderClosing.Plan first = cancel.get(0);
            lines.add("用客服账号逐单整单取消，订单变「已取消」就结束了，平台上改了回不去。原因：" + first.reason().label()
                    + (first.subReason() == null ? "" : " / " + first.subReason().label()) + "；备注：" + first.remark());
            lines.add("要取消 " + cancel.size() + " 单：");
            for (OrderClosing.Plan p : cancel) {
                lines.add("· " + p.caseId() + "（" + p.statusName() + "）"
                        + (p.workId() == null ? "" : "，技师 " + p.techName() + " 的任务一起结束")
                        + (p.localTasks().isEmpty() ? "" : "，同时停掉本系统模拟 " + String.join("、", p.localTasks())));
            }
            if (truncated) lines.add("⚠ 一次最多 " + MAX_ORDERS + " 单，剩下的取消完再说一次");
            if (!skipped.isEmpty()) {
                lines.add("跳过 " + skipped.size() + " 单：");
                for (Skip s : skipped.subList(0, Math.min(15, skipped.size()))) lines.add("· " + s.caseId() + "：" + s.why());
                if (skipped.size() > 15) lines.add("· …另有 " + (skipped.size() - 15) + " 单");
            }
            return String.join("\n", lines);
        }
    }

    // ── 预检 ────────────────────────────────────────────────────

    public Plan plan(Params p) {
        String scope;
        List<String> ids;
        List<Skip> skipped = new ArrayList<>();
        if (p.caseIds() != null && !p.caseIds().isEmpty()) {
            ids = new ArrayList<>(new LinkedHashSet<>(p.caseIds().stream().map(String::trim).filter(s -> !s.isEmpty()).toList()));
            scope = "指定的 " + ids.size() + " 个单号";
        } else {
            LocalDate today = PlatformTime.now().toLocalDate();
            LocalDate begin = date(p.beginDate(), today);
            LocalDate end = date(p.endDate(), begin.isAfter(today) ? begin : today);
            if (end.isBefore(begin)) throw new IllegalArgumentException("结束日期早于开始日期");
            String range = begin.equals(end) ? begin.toString() : begin + " ~ " + end;
            if ("platform".equals(p.source())) {
                ids = fromPlatform(begin, end, p.caseFromOrgId(), skipped);
                scope = "平台上报案日期 " + range + (p.caseFromOrgId() == null ? "" : "、来源机构 " + p.caseFromOrgId()) + " 还没结束的单";
            } else {
                ids = fromActionLog(begin, end);
                scope = "AI助手在 " + range + " 建的单（操作记录里的 create_orders）";
            }
        }
        if (ids.isEmpty() && skipped.isEmpty()) throw new IllegalStateException(scope + "：一单都没有");

        // 逐单预检（查单 + 救援任务 + 原因字典），4 路并发
        List<CompletableFuture<Object>> checks = new ArrayList<>();
        for (String id : ids) {
            checks.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return closing.plan(OrderClosing.Kind.CANCEL_ORDER, id, p.reason(), p.remark(), p.subReason());
                } catch (IllegalArgumentException e) {
                    throw e; // 原因 / 单号写错：整批都一样，直接报
                } catch (RuntimeException e) {
                    return new Skip(id, e.getMessage());
                }
            }, pool));
        }
        List<OrderClosing.Plan> cancel = new ArrayList<>();
        for (CompletableFuture<Object> f : checks) {
            Object r;
            try {
                r = f.join();
            } catch (java.util.concurrent.CompletionException e) {
                if (e.getCause() instanceof RuntimeException re) throw re;
                throw e;
            }
            if (r instanceof Skip s) {
                skipped.add(new Skip(s.caseId(), shortWhy(s.why())));
            } else {
                OrderClosing.Plan plan = (OrderClosing.Plan) r;
                if (!plan.localTasks().isEmpty() && !p.includeRunning()) {
                    skipped.add(new Skip(plan.caseId(), "本系统模拟 " + String.join("、", plan.localTasks())
                            + " 还在跑 / 暂停中（可能有人在用），要一起取消就说「包括在跑的」"));
                } else {
                    cancel.add(plan);
                }
            }
        }
        if (cancel.isEmpty()) {
            throw new IllegalStateException(scope + "：没有可取消的单（" + skipped.size() + " 单都跳过了）："
                    + String.join("；", skipped.stream().limit(10).map(s -> s.caseId() + " " + s.why()).toList()));
        }
        boolean truncated = cancel.size() > MAX_ORDERS;
        return new Plan(scope, truncated ? List.copyOf(cancel.subList(0, MAX_ORDERS)) : List.copyOf(cancel), skipped, truncated);
    }

    /** 操作记录里 create_orders 成功的结果，按确认日期（北京时间）过滤 */
    List<String> fromActionLog(LocalDate begin, LocalDate end) {
        Set<String> ids = new LinkedHashSet<>();
        for (int page = 1; page <= 10; page++) {
            Map<String, Object> res = actionLog.list(null, "create_orders", "done", null, page, 100);
            if (Boolean.FALSE.equals(res.get("persistent"))) {
                throw new IllegalStateException("操作记录表不可用，找不到 AI助手建过哪些单；直接说单号，或按平台报案日期找（source=platform）");
            }
            List<?> rows = res.get("rows") instanceof List<?> l ? l : List.of();
            boolean older = false;
            for (Object o : rows) {
                if (!(o instanceof Map<?, ?> r)) continue;
                String at = String.valueOf(r.get("createdAt"));
                LocalDate day = at.length() >= 10 ? LocalDate.parse(at.substring(0, 10)) : null;
                if (day == null || day.isAfter(end)) continue;
                if (day.isBefore(begin)) {
                    older = true;
                    continue;
                }
                Matcher m = CREATED.matcher(String.valueOf(r.get("result")));
                while (m.find()) ids.add(m.group(1));
            }
            if (older || rows.size() < 100) break;
        }
        return new ArrayList<>(ids);
    }

    /** 平台订单列表（报案日期），已结束的直接跳过不再逐单查 */
    List<String> fromPlatform(LocalDate begin, LocalDate end, Integer fromOrg, List<Skip> skipped) {
        List<String> ids = new ArrayList<>();
        int size = 50;
        for (int start = 0; start < MAX_SCAN; start += size) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("beginDate", begin.toString());
            body.put("endDate", end.toString());
            body.put("startRow", start);
            body.put("maxSize", size);
            if (fromOrg != null) body.put("caseFromOrgId", fromOrg);
            List<Object> rows = RescueAgentTools.rowsOf(OrderSimulation.unwrap(orders.queryOrderManage(body), "查订单列表"));
            for (Object o : rows) {
                if (!(o instanceof Map<?, ?> r)) continue;
                String id = OrderSimulation.str(r.get("caseId"));
                if (id.isEmpty()) continue;
                // 平台不一定认 caseFromOrgId 这个筛选条件，这里再过滤一遍
                if (fromOrg != null && !fromOrg.equals(OrderSimulation.intOrNull(r.get("caseFromOrgId")))) continue;
                Integer st = OrderSimulation.intOrNull(r.get("caseStatus"));
                if (st != null && ENDED.contains(st)) continue; // 已结束的不算候选，也不列在跳过里
                ids.add(id);
            }
            if (rows.size() < size) break;
        }
        return ids;
    }

    private static LocalDate date(String v, LocalDate fallback) {
        if (v == null || v.isBlank()) return fallback;
        try {
            return LocalDate.parse(v.trim());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("日期格式要 yyyy-MM-dd：" + v);
        }
    }

    private static String shortWhy(String why) {
        if (why == null) return "预检失败";
        if (why.contains("没什么可撤的")) {
            int a = why.indexOf("「"), b = why.indexOf("」");
            return a >= 0 && b > a ? "已是" + why.substring(a, b + 1) : why;
        }
        return why.length() > 80 ? why.substring(0, 80) + "…" : why;
    }

    // ── 执行 ────────────────────────────────────────────────────

    /** 逐单执行（每单执行前 OrderClosing 会再预检一遍）；失败的记下原因接着取消下一单 */
    public Map<String, Object> run(Plan plan) {
        List<String> done = new ArrayList<>();
        List<String> ok = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (OrderClosing.Plan p : plan.cancel()) {
            try {
                Map<String, Object> r = closing.run(p);
                ok.add(p.caseId());
                String after = r.get("done") instanceof List<?> l && !l.isEmpty() ? String.valueOf(l.get(l.size() - 1)) : "";
                done.add("✓ " + p.caseId() + (after.startsWith("平台现在是") ? "：" + after : ""));
            } catch (RuntimeException e) {
                failed.add(p.caseId());
                done.add("✗ " + p.caseId() + "：" + e.getMessage());
                log.warn("[agent] 批量取消 {} 失败: {}", p.caseId(), e.getMessage());
            }
        }
        done.add("取消成功 " + ok.size() + " 单，失败 " + failed.size() + " 单" + (plan.skipped().isEmpty() ? "" : "，预检跳过 " + plan.skipped().size() + " 单"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cancelled", ok);
        out.put("failed", failed);
        out.put("done", done);
        return out;
    }
}
