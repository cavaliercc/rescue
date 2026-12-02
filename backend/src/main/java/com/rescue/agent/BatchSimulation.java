package com.rescue.agent;

import com.rescue.service.TaskService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * 批量模拟：多订单发起页「轮转（多技师）+ 分波次」的服务端版，但按<b>技师各自排队</b>而不是整波等待——
 * 平台规定一位技师同时只能有一个执行中任务，所以每位技师一条队列、一个后台线程：
 * 等技师空闲 → {@link OrderSimulation#run} → 等这单的模拟任务跑完 → 下一单。两位技师并行，谁先跑完谁先接下一单。
 * <p>
 * 已调度给某位技师的单只能进他的队列；其余单按队列长度轮流分配。确认后立刻返回批次号，进度走
 * {@link #status}（页面每 5 s 拉一次）。停止只是不再启动后面的单，已经在跑的任务照常跑完（要停用 task_control）。
 * 批次只在内存里：后端重启后已启动的任务会照常恢复（TaskService 持久化），还没启动的单就不会再启动了。
 */
@Slf4j
@Component
public class BatchSimulation {

    static final int MAX_ORDERS = 10;
    private static final long DEFAULT_POLL_MS = 10_000;
    /** 一单最长等多久（含等技师空闲 + 跑完）：超时就放弃这单、接着排下一单 */
    private static final long DEFAULT_TASK_TIMEOUT_MS = 60 * 60_000L;
    private static final int KEEP_BATCHES = 20;

    private final OrderSimulation sim;
    private final TaskService taskService;
    /** 技师在平台上被别的单占着就不分给他；单测里可以是 null（不查） */
    private final TechBusy techBusy;
    private final long pollMs;
    private final long taskTimeoutMs;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "agent-batch-" + THREADS.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    private static final AtomicInteger THREADS = new AtomicInteger();
    private final Map<String, Batch> batches = new ConcurrentHashMap<>();

    @Autowired
    public BatchSimulation(OrderSimulation sim, TaskService taskService, TechBusy techBusy) {
        this(sim, taskService, techBusy, DEFAULT_POLL_MS, DEFAULT_TASK_TIMEOUT_MS);
    }

    BatchSimulation(OrderSimulation sim, TaskService taskService, long pollMs, long taskTimeoutMs) {
        this(sim, taskService, null, pollMs, taskTimeoutMs);
    }

    BatchSimulation(OrderSimulation sim, TaskService taskService, TechBusy techBusy, long pollMs, long taskTimeoutMs) {
        this.sim = sim;
        this.taskService = taskService;
        this.techBusy = techBusy;
        this.pollMs = pollMs;
        this.taskTimeoutMs = taskTimeoutMs;
    }

    /** 每单共用的模拟参数（技师由批量分配，不在这里） */
    public record Params(List<String> caseIds, List<String> techs, Integer rescueOrgId, double speedKmh,
                         int intervalSeconds, double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos,
                         String stopAfter) {
        public Params(List<String> caseIds, List<String> techs, Integer rescueOrgId, double speedKmh,
                      int intervalSeconds, double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos) {
            this(caseIds, techs, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos, null);
        }
    }

    /** 预览里的一单：分给哪位技师、是不是因为已调度而绑定 */
    public record PlannedItem(String caseId, String techKey, String techName, boolean bound, String orderNote) {
    }

    public record Plan(Params params, List<PlannedItem> items, List<String> warnings) {
        public String title() {
            return "批量模拟 " + items.size() + " 单";
        }

        public String summary() {
            Map<String, List<PlannedItem>> byTech = new LinkedHashMap<>();
            for (PlannedItem it : items) byTech.computeIfAbsent(it.techName(), k -> new ArrayList<>()).add(it);
            List<String> lines = new ArrayList<>();
            lines.add("批量模拟 " + items.size() + " 单，" + byTech.size() + " 位技师各自排队：一单跑完（技师空闲）再启动他的下一单");
            for (Map.Entry<String, List<PlannedItem>> e : byTech.entrySet()) {
                lines.add("· " + e.getKey() + "：");
                for (int i = 0; i < e.getValue().size(); i++) {
                    PlannedItem it = e.getValue().get(i);
                    lines.add("    " + (i + 1) + ". " + it.caseId() + "（" + it.orderNote() + "）" + (it.bound() ? "，已调度给他" : ""));
                }
            }
            lines.add("· 每单：未派单先派单，未调度先调度（救援项目保持原项目），没有目的地随机约 "
                    + params.randomDestKm() + " km 的终点；GPS " + (int) params.speedKmh() + " km/h、每 "
                    + params.intervalSeconds() + " 秒一次"
                    + (params.autoTechnicianFlow() ? "，自动 签收→到达→开始→完成" : "，不自动走技师流程")
                    + (params.autoTechnicianFlow() && params.uploadPhotos() ? "，过程中传照片" : ""));
            if (params.stopAfter() != null) {
                lines.add("· 每单只走到「" + OrderSimulation.STOP_LABEL.get(params.stopAfter()) + "」"
                        + ("dispatched".equals(params.stopAfter()) ? "，不启动模拟" : "就结束，订单停在这一步，技师在平台上仍挂着这单"));
            }
            lines.add("· 确认后在后台跑，可以随时「停止批量」（不再启动后面的单，在跑的照常跑完）");
            for (String w : warnings) lines.add("⚠ " + w);
            return String.join("\n", lines);
        }
    }

    public enum ItemState { WAITING, STARTING, RUNNING, DONE, FAILED, SKIPPED }

    static final class Item {
        final String caseId;
        final String techKey;
        final String techName;
        final boolean bound;
        volatile ItemState state = ItemState.WAITING;
        volatile String taskId;
        volatile String message = "";

        Item(PlannedItem p) {
            this.caseId = p.caseId();
            this.techKey = p.techKey();
            this.techName = p.techName();
            this.bound = p.bound();
        }
    }

    static final class Batch {
        final String id;
        final String owner;
        final LocalDateTime createdAt = com.rescue.util.PlatformTime.now();
        final Params params;
        final List<Item> items;
        final AtomicInteger workersLeft;
        volatile boolean stopRequested;
        volatile LocalDateTime finishedAt;

        Batch(String id, String owner, Params params, List<Item> items, int workers) {
            this.id = id;
            this.owner = owner;
            this.params = params;
            this.items = items;
            this.workersLeft = new AtomicInteger(workers);
        }

        boolean finished() {
            return workersLeft.get() <= 0;
        }
    }

    // ── 预览 ────────────────────────────────────────────────────

    public Plan plan(Params p) {
        Batch active = activeBatch();
        if (active != null) {
            throw new IllegalStateException("已有批量模拟 " + active.id + " 在跑（同一时间只跑一批，技师会冲突），等它跑完或先停止");
        }
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(p.caseIds() == null ? List.of() : p.caseIds()));
        ids.removeIf(s -> s == null || s.isBlank());
        if (ids.size() < 2) throw new IllegalArgumentException("批量至少 2 单；只有一单用 simulate_order");
        if (ids.size() > MAX_ORDERS) throw new IllegalArgumentException("一批最多 " + MAX_ORDERS + " 单（收到 " + ids.size() + "）");
        // 不指定只用 hu / chen（App 账号）；也可以点名救援公司里别的技师（姓名 / 编号），他们的步骤由客服代点
        List<String> techs = p.techs() == null || p.techs().isEmpty() ? OrderSimulation.TECHS
                : p.techs().stream().map(t -> sim.techOf(t.trim()).key()).distinct().toList();

        // 逐单只读预检（不要求技师此刻空闲，批量会排队等）；任何一单不行整批不出确认卡，免得跑一半才发现
        List<String> errors = new ArrayList<>();
        List<OrderSimulation.Plan> checks = new ArrayList<>();
        for (String caseId : ids) {
            try {
                checks.add(sim.check(singleParams(p, caseId, null), false));
            } catch (RuntimeException e) {
                errors.add(caseId + "：" + e.getMessage());
            }
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException("有 " + errors.size() + " 单不能模拟，去掉后再试：\n" + String.join("\n", errors));
        }

        // 技师在平台上被这批以外的单占着（本系统可能查不到）：签收必然失败，不分给他
        List<String> warnings = new ArrayList<>();
        Map<String, TechBusy.Holding> platformBusy = new LinkedHashMap<>();
        if (techBusy != null && p.autoTechnicianFlow() && !"dispatched".equals(p.stopAfter())) {
            for (String t : techs) {
                techBusy.blockingFor(sim.techOf(t).jisId(), 14).stream()
                        .filter(h -> !ids.contains(h.caseId())).findFirst()
                        .ifPresent(h -> platformBusy.put(t, h));
            }
        }
        for (Map.Entry<String, TechBusy.Holding> e : platformBusy.entrySet()) {
            warnings.add(sim.techOf(e.getKey()).name() + " 在平台上被 " + e.getValue().caseId() + "（任务" + e.getValue().taskStatusName()
                    + "）占着，这批不分给他");
        }

        // 已调度的单绑定派单技师；其余按队列长度轮流分（只分给平台上空着的技师）
        Map<String, Integer> load = new LinkedHashMap<>();
        for (String t : techs) if (!platformBusy.containsKey(t)) load.put(t, 0);
        List<PlannedItem> items = new ArrayList<>();
        List<OrderSimulation.Plan> free = new ArrayList<>();
        for (OrderSimulation.Plan c : checks) {
            if (!c.needDispatch()) {
                String key = c.tech().key();
                if (!techs.contains(key)) {
                    throw new IllegalStateException("订单 " + c.params().caseId() + " 已调度给 " + c.tech().name()
                            + "，但这批只用 " + techs.stream().map(t -> sim.techOf(t).name()).toList() + "，把他加上或去掉这单");
                }
                if (platformBusy.containsKey(key)) {
                    throw new IllegalStateException("订单 " + c.params().caseId() + " 已调度给 " + c.tech().name() + "，但他在平台上被 "
                            + platformBusy.get(key).caseId() + " 占着，签收不了；先处理那单（撤回 / 空驶）或去掉这单");
                }
                load.merge(key, 1, Integer::sum);
                items.add(new PlannedItem(c.params().caseId(), key, c.tech().name(), true, noteOf(c)));
            } else {
                free.add(c);
            }
        }
        if (!free.isEmpty() && load.isEmpty()) {
            throw new IllegalStateException("这批能用的技师在平台上都被别的单占着：" + String.join("；", warnings)
                    + "。先处理那些单（撤回 / 空驶），用 tech_busy 可以看详情");
        }
        for (OrderSimulation.Plan c : free) {
            String key = load.entrySet().stream().min(Map.Entry.comparingByValue()).orElseThrow().getKey();
            load.merge(key, 1, Integer::sum);
            items.add(new PlannedItem(c.params().caseId(), key, sim.techOf(key).name(), false, noteOf(c)));
            warnings.addAll(c.warnings().stream().map(w -> c.params().caseId() + "：" + w).toList());
        }
        // 按用户给的顺序展示 / 排队
        items.sort((a, b) -> Integer.compare(ids.indexOf(a.caseId()), ids.indexOf(b.caseId())));
        for (String key : techs) {
            if (!taskService.activeTaskIds(null, sim.techOf(key).jisId()).isEmpty() && load.getOrDefault(key, 0) > 0) {
                warnings.add(sim.techOf(key).name() + " 手上还有任务在跑，他的第一单会等那个任务跑完再启动");
            }
        }
        // 停在中途（签收 / 到达 / 开始）时技师在平台上一直挂着这单，他的下一单 jisSign 必然失败；只派单不占技师
        if (p.stopAfter() != null && !"dispatched".equals(p.stopAfter())) {
            for (Map.Entry<String, Integer> e : load.entrySet()) {
                if (e.getValue() > 1) {
                    throw new IllegalStateException("停在「" + OrderSimulation.STOP_LABEL.get(p.stopAfter()) + "」时技师在平台上会一直挂着这单，"
                            + "每位技师只能分一单；这批 " + sim.techOf(e.getKey()).name() + " 分到了 " + e.getValue() + " 单，减少单数或走完全程");
                }
            }
        }
        return new Plan(new Params(ids, techs, p.rescueOrgId(), p.speedKmh(), p.intervalSeconds(), p.randomDestKm(),
                p.autoTechnicianFlow(), p.uploadPhotos(), p.stopAfter()), List.copyOf(items), warnings);
    }

    private static String noteOf(OrderSimulation.Plan c) {
        return OrderSimulation.str(c.order().get("caseStatusName")) + "，" + OrderSimulation.str(c.order().get("rescueCategoryName"))
                + (c.reassignFrom() == null ? "" : c.retractFirst() ? "，先从「" + c.reassignFrom() + "」收回再派" : "，先从「" + c.reassignFrom() + "」改派");
    }

    private static OrderSimulation.Params singleParams(Params p, String caseId, String tech) {
        return new OrderSimulation.Params(caseId, tech, p.rescueOrgId(), p.speedKmh(), p.intervalSeconds(),
                p.randomDestKm(), p.autoTechnicianFlow(), p.uploadPhotos(), 20, p.stopAfter());
    }

    // ── 执行 ────────────────────────────────────────────────────

    /** 确认后：建批次、每位技师起一个后台线程，立刻返回 */
    public Map<String, Object> start(Plan plan, String owner) {
        synchronized (this) {
            Batch active = activeBatch();
            if (active != null) throw new IllegalStateException("已有批量模拟 " + active.id + " 在跑，等它跑完或先停止");
            List<Item> items = plan.items().stream().map(Item::new).toList();
            Map<String, List<Item>> queues = new LinkedHashMap<>();
            for (Item it : items) queues.computeIfAbsent(it.techKey, k -> new ArrayList<>()).add(it);
            String id = "BATCH_" + UUID.randomUUID().toString().substring(0, 8);
            Batch batch = new Batch(id, owner, plan.params(), items, queues.size());
            batches.put(id, batch);
            trim();
            for (List<Item> q : queues.values()) pool.submit(() -> work(batch, q));
            log.info("[agent] 批量模拟 {} 启动 {} 单，{} 条技师队列，发起人 {}", id, items.size(), queues.size(), owner);

            List<String> done = new ArrayList<>();
            done.add("批量模拟已在后台启动，批次号 " + id);
            for (Map.Entry<String, List<Item>> e : queues.entrySet()) {
                done.add(e.getValue().get(0).techName + "：" + String.join(" → ", e.getValue().stream().map(i -> i.caseId).toList()));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("batchId", id);
            out.put("done", done);
            return out;
        }
    }

    /** 一位技师的队列：等他空闲 → 启动 → 等这单跑完 → 下一单 */
    private void work(Batch batch, List<Item> queue) {
        try {
            for (Item it : queue) {
                if (batch.stopRequested) {
                    it.state = ItemState.SKIPPED;
                    it.message = "批量已停止，没有启动";
                    continue;
                }
                runOne(batch, it);
            }
        } finally {
            if (batch.workersLeft.decrementAndGet() <= 0) {
                batch.finishedAt = com.rescue.util.PlatformTime.now();
                log.info("[agent] 批量模拟 {} 结束：{}", batch.id, counts(batch));
            }
        }
    }

    private void runOne(Batch batch, Item it) {
        long deadline = System.currentTimeMillis() + taskTimeoutMs;
        try {
            String jisId = sim.techOf(it.techKey).jisId();
            it.message = "等 " + it.techName + " 手上的任务跑完";
            if (!waitUntil(() -> taskService.activeTaskIds(null, jisId).isEmpty(), batch, deadline)) {
                finishWaiting(batch, it, "等技师空闲超时");
                return;
            }
            it.state = ItemState.STARTING;
            it.message = "派单 / 调度 / 规划路线…";
            OrderSimulation.Result r = sim.run(singleParams(batch.params, it.caseId, it.techKey));
            if (r.taskId() == null) {
                // 只派单调度：没有模拟任务，派完就算这单完成
                it.state = ItemState.DONE;
                it.message = "已调度给 " + it.techName + "，没有启动模拟";
                return;
            }
            it.taskId = r.taskId();
            it.state = ItemState.RUNNING;
            it.message = r.routeKm() + " km，" + r.totalPoints() + " 个上报点，约 " + r.estimatedMinutes() + " 分钟";
            String taskId = r.taskId();
            // 停止批量不打断已启动的任务：这里不看 stopRequested，等它自己跑完
            boolean ended = waitUntil(() -> finished(taskId), null, deadline);
            if (!ended) {
                it.state = ItemState.FAILED;
                it.message = "跑了超过 " + taskTimeoutMs / 60_000 + " 分钟还没结束，不再等它，接着排下一单";
                return;
            }
            TaskService.TaskStatus st = taskService.getStatus(taskId);
            boolean reached = st.getStopAfter() == null ? st.isCompleted() : switch (st.getStopAfter()) {
                case "signed" -> st.isSigned();
                case "arrived" -> st.isArrived();
                default -> st.isStarted();
            };
            boolean ok = "completed".equals(String.valueOf(st.getState())) && (!st.isAutoTechnicianFlow() || reached);
            String goal = st.getStopAfter() == null ? "完成" : OrderSimulation.STOP_LABEL.get(st.getStopAfter());
            it.state = ok ? ItemState.DONE : ItemState.FAILED;
            it.message = ok ? (st.getStopAfter() == null ? "已跑完" : "已停在「" + goal + "」")
                    : ("stopped".equals(String.valueOf(st.getState())) ? "任务被停止" : "路线跑完但技师流程没走到「" + goal + "」，看任务日志");
        } catch (RuntimeException e) {
            it.state = ItemState.FAILED;
            it.message = e.getMessage();
            log.warn("[agent] 批量 {} 订单 {} 失败: {}", batch.id, it.caseId, e.getMessage());
        }
    }

    private void finishWaiting(Batch batch, Item it, String timeoutMsg) {
        if (batch.stopRequested) {
            it.state = ItemState.SKIPPED;
            it.message = "批量已停止，没有启动";
        } else {
            it.state = ItemState.FAILED;
            it.message = timeoutMsg;
        }
    }

    private boolean finished(String taskId) {
        try {
            String s = String.valueOf(taskService.getStatus(taskId).getState());
            return "completed".equals(s) || "stopped".equals(s);
        } catch (RuntimeException e) {
            return true; // 任务查不到了（被清理），当它结束
        }
    }

    /** 轮询到条件成立；batch 非空时遇到停止请求就放弃（返回 false） */
    private boolean waitUntil(BooleanSupplier cond, Batch batch, long deadline) {
        while (true) {
            if (cond.getAsBoolean()) return true;
            if (batch != null && batch.stopRequested) return false;
            if (System.currentTimeMillis() > deadline) return false;
            try {
                Thread.sleep(pollMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    // ── 查询 / 停止 ─────────────────────────────────────────────

    /** batchId 为空 = 最近一批 */
    public Map<String, Object> status(String batchId) {
        Batch b = batchId == null || batchId.isBlank() ? latest() : batches.get(batchId);
        if (b == null) throw new IllegalStateException(batchId == null || batchId.isBlank() ? "还没有批量模拟" : "没有批次 " + batchId + "（后端重启后批次记录会丢失）");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchId", b.id);
        out.put("state", b.finished() ? (b.stopRequested ? "stopped" : "finished") : (b.stopRequested ? "stopping" : "running"));
        out.put("createdAt", b.createdAt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        if (b.finishedAt != null) out.put("finishedAt", b.finishedAt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        out.put("counts", counts(b));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Item it : b.items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseId", it.caseId);
            row.put("tech", it.techName);
            row.put("bound", it.bound);
            row.put("state", it.state.name().toLowerCase());
            row.put("message", it.message);
            if (it.taskId != null) {
                row.put("taskId", it.taskId);
                try {
                    TaskService.TaskStatus st = taskService.getStatus(it.taskId);
                    row.put("taskState", st.getState());
                    row.put("progress", st.getProgress());
                    row.put("signed", st.isSigned());
                    row.put("arrived", st.isArrived());
                    row.put("started", st.isStarted());
                    row.put("completed", st.isCompleted());
                    row.put("photoMessage", st.getPhotoMessage());
                    row.put("stopAfter", st.getStopAfter());
                } catch (RuntimeException ignored) {
                    // 任务记录没了：只回批次自己的状态
                }
            }
            rows.add(row);
        }
        out.put("items", rows);
        return out;
    }

    /** 不再启动后面的单；已启动的任务照常跑完 */
    public Map<String, Object> stop(String batchId) {
        Batch b = batchId == null || batchId.isBlank() ? activeBatch() : batches.get(batchId);
        if (b == null) throw new IllegalStateException("没有在跑的批量模拟");
        if (b.finished()) throw new IllegalStateException("批次 " + b.id + " 已经结束了");
        b.stopRequested = true;
        log.info("[agent] 批量模拟 {} 请求停止", b.id);
        return status(b.id);
    }

    Batch activeBatch() {
        return batches.values().stream().filter(b -> !b.finished()).findFirst().orElse(null);
    }

    private Batch latest() {
        return batches.values().stream().max((a, b) -> a.createdAt.compareTo(b.createdAt)).orElse(null);
    }

    private static Map<String, Integer> counts(Batch b) {
        Map<String, Integer> c = new LinkedHashMap<>();
        for (ItemState s : ItemState.values()) c.put(s.name().toLowerCase(), 0);
        for (Item it : b.items) c.merge(it.state.name().toLowerCase(), 1, Integer::sum);
        return c;
    }

    private void trim() {
        if (batches.size() <= KEEP_BATCHES) return;
        batches.values().stream().filter(Batch::finished)
                .sorted((a, b) -> a.createdAt.compareTo(b.createdAt))
                .limit(batches.size() - KEEP_BATCHES)
                .map(b -> b.id).toList()
                .forEach(batches::remove);
    }

    Set<String> batchIds() {
        return batches.keySet();
    }
}
