package com.rescue.agent;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.rescue.controller.ExternalOrderController;
import com.rescue.service.TaskService;
import com.rescue.service.XpengLink;
import com.rescue.util.PlatformTime;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.InputStream;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/**
 * 小鹏多项目拆单测试用例的执行器：按 {@code xpeng/cases.json}（由 {@code docs/gen_xpeng_split_cases.py} 生成，和测试用例表同源）
 * 逐条执行「自动」用例，不经大模型——直接调 {@link XpengOrders}（小鹏下单 / 变更 / 取消 / 催单）、{@link OrderSimulation}（派单 / 模拟技师）、
 * {@link OrderClosing}（客服取消单张）和平台查询，按断言判定。
 * <p>
 * 一次只跑一批，用例串行（有 App 账号的技师只有两位，一位同一时间只能有一个执行中任务）。每条用例跑完（成功、失败、出错都一样）
 * 都把它建的小鹏工单整单取消（小鹏取消接口不通就逐张客服取消），平台订单删不掉、不取消会占着技师。
 * <p>
 * 结论：步骤出错 = 阻塞；有断言没过 = 不通过；预期带【待澄清】的用例照跑、断言照记，结论一律「待判定」；其余 = 通过。
 * 结果落库（{@code xpeng_case_run}），并写一份 JSON 到照片目录下的 {@code xpeng-runs/}，给 {@code docs/fill_xpeng_results.py} 回填测试用例表。
 */
@Slf4j
@Component
public class XpengCaseRunner {

    static final String RESOURCE = "xpeng/cases.json";
    static final List<String> VERDICTS = List.of("通过", "不通过", "阻塞", "待判定", "未执行");

    private final XpengOrders xpeng;
    private final XpengLink link;
    private final OrderSimulation sim;
    private final OrderClosing closing;
    private final TaskService tasks;
    private final ExternalOrderController orders;
    private final ObjectMapper mapper;
    private final String photoDir;
    private final ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "xpeng-case-runner");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Run> runs = new ConcurrentHashMap<>();

    private JdbcTemplate jdbc;
    private volatile boolean dbReady;
    private ActionLog actionLog = ActionLog.NOOP;
    private List<Case> cases;

    // 模拟参数：压短路线、提速，让一条用例几分钟内跑完
    double speedKmh = 120;
    int intervalSeconds = 10;
    double maxRouteKm = 2;
    double randomDestKm = 3;
    long taskTimeoutMs = 20 * 60_000L;
    long pollMs = 3000;
    /** 状态断言没写 within 时最多等几秒 */
    int defaultWithinSec = 30;
    /** 每条用例清理后歇一会儿，等平台放出技师 */
    long settleMs = 5000;

    public XpengCaseRunner(XpengOrders xpeng, XpengLink link, OrderSimulation sim, OrderClosing closing,
                           TaskService tasks, ExternalOrderController orders, ObjectMapper mapper,
                           @Value("${external.rescue.photo-dir:/app/photo}") String photoDir) {
        this.xpeng = xpeng;
        this.link = link;
        this.sim = sim;
        this.closing = closing;
        this.tasks = tasks;
        this.orders = orders;
        this.mapper = mapper;
        this.photoDir = photoDir;
    }

    @Autowired(required = false)
    void setJdbc(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 跑完记一条「（后台跑完）」操作记录：页面据此弹提醒 */
    @Autowired(required = false)
    void setActionLog(ActionLog actionLog) {
        this.actionLog = actionLog == null ? ActionLog.NOOP : actionLog;
    }

    @PostConstruct
    void init() {
        if (jdbc == null) return;
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS xpeng_case_run ("
                    + "id VARCHAR(40) PRIMARY KEY, owner VARCHAR(100), data TEXT NOT NULL, "
                    + "finished BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "created_at TIMESTAMP NOT NULL DEFAULT NOW(), updated_at TIMESTAMP NOT NULL DEFAULT NOW())");
            dbReady = true;
        } catch (DataAccessException e) {
            log.warn("xpeng_case_run 表不可用，执行结果只在内存和 JSON 文件里: {}", e.getMessage());
        }
    }

    // ── 用例 ────────────────────────────────────────────────────

    public record Case(String id, String category, String title, String expect, List<String> pending,
                       List<Map<String, Object>> steps) {
    }

    synchronized List<Case> cases() {
        if (cases == null) {
            try (InputStream in = getClass().getClassLoader().getResourceAsStream(RESOURCE)) {
                if (in == null) throw new IllegalStateException("缺 " + RESOURCE + "（用 docs/gen_xpeng_split_cases.py 生成）");
                Map<String, Object> root = mapper.readValue(in, new TypeReference<>() {});
                cases = mapper.convertValue(root.get("cases"), new TypeReference<List<Case>>() {});
            } catch (java.io.IOException | tools.jackson.core.JacksonException e) {
                throw new IllegalStateException("读不了 " + RESOURCE + "：" + e.getMessage(), e);
            }
        }
        return cases;
    }

    void setCases(List<Case> cs) {
        this.cases = cs;
    }

    /**
     * 选用例：空 / 全部 = 全部「自动」用例；明确 = 不带待澄清的；也可以是编号或前缀（XP-05、XP-09-001），逗号 / 空格分隔。
     */
    List<Case> select(String selector) {
        String s = selector == null ? "" : selector.trim();
        if (s.isEmpty() || s.equals("全部") || s.equalsIgnoreCase("all")) return cases();
        if (s.equals("明确") || s.equals("明确的") || s.equalsIgnoreCase("clear")) {
            return cases().stream().filter(c -> c.pending().isEmpty()).toList();
        }
        Set<Case> out = new LinkedHashSet<>();
        for (String raw : s.split("[,，、\\s]+")) {
            String key = raw.trim().toUpperCase();
            if (key.isEmpty()) continue;
            if (!key.startsWith("XP-")) key = "XP-" + key;
            final String k = key;
            List<Case> hit = cases().stream().filter(c -> c.id().equals(k) || c.id().startsWith(k + "-")).toList();
            if (hit.isEmpty()) {
                throw new IllegalArgumentException("没有能自动跑的用例「" + raw + "」（只有测试用例表里执行方式为「自动」的 "
                        + cases().size() + " 条能跑）");
            }
            out.addAll(hit);
        }
        // 按用例表顺序
        return cases().stream().filter(out::contains).toList();
    }

    // ── 预检 / 启动 ─────────────────────────────────────────────

    public record Plan(List<Case> cases, int estimatedMinutes, int ordersToCreate, List<String> warnings, List<String> techNames) {
        public String title() {
            return "自动跑小鹏测试用例 " + cases.size() + " 条";
        }

        public String summary() {
            StringBuilder sb = new StringBuilder("后台逐条执行，不经大模型：\n· 用例：");
            sb.append(cases.size() <= 12 ? String.join("、", cases.stream().map(Case::id).toList())
                    : cases.get(0).id() + " … " + cases.get(cases.size() - 1).id() + "（共 " + cases.size() + " 条）");
            long pending = cases.stream().filter(c -> !c.pending().isEmpty()).count();
            if (pending > 0) sb.append("\n· 其中 ").append(pending).append(" 条预期还在待澄清，照跑，结论记「待判定」");
            sb.append("\n· 会在平台上真实下约 ").append(ordersToCreate).append(" 张小鹏单，每条跑完自动整单取消")
                    .append("\n· 技师：").append(techNames.isEmpty() ? "不用" : String.join("、", techNames))
                    .append("（串行，一条跑完再下一条），预计约 ").append(estimatedMinutes).append(" 分钟")
                    .append("\n· 跑完弹提醒；进度和结果用 xpeng_run_status 看");
            for (String w : warnings) sb.append("\n⚠ ").append(w);
            return sb.toString();
        }
    }

    public Plan plan(String selector) {
        List<Case> chosen = select(selector);
        Run active = active();
        if (active != null) throw new IllegalStateException("已有一批小鹏用例在跑（" + active.id + "），等它跑完或先停止");
        int minutes = 0, created = 0;
        Set<String> needTechs = new LinkedHashSet<>();
        for (Case c : chosen) {
            minutes += 1;
            for (Map<String, Object> st : c.steps()) {
                String op = String.valueOf(st.get("op"));
                switch (op) {
                    case "create" -> created += Math.max(1, new LinkedHashSet<>(ints(st.get("cats"))).size());
                    case "run" -> {
                        minutes += st.get("stop") == null ? 5 : 2;
                        needTechs.add(String.valueOf(st.get("tech")));
                    }
                    case "dispatch" -> needTechs.add(String.valueOf(st.get("tech")));
                    default -> {
                        Object hold = st.get("hold");
                        if (hold instanceof Number n) minutes += Math.max(0, (int) Math.ceil(n.doubleValue() / 60));
                    }
                }
            }
        }
        List<String> warnings = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (String tech : needTechs) {
            try {
                OrderSimulation.Tech t = sim.techOf(tech);
                names.add(t.name());
                String jisId = t.jisId();
                List<String> busy = tasks.activeTaskIds(null, jisId);
                if (!busy.isEmpty()) warnings.add(tech + " 手上有本系统在跑的任务 " + busy + "，用到他的用例会失败；先停掉或等跑完");
            } catch (RuntimeException e) {
                warnings.add("技师 " + tech + " 用不了：" + e.getMessage());
            }
        }
        if (!names.isEmpty()) warnings.add(String.join("、", names) + " 在平台上不能挂着别的执行中任务（本系统看不全），否则签收会被平台拒");
        return new Plan(chosen, minutes, created, warnings, names);
    }

    static final class CaseResult {
        final String id, title, category;
        final List<String> pending;
        String verdict = "未执行";
        final List<String> lines = new ArrayList<>();
        final List<String> workIds = new ArrayList<>();
        final List<String> caseIds = new ArrayList<>();
        String startedAt, finishedAt;

        CaseResult(Case c) {
            this.id = c.id();
            this.title = c.title();
            this.category = c.category();
            this.pending = c.pending();
        }

        Map<String, Object> view() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("title", title);
            m.put("category", category);
            m.put("verdict", verdict);
            if (!pending.isEmpty()) m.put("pending", pending);
            m.put("lines", lines);
            m.put("workIds", workIds);
            m.put("caseIds", caseIds);
            m.put("startedAt", startedAt);
            m.put("finishedAt", finishedAt);
            return m;
        }
    }

    static final class Run {
        final String id, owner, startedAt;
        final List<Case> cases;
        final List<CaseResult> results = new ArrayList<>();
        volatile String current;
        volatile boolean stopRequested;
        volatile String finishedAt;

        Run(String id, String owner, List<Case> cases) {
            this.id = id;
            this.owner = owner;
            this.cases = cases;
            this.startedAt = now();
            for (Case c : cases) results.add(new CaseResult(c));
        }

        boolean finished() {
            return finishedAt != null;
        }
    }

    private Run active() {
        return runs.values().stream().filter(r -> !r.finished()).findFirst().orElse(null);
    }

    public Map<String, Object> start(Plan plan, String owner) {
        synchronized (this) {
            Run a = active();
            if (a != null) throw new IllegalStateException("已有一批小鹏用例在跑（" + a.id + "），等它跑完或先停止");
            String id = "XPRUN_" + PlatformTime.now().format(DateTimeFormatter.ofPattern("MMdd_HHmm")) + "_"
                    + UUID.randomUUID().toString().substring(0, 4);
            Run run = new Run(id, owner, plan.cases());
            runs.put(id, run);
            persist(run);
            pool.submit(() -> work(run));
            log.info("[xpeng-run] {} 启动 {} 条用例，发起人 {}", id, plan.cases().size(), owner);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("runId", id);
            out.put("done", List.of("小鹏用例已在后台开始跑，批次号 " + id + "，共 " + plan.cases().size()
                    + " 条，预计约 " + plan.estimatedMinutes() + " 分钟；进度用 xpeng_run_status 看"));
            return out;
        }
    }

    private void work(Run run) {
        try {
            for (int i = 0; i < run.cases.size(); i++) {
                Case c = run.cases.get(i);
                CaseResult r = run.results.get(i);
                if (run.stopRequested) {
                    r.lines.add("批次已停止，没有执行");
                    continue;
                }
                run.current = c.id();
                persist(run);
                execute(c, r, run);
                persist(run);
            }
        } catch (RuntimeException e) {
            log.error("[xpeng-run] {} 意外中断", run.id, e);
        } finally {
            run.current = null;
            run.finishedAt = now();
            persist(run);
            writeFile(run);
            recordFinish(run);
            log.info("[xpeng-run] {} 结束：{}", run.id, counts(run));
        }
    }

    // ── 执行一条 ────────────────────────────────────────────────

    /** 一条用例的现场：小鹏工单别名 → workId、上一步的结果行、本系统启动的模拟任务 */
    static final class Ctx {
        final Map<String, String> workIds = new LinkedHashMap<>();
        final List<String> taskIds = new ArrayList<>();
        List<String> last = List.of();
        int failed;
        String error;
    }

    void execute(Case c, CaseResult r, Run run) {
        r.startedAt = now();
        Ctx ctx = new Ctx();
        try {
            for (Map<String, Object> st : c.steps()) {
                if (run != null && run.stopRequested) {
                    ctx.error = "批次被停止，后面的步骤没执行";
                    break;
                }
                String op = String.valueOf(st.get("op"));
                if (op.startsWith("expect")) {
                    assertStep(op, st, ctx, r);
                } else {
                    try {
                        action(op, st, ctx, r, c.id());
                    } catch (RuntimeException e) {
                        ctx.error = describe(op, st) + " 出错：" + e.getMessage();
                        r.lines.add("✗ " + ctx.error);
                        break;
                    }
                }
            }
            observe(ctx, r);
        } finally {
            cleanup(ctx, r);
            r.verdict = ctx.error != null ? "阻塞" : !c.pending().isEmpty() ? "待判定" : ctx.failed > 0 ? "不通过" : "通过";
            if ("待判定".equals(r.verdict)) {
                r.lines.add(0, "【待判定 " + String.join("、", c.pending()) + "】预期还在待澄清，下面的断言按用例表里的假设写，结论要人工判"
                        + (ctx.failed > 0 ? "（有 " + ctx.failed + " 条断言没过）" : ""));
            }
            r.finishedAt = now();
        }
    }

    private void action(String op, Map<String, Object> st, Ctx ctx, CaseResult r, String caseNo) {
        switch (op) {
            case "create" -> {
                String reuse = str(st.get("reuse"));
                String alias = str(st.get("as")).isEmpty() ? "W" : str(st.get("as"));
                String workId = reuse.isEmpty() ? null : requireWorkId(ctx, reuse);
                XpengOrders.Plan p = xpeng.plan(new XpengOrders.Params(blankToNull(str(st.get("city"))), ints(st.get("cats")),
                        workId, Boolean.TRUE.equals(st.get("carCover")), 10));
                XpengOrders.Result res = xpeng.run(p);
                ctx.workIds.put(alias, res.workId());
                if (!r.workIds.contains(res.workId())) r.workIds.add(res.workId());
                for (String id : res.caseIds()) if (!r.caseIds.contains(id)) r.caseIds.add(id);
                ctx.last = res.done();
                r.lines.add("· 小鹏下单 " + XpengOrders.names(ints(st.get("cats"))) + " → workId " + res.workId() + "，订单 "
                        + String.join("、", res.caseIds()));
            }
            case "update" -> {
                Object main = st.get("main");
                XpengOrders.UpdatePlan p = xpeng.planUpdate(group(ctx, st), main == null ? null : ((Number) main).intValue(),
                        ints(st.get("append")));
                XpengOrders.Result res = xpeng.runUpdate(p);
                for (String id : res.caseIds()) if (!r.caseIds.contains(id)) r.caseIds.add(id);
                ctx.last = res.done();
                r.lines.add("· 小鹏变更项目 → " + lastUseful(res.done()));
            }
            case "xpCancel" -> {
                XpengOrders.Result res = xpeng.runCancel(xpeng.planCancel(group(ctx, st), blankToNull(str(st.get("reason")))));
                ctx.last = res.done();
                r.lines.add("· 小鹏整单取消 → " + lastUseful(res.done()));
            }
            case "urge" -> {
                XpengOrders.Result res = xpeng.runUrge(xpeng.planUrge(group(ctx, st), blankToNull(str(st.get("content")))));
                ctx.last = res.done();
                r.lines.add("· 小鹏催单 → " + res.done().get(0));
            }
            case "cancelOrder" -> {
                String id = order(ctx, st);
                Map<String, Object> res = closing.run(closing.plan(OrderClosing.Kind.CANCEL_ORDER, id, null,
                        "自动化测试用例 " + caseNo + " 客服取消", null));
                ctx.last = doneOf(res);
                r.lines.add("· 客服取消 " + id + "（" + st.get("order") + "）");
            }
            case "dispatch", "run" -> {
                String id = order(ctx, st);
                String tech = str(st.get("tech")).isEmpty() ? "hu" : str(st.get("tech"));
                String stop = "dispatch".equals(op) ? "dispatched" : OrderSimulation.normalizeStop(blankToNull(str(st.get("stop"))));
                OrderSimulation.Result res = sim.run(new OrderSimulation.Params(id, tech, null, speedKmh, intervalSeconds,
                        randomDestKm, true, true, 20, stop, maxRouteKm));
                ctx.last = res.done();
                String what = (st.get("order")) + " " + id + " → " + res.techName();
                if (res.taskId() == null) {
                    r.lines.add("· 派单调度 " + what);
                    return;
                }
                ctx.taskIds.add(res.taskId());
                String goal = stop == null ? "跑完" : "跑到" + OrderSimulation.STOP_LABEL.get(stop);
                if (Boolean.FALSE.equals(st.get("wait"))) {
                    r.lines.add("· 启动模拟 " + what + "（" + goal + "，不等）");
                    return;
                }
                awaitTask(res.taskId());
                r.lines.add("· 模拟 " + what + " " + goal + "：" + reached(res.taskId()));
            }
            case "awaitTasks" -> {
                for (String t : ctx.taskIds) awaitTask(t);
                List<String> got = new ArrayList<>();
                for (String t : ctx.taskIds) got.add(t + " " + reached(t));
                r.lines.add("· 等模拟任务结束：" + String.join("；", got));
            }
            case "sleep" -> sleep((long) (num(st.get("sec"), 5) * 1000));
            default -> throw new IllegalArgumentException("不认识的步骤 " + op);
        }
    }

    /** 等模拟任务结束；没走到停止点算步骤出错 */
    private void awaitTask(String taskId) {
        boolean ended = waitUntil(() -> {
            try {
                String s = String.valueOf(tasks.getStatus(taskId).getState());
                return "completed".equals(s) || "stopped".equals(s);
            } catch (RuntimeException e) {
                return true;
            }
        }, taskTimeoutMs);
        if (!ended) throw new IllegalStateException("模拟任务 " + taskId + " 跑了 " + taskTimeoutMs / 60_000 + " 分钟还没结束");
        TaskService.TaskStatus st = tasks.getStatus(taskId);
        boolean ok = st.getStopAfter() == null ? st.isCompleted() : switch (st.getStopAfter()) {
            case "signed" -> st.isSigned();
            case "arrived" -> st.isArrived();
            default -> st.isStarted();
        };
        if (!ok || !"completed".equals(String.valueOf(st.getState()))) {
            String why = st.getFlowError() != null && !st.getFlowError().isBlank() ? st.getFlowError() : "看任务日志";
            throw new IllegalStateException("模拟任务 " + taskId + " 没走到停止点（" + why + "）");
        }
    }

    private String reached(String taskId) {
        try {
            TaskService.TaskStatus st = tasks.getStatus(taskId);
            String note = st.getLinkNote() == null || st.getLinkNote().isBlank() ? "" : "；联动记录：" + st.getLinkNote().replace("\n", " / ");
            return (st.isCompleted() ? "已完成" : st.isStarted() ? "已开始" : st.isArrived() ? "已到达" : st.isSigned() ? "已签收" : "未签收") + note;
        } catch (RuntimeException e) {
            return "查不到任务状态";
        }
    }

    // ── 断言 ────────────────────────────────────────────────────

    private void assertStep(String op, Map<String, Object> st, Ctx ctx, CaseResult r) {
        String line;
        boolean ok;
        try {
            Object[] res = switch (op) {
                case "expectOrders" -> expectOrders(st, ctx);
                case "expectStatus" -> expectStatus(st, ctx);
                case "expectTask" -> expectTask(st, ctx);
                case "expectSame" -> expectSame(st, ctx);
                case "expectOrg" -> expectOrg(st, ctx);
                case "expectLast" -> expectLast(st, ctx);
                default -> throw new IllegalArgumentException("不认识的断言 " + op);
            };
            ok = (Boolean) res[0];
            line = (String) res[1];
        } catch (RuntimeException e) {
            ok = false;
            line = describe(op, st) + "：查不了（" + e.getMessage() + "）";
        }
        if (!ok) ctx.failed++;
        r.lines.add((ok ? "✓ " : "✗ ") + line);
    }

    private Object[] expectOrders(Map<String, Object> st, Ctx ctx) {
        hold(st);
        String w = group(ctx, st);
        List<Map<String, Object>> got = link.groupOrders(w);
        int count = ((Number) st.get("count")).intValue();
        List<Integer> cats = new ArrayList<>();
        for (Map<String, Object> o : got) cats.add(XpengLink.intOrNull(o.get("rescueCategory")));
        boolean ok = got.size() == count;
        if (st.get("cats") != null) ok &= new TreeMap<>(tally(cats)).equals(new TreeMap<>(tally(ints(st.get("cats")))));
        String want = count + " 张" + (st.get("cats") == null ? "" : "（" + XpengOrders.names(ints(st.get("cats"))) + "）");
        return new Object[]{ok, "订单数：预期 " + want + "，实际 " + got.size() + " 张（" + XpengOrders.names(cats) + "）"};
    }

    private Object[] expectStatus(Map<String, Object> st, Ctx ctx) {
        List<Integer> in = ints(st.get("in"));
        List<Integer> notIn = ints(st.get("notIn"));
        boolean all = Boolean.TRUE.equals(st.get("all"));
        String w = group(ctx, st);
        BooleanSupplier check = () -> {
            List<Map<String, Object>> target = all ? link.groupOrders(w) : List.of(orderRow(w, str(st.get("order"))));
            if (target.isEmpty()) return false;
            for (Map<String, Object> o : target) {
                Integer s = XpengLink.intOrNull(o.get("caseStatus"));
                if (!in.isEmpty() && !in.contains(s)) return false;
                if (notIn.contains(s)) return false;
            }
            return true;
        };
        boolean ok = settle(st, check);
        List<Map<String, Object>> now = all ? link.groupOrders(w) : List.of(orderRow(w, str(st.get("order"))));
        List<String> desc = new ArrayList<>();
        for (Map<String, Object> o : now) desc.add(o.get("caseId") + " " + o.get("rescueCategoryName") + " " + o.get("caseStatusName"));
        String want = (all ? "全部订单" : st.get("order") + "单") + (in.isEmpty() ? "" : "状态应为 " + in) + (notIn.isEmpty() ? "" : "状态不应为 " + notIn);
        return new Object[]{ok, want + "，实际：" + String.join("；", desc)};
    }

    private static final Map<String, Integer> LEVELS = Map.of("dispatched", 0, "signed", 1, "arrived", 2, "started", 3);
    private static final Map<String, String> LEVEL_NAMES = Map.of("dispatched", "已调度（未签收）", "signed", "已签收",
            "arrived", "已到达", "started", "已开始");

    private Object[] expectTask(Map<String, Object> st, Ctx ctx) {
        String w = group(ctx, st);
        String id = caseIdOf(w, str(st.get("order")));
        String level = str(st.get("level"));
        Integer want = LEVELS.get(level);
        if (want == null) throw new IllegalArgumentException("level 只能是 " + LEVELS.keySet());
        boolean atLeast = Boolean.TRUE.equals(st.get("atLeast"));
        Integer[] seen = new Integer[1];
        boolean ok = settle(st, () -> {
            Map<String, Object> t = link.currentTask(id);
            seen[0] = t == null ? null : XpengLink.intOrNull(t.get("taskStatus"));
            int lv = XpengOrders.level(seen[0]);
            return atLeast ? lv >= want : lv == want;
        });
        return new Object[]{ok, st.get("order") + "单 " + id + " 的救援任务应为" + (atLeast ? "至少" : "") + LEVEL_NAMES.get(level)
                + (st.get("hold") != null ? "（等 " + st.get("hold") + " 秒后）" : "") + "，实际 " + XpengOrders.taskStatusName(seen[0])};
    }

    private Object[] expectSame(Map<String, Object> st, Ctx ctx) {
        List<Map<String, Object>> group = link.groupOrders(group(ctx, st));
        List<String> diff = new ArrayList<>();
        Map<String, Object> first = null;
        for (Map<String, Object> g : group) {
            Map<String, Object> d = OrderSimulation.unwrap(orders.queryOrder(str(g.get("caseId"))), "查订单");
            if (first == null) {
                first = d;
                continue;
            }
            for (Object f : (List<?>) st.get("fields")) {
                String k = String.valueOf(f);
                if (!Objects.equals(str(first.get(k)), str(d.get(k)))) {
                    diff.add(k + "：" + first.get("caseId") + "=" + first.get(k) + "，" + d.get("caseId") + "=" + d.get(k));
                }
            }
        }
        return new Object[]{diff.isEmpty(), diff.isEmpty() ? "各单公共字段一致（" + st.get("fields") + "）" : "公共字段不一致：" + String.join("；", diff)};
    }

    /** 订单派到了哪家救援公司（caseToOrgId）：跨公司派单的用例用 */
    private Object[] expectOrg(Map<String, Object> st, Ctx ctx) {
        String id = caseIdOf(group(ctx, st), str(st.get("order")));
        int want = ((Number) st.get("org")).intValue();
        Map<String, Object>[] seen = new Map[1];
        boolean ok = settle(st, () -> {
            seen[0] = OrderSimulation.unwrap(orders.queryOrder(id), "查订单");
            return seen[0] != null && Integer.valueOf(want).equals(OrderSimulation.intOrNull(seen[0].get("caseToOrgId")));
        });
        String actual = seen[0] == null ? "查不到" : str(seen[0].get("caseToOrgName")) + "（" + seen[0].get("caseToOrgId") + "）";
        return new Object[]{ok, st.get("order") + "单 " + id + " 应派给救援公司 " + want + "，实际 " + actual};
    }

    private Object[] expectLast(Map<String, Object> st, Ctx ctx) {
        String text = String.join("\n", ctx.last);
        List<String> bad = new ArrayList<>();
        for (Object c : st.get("contains") == null ? List.of() : (List<?>) st.get("contains")) {
            if (!text.contains(String.valueOf(c))) bad.add("没有「" + c + "」");
        }
        for (Object c : st.get("notContains") == null ? List.of() : (List<?>) st.get("notContains")) {
            for (String l : ctx.last) if (l.contains(String.valueOf(c))) bad.add(l);
        }
        return new Object[]{bad.isEmpty(), bad.isEmpty() ? "上一步结果符合预期：" + lastUseful(ctx.last) : "上一步结果：" + String.join("；", bad)};
    }

    /** hold：先等 hold 秒再看一次；否则最多轮询 within 秒直到满足 */
    private boolean settle(Map<String, Object> st, BooleanSupplier cond) {
        if (st.get("hold") != null) {
            hold(st);
            return cond.getAsBoolean();
        }
        return waitUntil(cond, (long) (num(st.get("within"), defaultWithinSec) * 1000));
    }

    private void hold(Map<String, Object> st) {
        if (st.get("hold") != null) sleep((long) (num(st.get("hold"), 0) * 1000));
    }

    // ── 收尾 ────────────────────────────────────────────────────

    /** 用例跑完记一份小鹏核对（拆单 / 派单 / 联动结论），当实际结果的证据 */
    private void observe(Ctx ctx, CaseResult r) {
        for (String w : ctx.workIds.values()) {
            try {
                Map<String, Object> out = xpeng.check(w, null);
                for (Object o : (List<?>) out.getOrDefault("checks", List.of())) r.lines.add("  核对 " + w + "：" + o);
            } catch (RuntimeException e) {
                r.lines.add("  核对 " + w + " 失败：" + e.getMessage());
            }
        }
    }

    /** 停掉本系统还在跑的任务，把建的小鹏工单整单取消；小鹏取消不通就逐张客服取消 */
    void cleanup(Ctx ctx, CaseResult r) {
        for (String t : ctx.taskIds) {
            try {
                String s = String.valueOf(tasks.getStatus(t).getState());
                if (!"completed".equals(s) && !"stopped".equals(s)) tasks.stop(t);
            } catch (RuntimeException e) {
                log.info("[xpeng-run] 停任务 {} 失败: {}", t, e.getMessage());
            }
        }
        int cancelled = 0;
        List<String> left = new ArrayList<>();
        for (String w : new LinkedHashSet<>(ctx.workIds.values())) {
            List<Map<String, Object>> open;
            try {
                open = link.groupOrders(w).stream().filter(o -> !XpengOrders.ended(o)).toList();
            } catch (RuntimeException e) {
                left.add(w + "（查不了：" + e.getMessage() + "）");
                continue;
            }
            if (open.isEmpty()) continue;
            try {
                xpeng.runCancel(xpeng.planCancel(w, null));
            } catch (RuntimeException e) {
                log.info("[xpeng-run] 小鹏取消 {} 失败，改逐张客服取消: {}", w, e.getMessage());
            }
            for (Map<String, Object> o : link.groupOrders(w)) {
                if (XpengOrders.ended(o)) {
                    if (open.stream().anyMatch(x -> Objects.equals(x.get("caseId"), o.get("caseId")))) cancelled++;
                    continue;
                }
                String id = str(o.get("caseId"));
                try {
                    closing.run(closing.plan(OrderClosing.Kind.CANCEL_ORDER, id, null, "自动化测试用例收尾", null));
                    cancelled++;
                } catch (RuntimeException e) {
                    left.add(id + "（" + e.getMessage() + "）");
                }
            }
        }
        if (cancelled > 0 || !left.isEmpty()) {
            r.lines.add("  收尾：取消了 " + cancelled + " 张" + (left.isEmpty() ? "" : "；没取消掉：" + String.join("、", left)));
        }
        if (!ctx.workIds.isEmpty()) sleep(settleMs);
    }

    // ── 查询 / 停止 ─────────────────────────────────────────────

    /** runId 为空 = 最近一批 */
    public Map<String, Object> status(String runId) {
        Run run = runId == null || runId.isBlank() ? latest() : runs.get(runId.trim());
        if (run != null) return view(run, true);
        Map<String, Object> saved = loadSaved(runId);
        if (saved == null) throw new IllegalArgumentException(runId == null || runId.isBlank() ? "还没跑过小鹏用例" : "没有批次 " + runId);
        if (!Boolean.TRUE.equals(saved.get("finished"))) saved.put("note", "后端重启过，这批没跑完就中断了");
        return saved;
    }

    public Map<String, Object> stop(String runId) {
        Run run = runId == null || runId.isBlank() ? active() : runs.get(runId.trim());
        if (run == null || run.finished()) throw new IllegalStateException("没有在跑的小鹏用例批次");
        run.stopRequested = true;
        return Map.of("runId", run.id, "done", List.of("已请求停止 " + run.id + "：当前这条（" + run.current
                + "）停在下一步并收尾，后面的不再执行"));
    }

    private Run latest() {
        return runs.values().stream().max(java.util.Comparator.comparing(r -> r.startedAt)).orElse(null);
    }

    Map<String, Object> view(Run run, boolean withLines) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", run.id);
        m.put("owner", run.owner);
        m.put("state", run.finished() ? (run.stopRequested ? "已停止" : "已跑完") : "在跑");
        m.put("finished", run.finished());
        m.put("startedAt", run.startedAt);
        m.put("finishedAt", run.finishedAt);
        m.put("current", run.current);
        m.put("counts", counts(run));
        List<Map<String, Object>> items = new ArrayList<>();
        for (CaseResult r : run.results) {
            Map<String, Object> v = r.view();
            if (!withLines) v.remove("lines");
            items.add(v);
        }
        m.put("cases", items);
        if (run.finished()) m.put("file", resultFile(run).getPath());
        return m;
    }

    static Map<String, Integer> counts(Run run) {
        Map<String, Integer> c = new LinkedHashMap<>();
        for (String v : VERDICTS) c.put(v, 0);
        for (CaseResult r : run.results) c.merge(r.verdict, 1, Integer::sum);
        return c;
    }

    private void persist(Run run) {
        if (!dbReady) return;
        try {
            jdbc.update("INSERT INTO xpeng_case_run (id, owner, data, finished) VALUES (?,?,?,?) "
                            + "ON CONFLICT (id) DO UPDATE SET data=EXCLUDED.data, finished=EXCLUDED.finished, updated_at=NOW()",
                    run.id, run.owner, mapper.writeValueAsString(view(run, true)), run.finished());
        } catch (Exception e) {
            log.warn("[xpeng-run] {} 写库失败: {}", run.id, e.getMessage());
        }
    }

    private Map<String, Object> loadSaved(String runId) {
        if (!dbReady) return null;
        try {
            List<String> rows = runId == null || runId.isBlank()
                    ? jdbc.queryForList("SELECT data FROM xpeng_case_run ORDER BY created_at DESC LIMIT 1", String.class)
                    : jdbc.queryForList("SELECT data FROM xpeng_case_run WHERE id = ?", String.class, runId.trim());
            return rows.isEmpty() ? null : mapper.readValue(rows.get(0), new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("[xpeng-run] 读批次 {} 失败: {}", runId, e.getMessage());
            return null;
        }
    }

    File resultFile(Run run) {
        return new File(new File(photoDir, "xpeng-runs"), run.id + ".json");
    }

    private void writeFile(Run run) {
        File f = resultFile(run);
        try {
            f.getParentFile().mkdirs();
            mapper.writerWithDefaultPrettyPrinter().writeValue(f, view(run, true));
        } catch (Exception e) {
            log.warn("[xpeng-run] {} 写结果文件失败: {}", run.id, e.getMessage());
        }
    }

    /** 用例没通过不等于这次操作失败：批次跑完了，结论是「有未通过」 */
    static String finishStatus(Map<String, Integer> counts) {
        return counts.get("阻塞") + counts.get("不通过") > 0 ? "partial" : "done";
    }

    private void recordFinish(Run run) {
        try {
            Map<String, Integer> c = counts(run);
            List<String> lines = new ArrayList<>();
            for (CaseResult r : run.results) lines.add(r.verdict + " " + r.id + " " + r.title);
            lines.add((run.stopRequested ? "已停止" : "跑完") + "：" + c + "；结果文件 " + resultFile(run).getPath());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("done", lines);
            Instant started = PlatformTime.now().atZone(PlatformTime.ZONE).toInstant();
            PendingActions.Pending p = new PendingActions.Pending(UUID.randomUUID().toString(), run.owner, "xpeng_run_cases",
                    new PendingActions.Proposal("小鹏用例 " + run.id + " " + run.cases.size() + " 条" + ActionLog.BACKGROUND_MARK + "跑完）",
                            String.join("、", run.cases.stream().map(Case::id).toList()), () -> null),
                    started, "{\"runId\":\"" + run.id + "\"}");
            actionLog.proposed(p);
            actionLog.finished(p.id(), finishStatus(c), result, null, 0);
        } catch (RuntimeException e) {
            log.warn("[xpeng-run] {} 记操作记录失败: {}", run.id, e.getMessage());
        }
    }

    // ── 小工具 ──────────────────────────────────────────────────

    private String group(Ctx ctx, Map<String, Object> st) {
        return requireWorkId(ctx, str(st.get("group")).isEmpty() ? "W" : str(st.get("group")));
    }

    private static String requireWorkId(Ctx ctx, String alias) {
        String w = ctx.workIds.get(alias);
        if (w == null) throw new IllegalStateException("用例里还没有小鹏工单 " + alias + "（先 create）");
        return w;
    }

    private String order(Ctx ctx, Map<String, Object> st) {
        return caseIdOf(group(ctx, st), str(st.get("order")));
    }

    private String caseIdOf(String workId, String project) {
        return str(orderRow(workId, project).get("caseId"));
    }

    /** 工单里这个项目的订单；同项目有几张时优先没取消的 */
    private Map<String, Object> orderRow(String workId, String project) {
        Integer cat = OrderMock.categoryOf(project);
        if (cat == null) throw new IllegalArgumentException("不认识的项目「" + project + "」");
        Map<String, Object> fallback = null;
        List<Map<String, Object>> group = new ArrayList<>(link.groupOrders(workId));
        group.sort(java.util.Comparator.comparing(o -> str(o.get("caseId"))));
        for (Map<String, Object> o : group) {
            if (!cat.equals(XpengLink.intOrNull(o.get("rescueCategory")))) continue;
            if (!"40".equals(str(o.get("caseStatus")))) return o;
            if (fallback == null) fallback = o;
        }
        if (fallback != null) return fallback;
        throw new IllegalStateException("小鹏工单 " + workId + " 里没有" + project + "单");
    }

    private boolean waitUntil(BooleanSupplier cond, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            try {
                if (cond.getAsBoolean()) return true;
            } catch (RuntimeException e) {
                log.debug("[xpeng-run] 轮询出错，接着等: {}", e.getMessage());
            }
            if (System.currentTimeMillis() >= deadline) return false;
            sleep(pollMs);
        }
    }

    private static void sleep(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> doneOf(Object res) {
        if (res instanceof Map<?, ?> m && m.get("done") instanceof List<?> l) return (List<String>) l;
        return List.of(String.valueOf(res));
    }

    /** 结果行里最能说明问题的一行：带 ✓ / ✗ 的核对行，没有就最后一行 */
    static String lastUseful(List<String> done) {
        for (int i = done.size() - 1; i >= 0; i--) if (done.get(i).contains("✓") || done.get(i).contains("✗")) return done.get(i);
        return done.isEmpty() ? "" : done.get(done.size() - 1);
    }

    private static String describe(String op, Map<String, Object> st) {
        Map<String, Object> rest = new LinkedHashMap<>(st);
        rest.remove("op");
        return op + (rest.isEmpty() ? "" : " " + rest);
    }

    static List<Integer> ints(Object v) {
        List<Integer> out = new ArrayList<>();
        if (v instanceof List<?> l) for (Object o : l) out.add(o instanceof Number n ? n.intValue() : Integer.valueOf(String.valueOf(o)));
        return out;
    }

    private static Map<Integer, Integer> tally(List<Integer> xs) {
        Map<Integer, Integer> m = new LinkedHashMap<>();
        for (Integer x : xs) m.merge(x == null ? -1 : x, 1, Integer::sum);
        return m;
    }

    private static double num(Object v, double dflt) {
        return v instanceof Number n ? n.doubleValue() : dflt;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String now() {
        return PlatformTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }
}
