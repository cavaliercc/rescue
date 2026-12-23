package com.rescue.agent;

import com.rescue.service.TaskService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 批量模拟：多订单发起页「轮转（多技师）+ 分波次」的服务端版，但按<b>技师各自排队</b>而不是整波等待——
 * 平台规定一位技师同时只能有一个执行中任务，所以每位技师一条队列、一个后台线程：
 * 等技师空闲 → {@link OrderSimulation#run} → 等这单的模拟任务跑完 → 下一单。各位技师并行，谁先跑完谁先接下一单。
 * 不点名技师时用救援公司（1057）所有绑了车的技师：hu / chen 用 App 账号，其他人由客服账号代点（KEFU 通道）。
 * <p>
 * 已调度给某位技师的单只能进他的队列；其余单按队列长度轮流分配。确认后立刻返回批次号，进度走
 * {@link #status}（页面每 5 s 拉一次）。停止只是不再启动后面的单，已经在跑的任务照常跑完（要停用 task_control）。
 * 批次落库（{@link BatchStore}，agent_batch 表）：后端重启后 {@link #resumeSaved} 把没跑完的批次接着排——
 * 已启动的单接着等它的任务跑完（任务本身由 TaskService 恢复），没启动的照常启动；重启那一刻正在派单 / 调度 / 启动的单
 * 结果不确定，能在本系统找到它的活跃任务就接着等，找不到就记失败、不重做（免得重复派单）。
 * <p>
 * 两个入口：AI助手先 {@link #plan} 出确认卡再 {@link #start}，有一单不行整批不出卡；多订单发起页走 {@link #startFromPage}，
 * 立刻返回批次号，检查和分技师在后台做，检查不过的单记失败、其余照跑。
 */
@Slf4j
@Component
public class BatchSimulation {

    static final int MAX_ORDERS = 10;
    /** 页面发起的一批最多几单（和页面「条数」上限一致） */
    static final int MAX_PAGE_ORDERS = 200;
    private static final int MAX_NOTES = 10;
    /** 检查订单时几单一起查 */
    private static final int PARALLEL_CHECKS = 4;
    private static final long DEFAULT_POLL_MS = 10_000;
    /** 一单至少等这么久（含等技师空闲 + 跑完）；路线长的按预计时长放宽，见 {@link #awaitTask}。超时就放弃这单、接着排下一单 */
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
    private final ExecutorService checkPool = Executors.newFixedThreadPool(PARALLEL_CHECKS, r -> {
        Thread t = new Thread(r, "batch-check");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Batch> batches = new ConcurrentHashMap<>();
    /** 批次落库；单测里是 null（只在内存） */
    private BatchStore store;

    private OrderSettlement settlement;
    private ActionLog actionLog = ActionLog.NOOP;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSettlement(OrderSettlement settlement) {
        this.settlement = settlement;
    }

    /** 批次跑完记一条「（后台跑完）」操作记录：页面据此弹提醒，操作记录里也查得到 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setActionLog(ActionLog actionLog) {
        this.actionLog = actionLog == null ? ActionLog.NOOP : actionLog;
    }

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

    @Autowired(required = false)
    void setStore(BatchStore store) {
        this.store = store;
    }

    /** 每单共用的模拟参数（技师由批量分配，不在这里） */
    public record Params(List<String> caseIds, List<String> techs, Integer rescueOrgId, double speedKmh,
                         int intervalSeconds, double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos,
                         String stopAfter, String settleStopAt, double maxRouteKm, SimOptions options) {
        public Params(List<String> caseIds, List<String> techs, Integer rescueOrgId, double speedKmh,
                      int intervalSeconds, double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos,
                      String stopAfter, String settleStopAt, double maxRouteKm) {
            this(caseIds, techs, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos,
                    stopAfter, settleStopAt, maxRouteKm, null);
        }

        Params with(List<String> ids, List<String> keys) {
            return new Params(ids, keys, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos,
                    stopAfter, settleStopAt, maxRouteKm, options);
        }

        public Params(List<String> caseIds, List<String> techs, Integer rescueOrgId, double speedKmh,
                      int intervalSeconds, double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos) {
            this(caseIds, techs, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos, null);
        }

        public Params(List<String> caseIds, List<String> techs, Integer rescueOrgId, double speedKmh,
                      int intervalSeconds, double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos,
                      String stopAfter) {
            this(caseIds, techs, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos,
                    stopAfter, null);
        }

        public Params(List<String> caseIds, List<String> techs, Integer rescueOrgId, double speedKmh,
                      int intervalSeconds, double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos,
                      String stopAfter, String settleStopAt) {
            this(caseIds, techs, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos,
                    stopAfter, settleStopAt, 0);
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
            lines.add("批量模拟 " + items.size() + " 单，" + byTech.size() + " 位技师并行、各自排队：一单跑完（技师空闲）再启动他的下一单");
            for (Map.Entry<String, List<PlannedItem>> e : byTech.entrySet()) {
                lines.add("· " + e.getKey() + "：");
                for (int i = 0; i < e.getValue().size(); i++) {
                    PlannedItem it = e.getValue().get(i);
                    lines.add("    " + (i + 1) + ". " + it.caseId() + "（" + it.orderNote() + "）" + (it.bound() ? "，已调度给他" : ""));
                }
            }
            List<String> kefu = items.stream().filter(it -> !OrderSimulation.TECHS.contains(it.techKey()))
                    .map(PlannedItem::techName).distinct().toList();
            if (!kefu.isEmpty()) {
                lines.add("· " + String.join("、", kefu) + " 没有 App 账号：签收 / 到达 / 开始 / 完成由客服账号代点，照片照常，不报位置");
            }
            lines.add("· 每单：未派单先派单，未调度先调度（救援项目保持原项目），没有目的地随机约 "
                    + (params.maxRouteKm() > 0 ? params.maxRouteKm() : params.randomDestKm()) + " km 的终点"
                    + (params.maxRouteKm() > 0 ? "，有目的地的只跑前 " + params.maxRouteKm() + " km（轨迹停在半路，平台目的地不变）" : "")
                    + "；GPS " + (int) params.speedKmh() + " km/h、每 "
                    + params.intervalSeconds() + " 秒一次"
                    + (params.autoTechnicianFlow() ? "，自动 签收→到达→开始→完成" : "，不自动走技师流程")
                    + (params.autoTechnicianFlow() && params.uploadPhotos() ? "，过程中传照片" : ""));
            if (params.stopAfter() != null) {
                lines.add("· 每单只走到「" + OrderSimulation.STOP_LABEL.get(params.stopAfter()) + "」"
                        + ("dispatched".equals(params.stopAfter()) ? "，不启动模拟" : "就结束，订单停在这一步，技师在平台上仍挂着这单"));
            }
            if (params.settleStopAt() != null) {
                lines.add("· 每单跑完后排进后台自动走核算到「" + OrderSettlement.STOP_LABEL.get(params.settleStopAt())
                        + "」（等核算记录生成，一次走一单，每单结果各记一条操作记录）");
            }
            if (params.techs() != null && params.techs().size() > 1 && items.stream().anyMatch(it -> !it.bound())) {
                lines.add("· 技师要是因违规被平台禁止接单，他的单自动换给这批里同公司的其他技师");
            }
            lines.add("· 确认后在后台跑，可以随时「停止批量」（不再启动后面的单，在跑的照常跑完）");
            for (String w : warnings) lines.add("⚠ " + w);
            return String.join("\n", lines);
        }
    }

    public enum ItemState { WAITING, STARTING, RUNNING, DONE, FAILED, SKIPPED }

    static final class Item {
        final String caseId;
        /** 技师被平台禁止接单时会换人 */
        volatile String techKey;
        volatile String techName;
        volatile boolean bound;
        volatile String swapNote = "";
        volatile ItemState state = ItemState.WAITING;
        volatile String taskId;
        volatile String message = "";

        Item(PlannedItem p) {
            this(p.caseId(), p.techKey(), p.techName(), p.bound());
        }

        Item(String caseId, String techKey, String techName, boolean bound) {
            this.caseId = caseId;
            this.techKey = techKey;
            this.techName = techName;
            this.bound = bound;
        }

        boolean ended() {
            return state == ItemState.DONE || state == ItemState.FAILED || state == ItemState.SKIPPED;
        }
    }

    static final class Batch {
        final String id;
        final String owner;
        final LocalDateTime createdAt;
        volatile Params params;
        /** 哪个页面发起的（多订单发起 / 多任务预派单）；AI助手发起的是 null */
        String source;
        final List<Item> items;
        /** 页面发起的批次还在检查订单、分技师 */
        volatile boolean preparing;
        /** 页面发起的批次没有确认卡，分技师时的提醒（谁被占着没分给他 …）放这里给页面显示 */
        volatile List<String> notes = List.of();
        final AtomicInteger workersLeft;
        /** 每位技师一把锁：换人后别的队列也可能用他，保证他同时只跑这批里的一单 */
        final Map<String, java.util.concurrent.locks.ReentrantLock> techLocks = new ConcurrentHashMap<>();
        volatile boolean stopRequested;
        volatile LocalDateTime finishedAt;

        Batch(String id, String owner, Params params, List<Item> items, int workers) {
            this(id, owner, params, items, workers, com.rescue.util.PlatformTime.now());
        }

        Batch(String id, String owner, Params params, List<Item> items, int workers, LocalDateTime createdAt) {
            this.id = id;
            this.createdAt = createdAt;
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
        requireIdle();
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(p.caseIds() == null ? List.of() : p.caseIds()));
        ids.removeIf(s -> s == null || s.isBlank());
        if (ids.size() < 2) throw new IllegalArgumentException("批量至少 2 单；只有一单用 simulate_order");
        if (ids.size() > MAX_ORDERS) throw new IllegalArgumentException("一批最多 " + MAX_ORDERS + " 单（收到 " + ids.size() + "）");
        // 逐单只读预检（不要求技师此刻空闲，批量会排队等）；任何一单不行整批不出确认卡，免得跑一半才发现
        List<String> errors = new ArrayList<>();
        List<OrderSimulation.Plan> checks = new ArrayList<>();
        Map<String, String> failed = new ConcurrentHashMap<>();
        Map<String, OrderSimulation.Plan> passed = checkAll(p, ids, failed::put, () -> false);
        for (String caseId : ids) {
            if (passed.containsKey(caseId)) checks.add(passed.get(caseId));
            else errors.add(caseId + "：" + failed.get(caseId));
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException("有 " + errors.size() + " 单不能模拟，去掉后再试：\n" + String.join("\n", errors));
        }
        if (p.settleStopAt() != null) {
            if (settlement == null) throw new IllegalStateException("核算链没启用，不能跑完自动结算");
            if (p.stopAfter() != null) throw new IllegalStateException("停在中途的单不会完成，没有核算记录；要自动结算就得走完全程");
            if (!p.autoTechnicianFlow()) throw new IllegalStateException("不自动走技师流程订单不会完成，没有核算记录；要自动结算就打开技师流程");
            for (OrderSimulation.Plan c : checks) {
                Integer from = OrderSimulation.intOrNull(c.order().get("caseFromOrgId"));
                try {
                    settlement.requireAccounts(c.rescueOrgId(), from == null ? -1 : from, p.settleStopAt());
                } catch (RuntimeException e) {
                    errors.add(c.params().caseId() + "：跑完结算不了——" + e.getMessage());
                }
            }
            if (!errors.isEmpty()) {
                throw new IllegalStateException("有 " + errors.size() + " 单跑完没法自动结算，去掉这些单或不要自动结算：\n"
                        + String.join("\n", errors));
            }
        }
        Allocation a = allocate(p, ids, checks, null);
        return new Plan(p.with(ids, a.techs()), a.items(), a.warnings());
    }

    /**
     * 逐单只读预检，几单一起查。第一单单独查：顺带把坐席 / 供应商 / 技师都登录好，后面并行的就不会各登一遍。
     *
     * @param failed    检查不过的单：订单号、原因
     * @param cancelled 变成 true 就不再查后面的（那些单既不在返回里，也不进 failed）
     */
    private Map<String, OrderSimulation.Plan> checkAll(Params p, List<String> ids, BiConsumer<String, String> failed,
                                                       BooleanSupplier cancelled) {
        Map<String, OrderSimulation.Plan> ok = new ConcurrentHashMap<>();
        Consumer<String> one = caseId -> {
            if (cancelled.getAsBoolean()) return;
            try {
                ok.put(caseId, sim.check(singleParams(p, caseId, null), false));
            } catch (RuntimeException e) {
                failed.accept(caseId, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        };
        if (ids.isEmpty()) return ok;
        one.accept(ids.get(0));
        List<CompletableFuture<Void>> jobs = new ArrayList<>();
        for (String id : ids.subList(1, ids.size())) jobs.add(CompletableFuture.runAsync(() -> one.accept(id), checkPool));
        jobs.forEach(CompletableFuture::join);
        return ok;
    }

    /** 谁跑哪单 */
    private record Allocation(List<String> techs, List<PlannedItem> items, List<String> warnings) {
    }

    /**
     * 把检查过的单分给技师。
     *
     * @param reject 某一单分不了时怎么办：null = 抛出去（AI助手：整批不出确认卡）；不为 null = 告诉它订单号和原因，这单不分、其余照分（页面）
     */
    private Allocation allocate(Params p, List<String> ids, List<OrderSimulation.Plan> checks, BiConsumer<String, String> reject) {
        BiConsumer<String, String> refuse = reject != null ? reject : (caseId, why) -> {
            throw new IllegalStateException(why);
        };
        // 点名了就用点名的（姓名 / 编号 / hu / chen）；不点名用救援公司所有绑了车的技师（hu / chen 之外的由客服代点）
        boolean named = p.techs() != null && !p.techs().isEmpty();
        List<String> techs = named
                ? p.techs().stream().map(t -> sim.techOf(t.trim()).key()).distinct().toList()
                : defaultTechs(checks);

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
                boolean chosen = techs.contains(key);
                // 页面：已调度的单只能由派单技师跑，没勾他也照跑这一单（load 里不加他，别的单不会分给他）
                if (!chosen && reject == null) {
                    refuse.accept(c.params().caseId(), "订单 " + c.params().caseId() + " 已调度给 " + c.tech().name()
                            + "，但这批只用 " + techs.stream().map(t -> sim.techOf(t).name()).toList() + "，把他加上或去掉这单");
                    continue;
                }
                if (platformBusy.containsKey(key)) {
                    refuse.accept(c.params().caseId(), "订单 " + c.params().caseId() + " 已调度给 " + c.tech().name() + "，但他在平台上被 "
                            + platformBusy.get(key).caseId() + " 占着，签收不了；先处理那单（撤回 / 空驶）或去掉这单");
                    continue;
                }
                if (chosen) load.merge(key, 1, Integer::sum);
                items.add(new PlannedItem(c.params().caseId(), key, c.tech().name(), true, noteOf(c)));
            } else {
                free.add(c);
            }
        }
        if (!free.isEmpty() && load.isEmpty()) {
            String why = "这批能用的技师在平台上都被别的单占着：" + String.join("；", warnings) + "。先处理那些单（撤回 / 空驶）";
            if (reject == null) throw new IllegalStateException(why + "，用 tech_busy 可以看详情");
            for (OrderSimulation.Plan c : free) refuse.accept(c.params().caseId(), why);
            free.clear();
        }
        for (OrderSimulation.Plan c : free) {
            String key = load.entrySet().stream().min(Map.Entry.comparingByValue()).orElseThrow().getKey();
            load.merge(key, 1, Integer::sum);
            items.add(new PlannedItem(c.params().caseId(), key, sim.techOf(key).name(), false, noteOf(c)));
            warnings.addAll(c.warnings().stream().filter(w -> !OrderSimulation.AUTO_DUTY_NOTE.equals(w)).map(w -> c.params().caseId() + "：" + w).toList());
        }
        // 按用户给的顺序展示 / 排队
        items.sort((a, b) -> Integer.compare(ids.indexOf(a.caseId()), ids.indexOf(b.caseId())));
        for (String key : techs) {
            if (!taskService.activeTaskIds(null, sim.techOf(key).jisId()).isEmpty() && load.getOrDefault(key, 0) > 0) {
                warnings.add(sim.techOf(key).name() + " 手上还有任务在跑，他的第一单会等那个任务跑完再启动");
            }
        }
        if (p.autoTechnicianFlow() && !"dispatched".equals(p.stopAfter()) && taskService.isAutoOnDuty()
                && items.stream().anyMatch(it -> OrderSimulation.TECHS.contains(it.techKey()))) {
            warnings.add(OrderSimulation.AUTO_DUTY_NOTE);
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
        return new Allocation(techs, List.copyOf(items), warnings);
    }

    /**
     * 不点名时的技师：救援公司里所有能模拟的技师（先 hu / chen，再其他绑了车的），本系统手上有任务的先不排
     * （全都有任务才排他们，排队等）；已调度单的派单技师一定在内。
     */
    private List<String> defaultTechs(List<OrderSimulation.Plan> checks) {
        List<OrderSimulation.Tech> all = sim.candidates();
        List<String> out = new ArrayList<>();
        for (OrderSimulation.Tech t : all) {
            if (taskService.activeTaskIds(null, t.jisId()).isEmpty() && !sim.isBanned(t.jisId())) out.add(t.key());
        }
        if (out.isEmpty()) all.forEach(t -> out.add(t.key()));
        for (OrderSimulation.Plan c : checks) {
            if (!c.needDispatch() && !out.contains(c.tech().key())) out.add(c.tech().key());
        }
        return out;
    }

    private static String noteOf(OrderSimulation.Plan c) {
        return OrderSimulation.str(c.order().get("caseStatusName")) + "，" + OrderSimulation.str(c.order().get("rescueCategoryName"))
                + (c.reassignFrom() == null ? "" : c.retractFirst() ? "，先从「" + c.reassignFrom() + "」收回再派" : "，先从「" + c.reassignFrom() + "」改派");
    }

    private static OrderSimulation.Params singleParams(Params p, String caseId, String tech) {
        int estArr = p.options() == null || p.options().estArrDur() == null ? SimOptions.DEFAULT_EST_ARR : p.options().estArrDur();
        return new OrderSimulation.Params(caseId, tech, p.rescueOrgId(), p.speedKmh(), p.intervalSeconds(),
                p.randomDestKm(), p.autoTechnicianFlow(), p.uploadPhotos(), estArr, p.stopAfter(), p.maxRouteKm(), p.options());
    }

    // ── 执行 ────────────────────────────────────────────────────

    /** 确认后：建批次、每位技师起一个后台线程，立刻返回 */
    public Map<String, Object> start(Plan plan, String owner) {
        synchronized (this) {
            Batch active = activeBatch();
            if (active != null) throw new IllegalStateException("已有批量模拟 " + active.id + " 在跑，等它跑完或先停止");
            List<Item> items = plan.items().stream().map(Item::new).toList();
            Batch batch = register(owner, plan.params(), items);
            String id = batch.id;
            Map<String, List<Item>> queues = launch(batch);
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

    /**
     * 多订单发起页发起：立刻返回批次号，检查订单 / 分技师放到后台（一单约 1 秒，几十单不能让页面干等）。
     * 检查不过的单记失败，其余照跑。
     *
     * @param source 页面名，跑完的提醒以它开头
     */
    public String startFromPage(Params p, String owner, String source) {
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(p.caseIds()));
        if (ids.isEmpty()) throw new IllegalArgumentException("没有要模拟的订单");
        if (ids.size() > MAX_PAGE_ORDERS) throw new IllegalArgumentException("一批最多 " + MAX_PAGE_ORDERS + " 单（收到 " + ids.size() + "）");
        synchronized (this) {
            requireIdle();
            List<Item> items = ids.stream().map(id -> new Item(id, "", "", false)).toList();
            for (Item it : items) it.message = "等待检查";
            Batch batch = register(owner, p.with(ids, p.techs()), items);
            batch.source = source;
            batch.preparing = true;
            persist(batch);
            pool.submit(() -> prepare(batch));
            log.info("[agent] 批量模拟 {} 由页面发起 {} 单，发起人 {}", batch.id, items.size(), owner);
            return batch.id;
        }
    }

    /** 逐单检查 → 分技师 → 开跑 */
    private void prepare(Batch b) {
        try {
            Map<String, Item> open = new LinkedHashMap<>();
            for (Item it : b.items) if (!it.ended()) open.put(it.caseId, it);
            BiConsumer<String, String> fail = (caseId, why) -> set(b, open.get(caseId), ItemState.FAILED, why);
            List<String> ids = List.copyOf(open.keySet());
            Map<String, OrderSimulation.Plan> passed = checkAll(b.params, ids, fail, () -> b.stopRequested);
            List<OrderSimulation.Plan> checks = ids.stream().map(passed::get).filter(java.util.Objects::nonNull).toList();
            if (!checks.isEmpty() && !b.stopRequested) {
                Allocation a = allocate(b.params, ids, checks, fail);
                for (PlannedItem pi : a.items()) {
                    Item it = open.get(pi.caseId());
                    it.techKey = pi.techKey();
                    it.techName = pi.techName();
                    it.bound = pi.bound();
                    it.message = "排队等 " + pi.techName();
                }
                b.params = b.params.with(b.params.caseIds(), a.techs());
                b.notes = a.warnings().stream().filter(w -> !OrderSimulation.AUTO_DUTY_NOTE.equals(w)).limit(MAX_NOTES).toList();
            }
        } catch (RuntimeException e) {
            // 技师登录不上、能用的技师都被占着……：这批谁也跑不了
            log.warn("[agent] 批量 {} 分技师失败: {}", b.id, e.getMessage());
            for (Item it : b.items) if (!it.ended()) set(b, it, ItemState.FAILED, e.getMessage());
        }
        if (b.stopRequested) {
            for (Item it : b.items) if (!it.ended()) set(b, it, ItemState.SKIPPED, "批量已停止，没有启动");
        }
        b.preparing = false;
        launch(b);
    }

    private Batch register(String owner, Params params, List<Item> items) {
        // 先记 1：排好队之前也算在跑，不会被别的批次插进来
        Batch batch = new Batch("BATCH_" + UUID.randomUUID().toString().substring(0, 8), owner, params, items, 1);
        batches.put(batch.id, batch);
        trim();
        return batch;
    }

    /** 没结束的单按技师排队，一条队列一个线程；一单都不剩就直接收尾 */
    private Map<String, List<Item>> launch(Batch b) {
        Map<String, List<Item>> queues = new LinkedHashMap<>();
        for (Item it : b.items) if (!it.ended()) queues.computeIfAbsent(it.techKey, k -> new ArrayList<>()).add(it);
        b.workersLeft.set(queues.size());
        if (queues.isEmpty()) {
            b.finishedAt = com.rescue.util.PlatformTime.now();
            persist(b);
            log.info("[agent] 批量模拟 {} 没有要跑的单，记为结束：{}", b.id, counts(b));
            recordFinish(b);
            return queues;
        }
        persist(b);
        for (List<Item> q : queues.values()) pool.submit(() -> work(b, q));
        return queues;
    }

    /** 一位技师的队列：等他空闲 → 启动 → 等这单跑完 → 下一单 */
    private void work(Batch batch, List<Item> queue) {
        try {
            for (Item it : queue) {
                if (it.ended()) continue; // 重启前已经有结果
                if (it.state == ItemState.RUNNING && it.taskId != null) {
                    // 重启前已启动：接着等它跑完
                    awaitTask(batch, it, System.currentTimeMillis() + taskTimeoutMs);
                    continue;
                }
                if (batch.stopRequested) {
                    set(batch, it, ItemState.SKIPPED, "批量已停止，没有启动");
                    continue;
                }
                runOne(batch, it);
            }
        } finally {
            if (batch.workersLeft.decrementAndGet() <= 0) {
                batch.finishedAt = com.rescue.util.PlatformTime.now();
                log.info("[agent] 批量模拟 {} 结束：{}", batch.id, counts(batch));
                recordFinish(batch);
            }
            persist(batch);
        }
    }

    private void runOne(Batch batch, Item it) {
        long deadline = System.currentTimeMillis() + taskTimeoutMs;
        Set<String> tried = new java.util.HashSet<>();
        try {
            // 这位技师前面的单已经被拒过：别再试，直接换（没得换就照常试一次）
            if (!it.bound && sim.isBanned(sim.techOf(it.techKey).jisId())) swapTech(batch, it, tried);
            while (true) {
                try {
                    runWith(batch, it, sim.techOf(it.techKey).jisId(), deadline);
                    return;
                } catch (OrderSimulation.TechBannedException e) {
                    if (!swapTech(batch, it, tried)) {
                        set(batch, it, ItemState.FAILED, e.getMessage() + "（这批里没有同公司的其他技师可换）");
                        return;
                    }
                }
            }
        } catch (RuntimeException e) {
            set(batch, it, ItemState.FAILED, e.getMessage());
            log.warn("[agent] 批量 {} 订单 {} 失败: {}", batch.id, it.caseId, e.getMessage());
        }
    }

    /** 用这位技师跑这单并等它结束；全程占着他的锁 */
    private void runWith(Batch batch, Item it, String jisId, long deadline) {
        java.util.concurrent.locks.ReentrantLock lock = batch.techLocks.computeIfAbsent(jisId,
                k -> new java.util.concurrent.locks.ReentrantLock());
        it.message = it.swapNote + "等 " + it.techName + " 手上的任务跑完";
        if (!waitUntil(lock::tryLock, batch, deadline)) {
            finishWaiting(batch, it, "等技师空闲超时");
            return;
        }
        try {
            if (!waitUntil(() -> taskService.activeTaskIds(null, jisId).isEmpty(), batch, deadline)) {
                finishWaiting(batch, it, "等技师空闲超时");
                return;
            }
            set(batch, it, ItemState.STARTING, "派单 / 调度 / 规划路线…");
            OrderSimulation.Result r = sim.run(singleParams(batch.params, it.caseId, it.techKey));
            if (r.taskId() == null) {
                // 只派单调度：没有模拟任务，派完就算这单完成
                set(batch, it, ItemState.DONE, "已调度给 " + it.techName + "，没有启动模拟");
                return;
            }
            it.taskId = r.taskId();
            set(batch, it, ItemState.RUNNING, r.routeKm() + " km，" + r.totalPoints() + " 个上报点，约 " + r.estimatedMinutes() + " 分钟"
                    + r.done().stream().filter(s -> s.startsWith("随机终点")).findFirst().map(s -> "；" + s).orElse(""));
            awaitTask(batch, it, deadline);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 技师被平台禁止接单：把这单换给这批里同公司、没试过、没被禁、没被批外的单占着的技师，挑剩余单数最少的。
     * 只在这批用到的技师里换（点名了几位就只在这几位里）。没有人选返回 false，单子不变。
     */
    private boolean swapTech(Batch batch, Item it, Set<String> tried) {
        OrderSimulation.Tech cur = sim.techOf(it.techKey);
        tried.add(cur.jisId());
        boolean midway = batch.params.stopAfter() != null && !"dispatched".equals(batch.params.stopAfter());
        Set<String> ours = batch.items.stream().map(i -> i.caseId).collect(java.util.stream.Collectors.toSet());
        OrderSimulation.Tech best = null;
        long bestLoad = Long.MAX_VALUE;
        for (String key : batch.params.techs()) {
            OrderSimulation.Tech t = sim.techOf(key);
            if (tried.contains(t.jisId()) || sim.isBanned(t.jisId()) || sim.companyOf(t) != sim.companyOf(cur)) continue;
            long load = batch.items.stream().filter(i -> i != it && i.techKey.equals(key))
                    .filter(i -> midway ? i.state != ItemState.FAILED && i.state != ItemState.SKIPPED : !i.ended()).count();
            if (midway && load > 0) continue; // 停在中途时他会一直挂着自己那单
            if (load >= bestLoad) continue;
            if (techBusy != null && batch.params.autoTechnicianFlow() && !"dispatched".equals(batch.params.stopAfter())
                    && techBusy.blockingFor(t.jisId(), 14).stream().anyMatch(h -> !ours.contains(h.caseId()))) continue;
            best = t;
            bestLoad = load;
        }
        if (best == null) return false;
        it.swapNote = cur.name() + " 因违规被平台禁止接单，换成 " + best.name() + "；";
        it.techKey = best.key();
        it.techName = best.name();
        set(batch, it, ItemState.WAITING, "等 " + best.name() + " 空闲");
        log.info("[agent] 批量 {} 订单 {}：{} 被禁止接单，换成 {}", batch.id, it.caseId, cur.name(), best.name());
        return true;
    }

    /** 等已启动的这单跑完，按停止点判定成败 */
    private void awaitTask(Batch batch, Item it, long deadline) {
        try {
            String taskId = it.taskId;
            // 几十公里的路线本来就要跑一个多小时：按剩余时长放宽，别把正常在跑的单判超时
            long began = System.currentTimeMillis();
            TaskService.TaskStatus now = taskService.getStatus(taskId);
            long remainingMs = now == null ? 0 : now.getRemainingTime() * 1000L;
            long until = remainingMs == 0 ? deadline : Math.max(deadline, began + remainingMs * 3 / 2 + 15 * 60_000L);
            // 停止批量不打断已启动的任务：这里不看 stopRequested，等它自己跑完
            boolean ended = waitUntil(() -> finished(taskId), null, until);
            if (!ended) {
                set(batch, it, ItemState.FAILED, "等了 " + (System.currentTimeMillis() - began) / 60_000 + " 分钟还没结束，不再等它，接着排下一单");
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
            String msg = ok ? (st.getStopAfter() == null ? "已跑完" : "已停在「" + goal + "」")
                    : ("stopped".equals(String.valueOf(st.getState())) ? "任务被停止" : "路线跑完但技师流程没走到「" + goal + "」，看任务日志");
            if (ok && st.getStopAfter() == null && batch.params.settleStopAt() != null && settlement != null) {
                try {
                    msg += "，" + settlement.enqueueAfterSimulation(it.caseId, batch.params.settleStopAt(), batch.owner, "批量 " + batch.id);
                } catch (RuntimeException e) {
                    msg += "，排后台结算失败：" + e.getMessage();
                    log.warn("[agent] 批量 {} 订单 {} 排后台结算失败: {}", batch.id, it.caseId, e.getMessage());
                }
            }
            set(batch, it, ok ? ItemState.DONE : ItemState.FAILED, msg);
        } catch (RuntimeException e) {
            set(batch, it, ItemState.FAILED, e.getMessage());
            log.warn("[agent] 批量 {} 订单 {} 失败: {}", batch.id, it.caseId, e.getMessage());
        }
    }

    private void set(Batch batch, Item it, ItemState state, String message) {
        it.state = state;
        it.message = it.swapNote + (batch.source == null ? message : withoutToolNames(message));
        persist(batch);
    }

    /** 预检的提示里带着给大模型看的工具名（「续跑（resume_order）」）；页面上直接给人看，去掉 */
    static String withoutToolNames(String message) {
        return message == null ? "" : message.replaceAll("（[a-z]+(_[a-z]+)+）", "");
    }

    private void finishWaiting(Batch batch, Item it, String timeoutMsg) {
        if (batch.stopRequested) {
            set(batch, it, ItemState.SKIPPED, "批量已停止，没有启动");
        } else {
            set(batch, it, ItemState.FAILED, timeoutMsg);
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
        if (b == null) throw new IllegalStateException(batchId == null || batchId.isBlank() ? "还没有批量模拟" : "没有批次 " + batchId + "（只保留最近 " + KEEP_BATCHES + " 批）");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchId", b.id);
        out.put("state", b.finished() ? (b.stopRequested ? "stopped" : "finished") : (b.stopRequested ? "stopping" : "running"));
        out.put("createdAt", b.createdAt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        if (b.finishedAt != null) out.put("finishedAt", b.finishedAt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        if (b.preparing) out.put("preparing", true);
        if (!b.notes.isEmpty()) out.put("notes", b.notes);
        out.put("counts", counts(b));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Item it : b.items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseId", it.caseId);
            row.put("tech", it.techName);
            row.put("bound", it.bound);
            row.put("state", it.state.name().toLowerCase());
            row.put("message", it.message);
            if (b.params.settleStopAt() != null && settlement != null) {
                String settle = settlement.settleStatus(it.caseId);
                if (settle != null) row.put("settle", settle);
            }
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
                    if (st.getFlowError() != null) row.put("flowError", st.getFlowError());
                    if (st.isReportEnabled() || st.getReportMessage() != null) {
                        row.put("reportEnabled", st.isReportEnabled());
                        row.put("reportMessage", st.getReportMessage());
                        row.put("reportDone", st.isReportDone());
                        row.put("reportReply", st.getReportReply());
                        row.put("reportPlatformResult", st.getReportPlatformResult());
                        row.put("reportCustomerNotified", st.isReportCustomerNotified());
                        row.put("reportCsIntervene", st.isReportCsIntervene());
                    }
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
        persist(b);
        log.info("[agent] 批量模拟 {} 请求停止", b.id);
        return status(b.id);
    }

    /** 同一时间只跑一批；有批次在跑就抛 */
    void requireIdle() {
        Batch active = activeBatch();
        if (active != null) {
            throw new IllegalStateException("已有批量模拟 " + active.id + " 在跑（同一时间只跑一批，技师会冲突），等它跑完或先停止");
        }
    }

    Batch activeBatch() {
        return batches.values().stream().filter(b -> !b.finished()).findFirst().orElse(null);
    }

    private Batch latest() {
        return batches.values().stream().max((a, b) -> a.createdAt.compareTo(b.createdAt)).orElse(null);
    }

    /** 每单一行 + 最后一行总结；全部失败记 failed，其余记 done */
    private void recordFinish(Batch b) {
        try {
            List<String> lines = new ArrayList<>();
            int ok = 0, failed = 0, skipped = 0;
            for (Item it : b.items) {
                switch (it.state) {
                    case DONE -> ok++;
                    case FAILED -> failed++;
                    case SKIPPED -> skipped++;
                    default -> { }
                }
                lines.add((it.state == ItemState.DONE ? "✓ " : "· ") + it.caseId + (it.techName.isEmpty() ? "" : "（" + it.techName + "）")
                        + (it.message == null || it.message.isBlank() ? "" : "：" + it.message));
            }
            String last = (b.stopRequested ? "已停止" : "跑完") + "：成功 " + ok + " 单，失败 " + failed + " 单"
                    + (skipped > 0 ? "，跳过 " + skipped + " 单" : "")
                    + (b.params.settleStopAt() != null ? "；跑完的单已排上后台结算" : "");
            lines.add(last);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("done", lines);
            String status = ok == 0 && failed > 0 ? "failed" : "done";
            PendingActions.Pending p = new PendingActions.Pending(java.util.UUID.randomUUID().toString(), b.owner, "simulate_orders",
                    new PendingActions.Proposal((b.source == null ? "批量模拟 " + b.id : b.source + " 批量模拟") + " " + b.items.size() + " 单" + ActionLog.BACKGROUND_MARK + "跑完）",
                            String.join("、", b.items.stream().map(it -> it.caseId).toList()), () -> null),
                    b.createdAt.atZone(com.rescue.util.PlatformTime.ZONE).toInstant(), "{\"batchId\":\"" + b.id + "\"}");
            actionLog.proposed(p);
            actionLog.finished(p.id(), status, result, "failed".equals(status) ? last : null,
                    java.time.Duration.between(p.createdAt(), java.time.Instant.now()).toMillis());
        } catch (RuntimeException e) {
            log.warn("[agent] 批量模拟 {} 记操作记录失败: {}", b.id, e.getMessage());
        }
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

    // ── 落库 / 重启恢复 ─────────────────────────────────────────

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private void persist(Batch b) {
        if (store == null) return;
        // 几条队列同时写：快照和写库放在一把锁里，免得旧快照盖掉新的
        synchronized (b) {
            store.save(b.id, b.owner, b.finished(), snapshot(b));
        }
    }

    static Map<String, Object> snapshot(Batch b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.id);
        m.put("owner", b.owner);
        m.put("createdAt", b.createdAt.format(TS));
        m.put("finishedAt", b.finishedAt == null ? null : b.finishedAt.format(TS));
        m.put("stopRequested", b.stopRequested);
        Params p = b.params;
        Map<String, Object> pm = new LinkedHashMap<>();
        pm.put("caseIds", p.caseIds());
        pm.put("techs", p.techs());
        pm.put("rescueOrgId", p.rescueOrgId());
        pm.put("speedKmh", p.speedKmh());
        pm.put("intervalSeconds", p.intervalSeconds());
        pm.put("randomDestKm", p.randomDestKm());
        pm.put("autoTechnicianFlow", p.autoTechnicianFlow());
        pm.put("uploadPhotos", p.uploadPhotos());
        pm.put("stopAfter", p.stopAfter());
        pm.put("settleStopAt", p.settleStopAt());
        pm.put("maxRouteKm", p.maxRouteKm());
        if (p.options() != null) pm.put("options", p.options().toMap());
        m.put("params", pm);
        if (b.source != null) m.put("source", b.source);
        if (b.preparing) m.put("preparing", true);
        if (!b.notes.isEmpty()) m.put("notes", b.notes);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Item it : b.items) {
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("caseId", it.caseId);
            im.put("techKey", it.techKey);
            im.put("techName", it.techName);
            im.put("bound", it.bound);
            im.put("state", it.state.name());
            im.put("taskId", it.taskId);
            im.put("message", it.message);
            items.add(im);
        }
        m.put("items", items);
        return m;
    }

    @SuppressWarnings("unchecked")
    static Batch fromSnapshot(Map<String, Object> m) {
        Map<String, Object> pm = (Map<String, Object>) m.get("params");
        Params p = new Params((List<String>) pm.get("caseIds"), (List<String>) pm.get("techs"),
                pm.get("rescueOrgId") == null ? null : ((Number) pm.get("rescueOrgId")).intValue(),
                ((Number) pm.get("speedKmh")).doubleValue(), ((Number) pm.get("intervalSeconds")).intValue(),
                ((Number) pm.get("randomDestKm")).doubleValue(), Boolean.TRUE.equals(pm.get("autoTechnicianFlow")),
                Boolean.TRUE.equals(pm.get("uploadPhotos")), (String) pm.get("stopAfter"), (String) pm.get("settleStopAt"),
                pm.get("maxRouteKm") == null ? 0 : ((Number) pm.get("maxRouteKm")).doubleValue(),
                SimOptions.of((Map<String, Object>) pm.get("options")));
        List<Item> items = new ArrayList<>();
        for (Map<String, Object> im : (List<Map<String, Object>>) m.get("items")) {
            Item it = new Item((String) im.get("caseId"), (String) im.get("techKey"), (String) im.get("techName"),
                    Boolean.TRUE.equals(im.get("bound")));
            it.state = ItemState.valueOf((String) im.get("state"));
            it.taskId = (String) im.get("taskId");
            it.message = im.get("message") == null ? "" : (String) im.get("message");
            items.add(it);
        }
        Batch b = new Batch((String) m.get("id"), (String) m.get("owner"), p, items, 0,
                LocalDateTime.parse((String) m.get("createdAt"), TS));
        b.stopRequested = Boolean.TRUE.equals(m.get("stopRequested"));
        b.source = (String) m.get("source");
        b.preparing = Boolean.TRUE.equals(m.get("preparing"));
        if (m.get("notes") instanceof List<?> l) b.notes = (List<String>) l;
        if (m.get("finishedAt") != null) b.finishedAt = LocalDateTime.parse((String) m.get("finishedAt"), TS);
        return b;
    }

    /** 后端起来后（任务已由 TaskService 恢复）：读回最近的批次，没跑完的接着排 */
    @EventListener(ApplicationReadyEvent.class)
    public void resumeSaved() {
        if (store == null) return;
        for (Map<String, Object> m : store.recent(KEEP_BATCHES)) {
            Batch b;
            try {
                b = fromSnapshot(m);
            } catch (RuntimeException e) {
                log.warn("[agent] 批次记录读不出来，跳过: {}", e.getMessage());
                continue;
            }
            batches.put(b.id, b);
            if (b.finishedAt == null) resume(b);
        }
    }

    void resume(Batch b) {
        if (b.preparing) {
            // 还没开始派单：只读的检查重做一遍就行
            b.workersLeft.set(1);
            pool.submit(() -> prepare(b));
            log.info("[agent] 批量模拟 {} 重启后重新检查订单", b.id);
            return;
        }
        for (Item it : b.items) {
            if (it.state == ItemState.STARTING) {
                // 重启那一刻正在派单 / 调度 / 启动：找得到它的模拟任务就接着等，找不到不重做（免得重复派单）
                List<String> tasks = taskService.activeTaskIds(it.caseId, null);
                if (!tasks.isEmpty()) {
                    it.taskId = tasks.get(0);
                    it.state = ItemState.RUNNING;
                    it.message = "后端重启前已启动，接着等它跑完";
                } else {
                    it.state = ItemState.FAILED;
                    it.message = b.source != null ? "后端重启时这单正在派单，不确定派没派成，没有自动重做；再点一次「模拟」就会接着跑"
                            : "后端重启时这单正在派单 / 调度 / 启动，结果不确定，没有重做；先查一下订单，再单独 simulate_order 或 resume_order";
                }
            }
        }
        Map<String, List<Item>> queues = launch(b);
        if (!queues.isEmpty()) log.info("[agent] 批量模拟 {} 重启后接着跑：{} 条技师队列，{}", b.id, queues.size(), counts(b));
    }

    /** 正在跑的那一批的概况；没有回 null */
    public Map<String, Object> activeSummary() {
        Batch b = activeBatch();
        if (b == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchId", b.id);
        out.put("owner", b.owner);
        out.put("source", b.source);
        out.put("state", b.stopRequested ? "stopping" : "running");
        out.put("preparing", b.preparing);
        out.put("total", b.items.size());
        out.put("counts", counts(b));
        return out;
    }

    /** 能选来跑模拟的技师：{@code app} = 有 App 账号（平台上看得到轨迹），否则由客服代点；{@code own} = 默认救援公司的人 */
    public List<Map<String, Object>> techOptions() {
        List<Map<String, Object>> out = new ArrayList<>();
        Integer own = null;
        for (OrderSimulation.Tech t : sim.allTechs()) {
            if (own == null) own = sim.companyOf(t); // 默认公司的 App 技师排在最前
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", t.key());
            m.put("jisId", t.jisId());
            m.put("name", t.name());
            m.put("app", t.app());
            m.put("orgId", sim.companyOf(t));
            m.put("own", own == sim.companyOf(t));
            m.put("busyWith", taskService.activeCaseIds(t.jisId()));
            m.put("banned", sim.isBanned(t.jisId()));
            out.add(m);
        }
        return out;
    }

    Set<String> batchIds() {
        return batches.keySet();
    }
}
