package com.rescue.multiorder;

import com.rescue.agent.ActionLog;
import com.rescue.agent.BatchSimulation;
import com.rescue.agent.OrderCreation;
import com.rescue.agent.PendingActions;
import com.rescue.agent.RescueAgentTools;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.util.PlatformTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 多订单发起 / 多任务预派单页的「待发列表」。列表存在服务器上，发单和模拟都在后台跑：
 * 刷新、关页面、换设备都不影响，建成的订单号不会丢（平台订单删不掉，丢了单号就很难收拾）。
 * <ul>
 *   <li>行（{@code rows}）是页面的 JSON，后端只认 {@code key} / {@code status} / {@code caseId} / {@code message}
 *       和提交时间 {@code sentAt}，其余原样存取；</li>
 *   <li>{@code rev} 每改一次 +1。页面带着手上的版本来存，对不上说明别处改过，不写、把新的回给它；</li>
 *   <li>发单期间行归后端改，页面不能存。每单发出去<b>之前</b>先落库标成 sending，重启后就知道哪单结果不明；</li>
 *   <li>没收到平台结果（超时 / 重启）的单，按车牌到平台查一遍再下结论，免得重发出重复单；</li>
 *   <li>模拟交给 {@link BatchSimulation#startFromPage}，这里只记批次号，状态现查。</li>
 * </ul>
 */
@Slf4j
@Service
public class MultiOrderService {

    /** 页面 → 名字；提醒的标题以它开头，页面据此决定点了去哪 */
    static final Map<String, String> LABELS = Map.of("order", "多订单发起", "predispatch", "多任务预派单");
    static final int MAX_ROWS = 500;
    private static final int KEEP_SIM_BATCHES = 20;
    /** 连着这么多单因为同一个原因失败就停：来源没开通之类的问题，后面的单必然一样，别把平台刷一遍 */
    static final int SAME_FAILURE_LIMIT = 3;
    /** 后台记录里的工具名 */
    static final String TOOL = "multi_order_send";
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final MultiOrderStore store;
    private final ExternalOrderController orders;
    private final ExternalAuthController auth;
    private final BatchSimulation batches;
    /** 没收到结果后，每隔多久去平台查一次（刚建的单要一会儿才查得到；平台慢的时候可能过一阵才建成） */
    private final long[] recheckDelaysMs;
    private ActionLog actionLog = ActionLog.NOOP;
    private final Map<String, Sheet> sheets = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "multi-order-send");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public MultiOrderService(MultiOrderStore store, ExternalOrderController orders, ExternalAuthController auth, BatchSimulation batches) {
        this(store, orders, auth, batches, 3_000, 8_000, 15_000);
    }

    MultiOrderService(MultiOrderStore store, ExternalOrderController orders, ExternalAuthController auth, BatchSimulation batches,
                      long... recheckDelaysMs) {
        this.store = store;
        this.orders = orders;
        this.auth = auth;
        this.batches = batches;
        this.recheckDelaysMs = recheckDelaysMs;
    }

    @Autowired(required = false)
    void setActionLog(ActionLog actionLog) {
        this.actionLog = actionLog;
    }

    /** 一个人在一个页面上的列表；读写都要锁住它 */
    private static final class Sheet {
        final String owner;
        final String page;
        long rev;
        List<Map<String, Object>> rows = new ArrayList<>();
        Job job;
        List<String> simBatchIds = new ArrayList<>();

        Sheet(String owner, String page) {
            this.owner = owner;
            this.page = page;
        }

        boolean sending() {
            return job != null && job.finishedAt == null;
        }

        Map<String, Object> row(String key) {
            return rows.stream().filter(r -> key.equals(r.get("key"))).findFirst().orElse(null);
        }
    }

    /** 一次发单 */
    private static final class Job {
        final Map<String, Map<String, Object>> bodies;
        final int total;
        final int intervalMs;
        final String startedAt;
        int done;
        int ok;
        int fail;
        boolean stop;
        String message;
        String finishedAt;

        Job(Map<String, Map<String, Object>> bodies, int total, int intervalMs, String startedAt) {
            this.bodies = bodies;
            this.total = total;
            this.intervalMs = intervalMs;
            this.startedAt = startedAt;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", finishedAt != null ? "finished" : stop ? "stopping" : "running");
            m.put("total", total);
            m.put("done", done);
            m.put("ok", ok);
            m.put("fail", fail);
            m.put("stopped", stop);
            m.put("message", message);
            m.put("intervalMs", intervalMs);
            m.put("startedAt", startedAt);
            m.put("finishedAt", finishedAt);
            return m;
        }

        static Job of(Map<String, Object> m, Map<String, Map<String, Object>> bodies) {
            if (m == null) return null;
            Job j = new Job(bodies == null ? new LinkedHashMap<>() : new LinkedHashMap<>(bodies), num(m.get("total")),
                    num(m.get("intervalMs")), (String) m.get("startedAt"));
            j.done = num(m.get("done"));
            j.ok = num(m.get("ok"));
            j.fail = num(m.get("fail"));
            j.stop = Boolean.TRUE.equals(m.get("stopped"));
            j.message = (String) m.get("message");
            j.finishedAt = (String) m.get("finishedAt");
            return j;
        }
    }

    // ── 查 / 存 ─────────────────────────────────────────────────

    /**
     * 页面每隔几秒拉一次。{@code since}：手上的版本，行没变就不回 {@code rows}（几百行的列表没必要反复传）。
     */
    public Map<String, Object> view(String owner, String page, Long since) {
        Sheet s = sheet(owner, page);
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> batchIds;
        Set<String> caseIds = new HashSet<>();
        synchronized (s) {
            out.put("rev", s.rev);
            if (since == null || since != s.rev) out.put("rows", copy(s.rows));
            out.put("job", s.job == null ? null : s.job.toMap());
            batchIds = List.copyOf(s.simBatchIds);
            for (Map<String, Object> r : s.rows) if (!text(r.get("caseId")).isEmpty()) caseIds.add(text(r.get("caseId")));
        }
        Map<String, Object> items = new LinkedHashMap<>();
        Map<String, Object> last = null;
        for (String id : batchIds) {
            Map<String, Object> st;
            try {
                st = batches.status(id);
            } catch (IllegalStateException e) {
                continue; // 批次太旧，已经清掉了
            }
            last = st;
            // 后跑的批次盖掉先跑的：同一单失败后重跑，看最近那次
            for (Object o : (List<?>) st.get("items")) {
                if (o instanceof Map<?, ?> it && caseIds.contains(text(it.get("caseId")))) items.put(text(it.get("caseId")), it);
            }
        }
        out.put("sim", items);
        if (last != null) {
            Map<String, Object> b = new LinkedHashMap<>(last);
            b.remove("items");
            out.put("simBatch", b);
        }
        Map<String, Object> active = batches.activeSummary();
        // 不是从这个列表发起的批次（AI助手、另一个页面）：同一时间只能跑一批，让人知道是谁占着
        if (active != null && !batchIds.contains(text(active.get("batchId")))) out.put("otherBatch", active);
        return out;
    }

    /** 存整份列表，回新版本；版本对不上回 {@code conflict=true} 和最新内容，不写 */
    public Map<String, Object> save(String owner, String page, long rev, List<Map<String, Object>> rows) {
        Sheet s = sheet(owner, page);
        synchronized (s) {
            if (s.rev != rev) return conflict(s);
            if (s.sending()) throw new IllegalStateException("正在后台发单，发完再改列表");
            s.rows = check(rows);
            s.rev++;
            persist(s);
            return Map.of("rev", s.rev);
        }
    }

    private Map<String, Object> conflict(Sheet s) {
        Map<String, Object> out = view(s.owner, s.page, null);
        out.put("conflict", true);
        return out;
    }

    // ── 发单 ────────────────────────────────────────────────────

    /**
     * 开始后台发单，立刻返回。
     *
     * @param rows   当前整份列表（顺带保存，免得漏掉还没存上来的改动）
     * @param bodies 要发的行：key → 建单请求体（{@code addOrderForDidi} 的入参，页面拼好）
     */
    public Map<String, Object> send(String owner, String page, long rev, List<Map<String, Object>> rows,
                                    Map<String, Map<String, Object>> bodies, int intervalMs) {
        Sheet s = sheet(owner, page);
        synchronized (s) {
            if (s.sending()) throw new IllegalStateException("上一次发单还没结束");
            if (s.rev != rev) return conflict(s);
            if (bodies == null || bodies.isEmpty()) throw new IllegalArgumentException("没有要提交的订单");
            List<Map<String, Object>> next = check(rows);
            Map<String, Map<String, Object>> queue = new LinkedHashMap<>();
            for (Map<String, Object> r : next) {
                Map<String, Object> body = bodies.get(text(r.get("key")));
                if (body == null) continue;
                if (!text(r.get("caseId")).isEmpty()) throw new IllegalArgumentException("订单 " + r.get("caseId") + " 已经建过了，不能重复提交");
                r.put("status", "pending");
                r.put("message", "");
                queue.put(text(r.get("key")), body);
            }
            if (queue.size() != bodies.size()) throw new IllegalArgumentException("要提交的行不在列表里，刷新页面再试");
            Job old = s.job;
            List<Map<String, Object>> oldRows = s.rows;
            s.rows = next;
            s.job = new Job(queue, queue.size(), Math.max(0, Math.min(intervalMs, 10_000)), now());
            s.rev++;
            try {
                persist(s); // 存不进库就不发：重启后会不知道哪些发过
            } catch (RuntimeException e) {
                s.job = old;
                s.rows = oldRows;
                s.rev--;
                throw new IllegalStateException("存不了列表，没有开始发单：" + e.getMessage(), e);
            }
            Job job = s.job;
            pool.submit(() -> work(s, job));
            log.info("[multi-order] {} 开始发单 {} 单（{}）", owner, job.total, page);
        }
        return view(owner, page, null);
    }

    /** 当前这一单发完就停，后面的留在列表里 */
    public Map<String, Object> stop(String owner, String page) {
        Sheet s = sheet(owner, page);
        synchronized (s) {
            if (s.sending()) {
                s.job.stop = true;
                progress(s);
                s.notifyAll();
            }
        }
        return view(owner, page, null);
    }

    private void work(Sheet s, Job job) {
        String lastWhy = null;
        int same = 0;
        try {
            for (String key : List.copyOf(job.bodies.keySet())) {
                Map<String, Object> body = job.bodies.get(key);
                boolean interrupted;
                synchronized (s) {
                    // 重启前正在提交的那一单：可能已经建成，先查再说，不能直接重发
                    interrupted = "sending".equals(text(s.row(key).get("status")));
                    if (!interrupted) {
                        if (job.stop) break;
                        mark(s, key, "sending", null, "");
                        s.row(key).put("sentAt", job.startedAt);
                        store.progress(saved(s), true); // 先落库再发；写不进去就停，不冒险
                    }
                }
                Outcome r;
                try {
                    r = interrupted ? recheck(s, body, job, "提交时后端重启了") : submit(s, body, job);
                } catch (RuntimeException e) {
                    // 已经发出去了，出的什么错都不能当成「没提交」
                    log.error("[multi-order] 提交 {} 后出错", key, e);
                    r = new Outcome(false, null, "提交后出错（" + e.getMessage() + "），单可能已经建成，重发前先按车牌查一下", true);
                }
                synchronized (s) {
                    apply(s, job, key, r);
                    same = r.ok ? 0 : r.message.equals(lastWhy) ? same + 1 : 1;
                    lastWhy = r.ok ? null : r.message;
                    if (!job.bodies.isEmpty() && !job.stop) {
                        if (r.halt) {
                            job.stop = true;
                            job.message = "没拿到平台的结果，剩下 " + job.bodies.size() + " 单先不提交";
                        } else if (same >= SAME_FAILURE_LIMIT) {
                            job.stop = true;
                            job.message = "连续 " + same + " 单都因为「" + r.message + "」失败，剩下 " + job.bodies.size() + " 单没有提交";
                        }
                    }
                    progress(s);
                    if (!job.stop && !job.bodies.isEmpty() && job.intervalMs > 0) s.wait(job.intervalMs);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("[multi-order] {} 发单中断", s.owner, e);
            synchronized (s) {
                job.message = "发单中断：" + e.getMessage();
            }
        }
        synchronized (s) {
            // 提交后的异常上面都兜住了，走到这里还是 sending 的只可能是落库失败那一单：没有发出去
            for (Map<String, Object> r : s.rows) if ("sending".equals(r.get("status"))) r.put("status", "pending");
            job.bodies.clear();
            job.finishedAt = now();
            s.rev++;
            try {
                persist(s);
            } catch (RuntimeException e) {
                log.warn("[multi-order] 发单结果写库失败: {}", e.getMessage());
            }
            log.info("[multi-order] {} 发单结束：成功 {} 失败 {} 共 {}", s.owner, job.ok, job.fail, job.total);
            record(s, job);
        }
    }

    private void apply(Sheet s, Job job, String key, Outcome r) {
        mark(s, key, r.ok ? "ok" : "fail", r.caseId, r.message);
        job.bodies.remove(key);
        job.done++;
        if (r.ok) job.ok++;
        else job.fail++;
    }

    private static void mark(Sheet s, String key, String status, String caseId, String message) {
        Map<String, Object> r = s.row(key);
        if (r == null) return;
        r.put("status", status);
        r.put("message", message);
        if (caseId != null) r.put("caseId", caseId);
        s.rev++;
    }

    /** {@code halt}：平台整个没响应，后面的也别发了 */
    private record Outcome(boolean ok, String caseId, String message, boolean halt) {
        Outcome(boolean ok, String caseId, String message) {
            this(ok, caseId, message, false);
        }
    }

    private Outcome submit(Sheet s, Map<String, Object> body, Job job) {
        ApiResponse<Object> r;
        try {
            r = orders.createOrder(body, auth.getCachedToken());
            if (r != null && r.getCode() != 200 && r.getCode() != ExternalOrderController.NO_ANSWER
                    && OrderCreation.looksLikeTokenProblem(r.getMsg())) {
                r = orders.createOrder(body, auth.getCachedToken(true));
            }
        } catch (RuntimeException e) {
            // createOrder 自己兜住了异常，走到这里的是登录没成功：单没有发出去
            return new Outcome(false, null, "登录平台失败：" + e.getMessage());
        }
        if (r == null || r.getCode() == ExternalOrderController.NO_ANSWER) {
            return recheck(s, body, job, r == null ? "平台没有响应" : r.getMsg());
        }
        if (r.getCode() != 200) return new Outcome(false, null, Objects.toString(r.getMsg(), "提交失败"));
        String caseId = OrderCreation.caseIdOf(r.getData());
        return new Outcome(true, caseId.isEmpty() ? null : caseId, caseId.isEmpty() ? "已提交，但返回里没有订单号" : "");
    }

    /**
     * 没收到平台的结果，单可能已经建成：按来源 + 车牌（列表里有同车牌的再比手机号、地址）到平台上查，
     * 这个列表里已经有的单不算。
     */
    private Outcome recheck(Sheet s, Map<String, Object> body, Job job, String why) {
        Set<String> known = new HashSet<>();
        synchronized (s) {
            for (Map<String, Object> r : s.rows) if (!text(r.get("caseId")).isEmpty()) known.add(text(r.get("caseId")));
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("beginDate", job.startedAt.substring(0, 10));
        q.put("endDate", LocalDate.now(PlatformTime.ZONE).toString());
        q.put("caseFromOrgId", body.get("caseFromOrgId"));
        q.put("startRow", 0);
        q.put("maxSize", 200);
        List<String> similar = new ArrayList<>();
        for (long delay : recheckDelaysMs) {
            similar.clear();
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ApiResponse<Object> resp;
            try {
                resp = orders.queryOrderManage(q);
            } catch (RuntimeException e) {
                resp = null;
            }
            if (resp == null || resp.getCode() != 200) {
                return new Outcome(false, null, "没收到平台的结果（" + why + "），也查不了订单列表。单可能已经建成，重发前先按车牌查一下", true);
            }
            List<String> hits = new ArrayList<>();
            for (Object o : RescueAgentTools.rowsOf(resp.getData())) {
                if (!(o instanceof Map<?, ?> m) || known.contains(text(m.get("caseId")))) continue;
                if (!same(m, body, "vehNo", true) || !same(m, body, "userPhone", false)) continue;
                (same(m, body, "rescueAddress", false) ? hits : similar).add(text(m.get("caseId")));
            }
            if (hits.size() == 1) return new Outcome(true, hits.get(0), "平台没返回结果，按车牌查到已经建成");
            if (hits.size() > 1) {
                return new Outcome(false, null, "没收到平台的结果，平台上有 " + hits.size() + " 张同样的单（" + String.join("、", hits)
                        + "），请核对后再决定要不要重发");
            }
        }
        // 地址可能被平台改写过：不能说「没建成」，让人自己看
        if (!similar.isEmpty()) {
            return new Outcome(false, null, "没收到平台的结果，平台上有同车牌的单（" + String.join("、", similar) + "），但救援地址不一样，请核对后再决定要不要重发");
        }
        return new Outcome(false, null, "没收到平台的结果（" + why + "），按车牌没查到新单，可以重新提交");
    }

    /** {@code must=false}：平台那边没给这个字段就不比 */
    private static boolean same(Map<?, ?> found, Map<String, Object> body, String field, boolean must) {
        String a = text(found.get(field));
        String b = text(body.get(field));
        // 手机号平台可能打码（138****0000），打码的不比
        if (a.isEmpty() || a.contains("*")) return !must;
        return a.equals(b);
    }

    /** 后端重启前没发完的接着发：正在提交的那单先到平台查有没有建成，其余照常发 */
    @EventListener(ApplicationReadyEvent.class)
    public void resumeSending() {
        List<MultiOrderStore.Saved> left;
        try {
            left = store.sending();
        } catch (RuntimeException e) {
            log.warn("[multi-order] 读没发完的列表失败: {}", e.getMessage());
            return;
        }
        for (MultiOrderStore.Saved saved : left) {
            Sheet s = sheets.computeIfAbsent(id(saved.owner(), saved.page()), k -> toSheet(saved));
            Job job = s.job;
            if (job == null || job.finishedAt != null) continue;
            // 请求体是开始时存的整份：已经有结果的行去掉
            job.bodies.keySet().removeIf(k -> {
                Map<String, Object> r = s.row(k);
                return r == null || !Set.of("pending", "sending").contains(text(r.get("status")));
            });
            log.info("[multi-order] {} 重启后接着发单，还剩 {} 单", s.owner, job.bodies.size());
            pool.submit(() -> work(s, job));
        }
    }

    /** 记一条后台结果：右上角会弹提醒，AI助手的操作记录里也查得到 */
    private void record(Sheet s, Job job) {
        try {
            List<String> done = new ArrayList<>();
            for (Map<String, Object> r : s.rows) {
                String caseId = text(r.get("caseId"));
                String msg = text(r.get("message"));
                if (!job.startedAt.equals(r.get("sentAt"))) continue; // 之前几次发的、这次没轮到的
                done.add((caseId.isEmpty() ? "✗ " : "✓ ") + text(r.get("vehNo")) + (caseId.isEmpty() ? "" : " 订单号 " + caseId) + (msg.isEmpty() ? "" : "：" + msg));
            }
            int left = job.total - job.done;
            String last = "成功 " + job.ok + " 单，失败 " + job.fail + " 单" + (left > 0 ? "，没有提交 " + left + " 单" : "")
                    + (job.message == null ? "" : "。" + job.message);
            done.add(last);
            String status = job.ok == 0 && job.fail > 0 ? "failed" : job.fail > 0 || job.message != null ? "partial" : "done";
            PendingActions.Pending p = new PendingActions.Pending(UUID.randomUUID().toString(), s.owner, TOOL,
                    new PendingActions.Proposal(LABELS.get(s.page) + " " + job.total + " 单" + ActionLog.BACKGROUND_MARK + "发单）", last, () -> null),
                    Instant.now(), "{\"page\":\"" + s.page + "\"}");
            actionLog.proposed(p);
            actionLog.finished(p.id(), status, Map.of("done", done), "failed".equals(status) ? last : null,
                    Duration.between(java.time.LocalDateTime.parse(job.startedAt, TS), PlatformTime.now()).toMillis());
        } catch (RuntimeException e) {
            log.warn("[multi-order] 记操作记录失败: {}", e.getMessage());
        }
    }

    // ── 模拟 ────────────────────────────────────────────────────

    public Map<String, Object> simulate(String owner, String page, BatchSimulation.Params params) {
        Sheet s = sheet(owner, page);
        String id = batches.startFromPage(params, owner, LABELS.get(page));
        synchronized (s) {
            s.simBatchIds.add(id);
            while (s.simBatchIds.size() > KEEP_SIM_BATCHES) s.simBatchIds.remove(0);
            try {
                persist(s);
            } catch (RuntimeException e) {
                log.warn("[multi-order] 批次 {} 没记到列表上: {}", id, e.getMessage());
            }
        }
        return view(owner, page, null);
    }

    // ── 小工具 ──────────────────────────────────────────────────

    private Sheet sheet(String owner, String page) {
        if (!LABELS.containsKey(page)) throw new IllegalArgumentException("没有这个页面：" + page);
        return sheets.computeIfAbsent(id(owner, page), k -> {
            MultiOrderStore.Saved saved = store.load(owner, page);
            return saved == null ? new Sheet(owner, page) : toSheet(saved);
        });
    }

    private static String id(String owner, String page) {
        return page + "/" + owner;
    }

    private static Sheet toSheet(MultiOrderStore.Saved v) {
        Sheet s = new Sheet(v.owner(), v.page());
        s.rev = v.rev();
        s.rows = v.rows() == null ? new ArrayList<>() : new ArrayList<>(v.rows());
        s.job = Job.of(v.job(), v.bodies());
        s.simBatchIds = v.simBatchIds() == null ? new ArrayList<>() : new ArrayList<>(v.simBatchIds());
        return s;
    }

    private static MultiOrderStore.Saved saved(Sheet s) {
        return new MultiOrderStore.Saved(s.owner, s.page, s.rev, s.rows, s.job == null ? null : s.job.toMap(),
                s.job == null || s.job.bodies.isEmpty() ? null : s.job.bodies, s.simBatchIds);
    }

    private void persist(Sheet s) {
        store.save(saved(s), s.sending());
    }

    /** 发单途中记进度：写不进去只打日志，内存里是对的，下一单还会再写 */
    private void progress(Sheet s) {
        try {
            store.progress(saved(s), s.sending());
        } catch (RuntimeException e) {
            log.warn("[multi-order] 发单进度写库失败: {}", e.getMessage());
        }
    }

    private static List<Map<String, Object>> check(List<Map<String, Object>> rows) {
        if (rows == null) throw new IllegalArgumentException("列表是空的");
        if (rows.size() > MAX_ROWS) throw new IllegalArgumentException("列表最多 " + MAX_ROWS + " 行，先清掉一些");
        Set<String> keys = new HashSet<>();
        for (Map<String, Object> r : rows) {
            if (text(r.get("key")).isEmpty() || !keys.add(text(r.get("key")))) throw new IllegalArgumentException("列表里有重复或没有编号的行，刷新页面再试");
        }
        return copy(rows);
    }

    private static List<Map<String, Object>> copy(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) out.add(new LinkedHashMap<>(r));
        return out;
    }

    private static String now() {
        return PlatformTime.now().format(TS);
    }

    private static String text(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static int num(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }
}
