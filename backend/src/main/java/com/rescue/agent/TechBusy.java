package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.TaskService;
import com.rescue.util.PlatformTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 技师在平台上被哪几单占着。平台规定一位技师同时只能有一个执行中任务，签收新单会回「技师已经有执行中的任务」，
 * 而占着他的单可能根本不是本系统跑的（2026-11-30：陈被页面外操作的 2611302700009 占着，本系统查不到）。
 * <p>
 * 平台没有「按技师查任务」的接口，只能按报案日期扫订单：在途的单（caseStatus 20/22/25/30）逐个查救援任务，
 * 看 {@code dispatchJisId}。救援任务状态（实测）：22 已调度 / 30 已签收 / 32 已到达 / 38 空驶 / 40 已取消 / 44 已结束；
 * <b>≥30 且不是 38/40/44 的算「执行中」</b>（会挡签收），22 只算「已派未签收」（不挡，但这单也是他的）。
 * 在途单的任务查询 6 路并发（冷扫描仍要 10 秒上下，慢在订单列表分页）。直接问（{@link #check}）用 1 分钟内的结果；
 * 模拟预检（{@link #blockingFor}）用 10 分钟内的缓存，但缓存说「被占」时会现查那一单确认还占着再拒（防止拿过期缓存误拒）；
 * 缓存说「空」而实际被占的情况，由模拟启动时「签收失败立刻停」兜底。单单预览时扫描和路线规划同时跑（{@link #prefetch}）。
 * <p>
 * <b>优先走快路</b>（{@link VehicleTasks}，2026-11-30 起）：技师绑定的车 → 车上当前任务，不到 1 秒；技师没绑车 / 接口失败才退回上面的扫描。
 * 快路查不到「调度时没带车」的单；要全面排查就让 {@link #check} 带 deep（扫描最近 N 天）。
 */
@Slf4j
@Component
public class TechBusy {

    static final Set<String> IN_FLIGHT = Set.of("20", "22", "25", "30");
    /** 直接问「技师空吗」用多新的结果 */
    private static final long FRESH_MS = 60_000;
    /** 模拟预检用多旧的缓存（被占的结论会现查确认） */
    private static final long PRECHECK_MS = 10 * 60_000;
    private static final int PAGE = 50;
    private static final int MAX_ORDERS = 2000;

    private final ExternalOrderController orders;
    private final OrderSimulation sim;
    private final TaskService taskService;
    /** 按车查任务的快路；单测里可以是 null（只走扫描） */
    private final VehicleTasks fast;
    private volatile Scan cache;
    private final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "tech-busy-scan");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public TechBusy(ExternalOrderController orders, OrderSimulation sim, TaskService taskService, VehicleTasks fast) {
        this.orders = orders;
        this.sim = sim;
        this.taskService = taskService;
        this.fast = fast;
    }

    TechBusy(ExternalOrderController orders, OrderSimulation sim, TaskService taskService) {
        this(orders, sim, taskService, null);
    }

    /** 快路：技师名下（车上挂着的）未结束的单；null = 快路查不了，该退回扫描 */
    List<Holding> fastHoldings(String jisId) {
        if (fast == null) return null;
        try {
            List<VehicleTasks.VehTask> tasks = fast.tasksOf(jisId);
            if (tasks == null) return null;
            List<Holding> out = new ArrayList<>();
            for (VehicleTasks.VehTask t : tasks) {
                int s = t.taskStatus();
                if (s == 38 || s == 40 || s == 44) continue;
                out.add(new Holding(t.caseId(), t.statusDesc(), t.category(), "", s, taskStatusName(s), blocking(s), "",
                        taskService.activeTaskIds(t.caseId(), null)));
            }
            return out;
        } catch (RuntimeException e) {
            log.warn("[agent] 按车查任务失败，退回扫描: {}", e.getMessage());
            return null;
        }
    }

    /** 技师名下的一单：blocking = 执行中（会挡他签收别的单） */
    public record Holding(String caseId, String caseStatusName, String category, String workId, int taskStatus,
                          String taskStatusName, boolean blocking, String signTime, List<String> localTasks) {
    }

    record Scan(int days, long at, int scanned, Map<String, List<Holding>> byJisId) {
    }

    static String taskStatusName(int st) {
        return switch (st) {
            case 22 -> "已调度未签收";
            case 30 -> "已签收（出车）";
            case 32 -> "已到达";
            case 34 -> "救援中";
            case 38 -> "空驶";
            case 40 -> "已取消";
            case 44 -> "已结束";
            default -> "任务状态 " + st;
        };
    }

    static boolean blocking(int st) {
        return st >= 30 && st != 38 && st != 40 && st != 44;
    }

    public Map<String, Object> check(String tech, int days) {
        return check(tech, days, false);
    }

    /** tech 为空 = 本系统全部技师；deep = 不走快路，按报案日期扫最近 days 天（慢，但能查到调度时没带车的单） */
    public Map<String, Object> check(String tech, int days, boolean deep) {
        int d = Math.max(1, Math.min(60, days));
        List<String> keys = tech == null || tech.isBlank() ? OrderSimulation.TECHS : List.of(tech.trim());
        for (String k : keys) {
            if (!OrderSimulation.TECHS.contains(k)) throw new IllegalArgumentException("没有这个技师：" + k + "，可选 " + OrderSimulation.TECHS);
        }
        if (!deep) {
            Map<String, List<Holding>> quick = new LinkedHashMap<>();
            for (String k : keys) {
                List<Holding> h = fastHoldings(sim.techOf(k).jisId());
                if (h == null) {
                    quick = null;
                    break;
                }
                quick.put(sim.techOf(k).jisId(), h);
            }
            if (quick != null) {
                return render(keys, quick, Map.of("source", "按技师绑定的车实时查（不到 1 秒）",
                        "note", "调度时没带车的单这样查不到；怀疑有漏的，说「全面扫描」（扫最近 " + d + " 天报案的单，要十来秒）"));
            }
        }
        Scan scan = scan(d, FRESH_MS);
        return render(keys, scan.byJisId(), Map.of("source", "扫描最近 " + scan.days() + " 天报案的 " + scan.scanned() + " 单",
                "note", "只扫了最近 " + scan.days() + " 天报案的单；更早的单占着技师时把 days 调大"));
    }

    private Map<String, Object> render(List<String> keys, Map<String, List<Holding>> byJisId, Map<String, Object> meta) {
        List<Map<String, Object>> techs = new ArrayList<>();
        for (String k : keys) {
            OrderSimulation.Tech t = sim.techOf(k);
            List<Holding> held = byJisId.getOrDefault(t.jisId(), List.of());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tech", k);
            row.put("name", t.name());
            boolean busy = held.stream().anyMatch(Holding::blocking);
            row.put("free", !busy);
            row.put("summary", busy
                    ? t.name() + " 在平台上被 " + String.join("、", held.stream().filter(Holding::blocking).map(Holding::caseId).toList())
                    + " 占着，签收不了新单；没到达的可以撤回任务（cancel_task），已到达的可以收回订单（retract_order，订单回到未派单）、空驶（empty_run）或接着跑完"
                    : t.name() + " 在平台上没有执行中的单" + (held.isEmpty() ? "" : "（另有 " + held.size() + " 单已派未签收）"));
            row.put("orders", held);
            row.put("localActiveTasks", taskService.activeTaskIds(null, t.jisId()));
            techs.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>(meta);
        out.put("techs", techs);
        return out;
    }

    /** 提前在后台开始扫描（预览时和路线规划并行），之后的 {@link #blockingFor} 直接用缓存 */
    public java.util.concurrent.CompletableFuture<Void> prefetch(int days) {
        return java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                // 有快路就只预热车 ↔ 技师绑定，扫描留给快路查不了的时候
                if (fast != null && fast.bindings() != null) return;
                scan(days, PRECHECK_MS);
            } catch (RuntimeException e) {
                log.warn("[agent] 预扫描技师占用失败: {}", e.getMessage());
            }
        });
    }

    /** 某位技师是否被平台上的单占着（给模拟预检用）；查询失败返回空，不挡流程 */
    public List<Holding> blockingFor(String jisId, int days) {
        List<Holding> quick = fastHoldings(jisId);
        if (quick != null) return quick.stream().filter(Holding::blocking).toList(); // 实时数据，不用再确认
        try {
            List<Holding> cached = scan(days, PRECHECK_MS).byJisId().getOrDefault(jisId, List.of()).stream()
                    .filter(Holding::blocking).toList();
            // 缓存可能是几分钟前的：那单也许已经跑完 / 空驶 / 撤回了，现查确认还占着才算
            return cached.stream().filter(h -> stillBlocking(h.caseId(), jisId)).toList();
        } catch (RuntimeException e) {
            log.warn("[agent] 查技师占用失败（不影响预检）: {}", e.getMessage());
            return List.of();
        }
    }

    private boolean stillBlocking(String caseId, String jisId) {
        try {
            for (Object t : RescueAgentTools.rowsOf(orders.queryRescueTaskListByCaseId(caseId).getData())) {
                if (t instanceof Map<?, ?> m && jisId.equals(String.valueOf(m.get("dispatchJisId")))) {
                    Integer st = OrderSimulation.intOrNull(m.get("taskStatus"));
                    if (st != null && blocking(st)) return true;
                }
            }
            return false;
        } catch (RuntimeException e) {
            return true; // 查不了就按缓存的结论
        }
    }

    private synchronized Scan scan(int days, long maxAgeMs) {
        Scan c = cache;
        if (c != null && c.days() >= days && System.currentTimeMillis() - c.at() < maxAgeMs) return c;
        LocalDate today = PlatformTime.now().toLocalDate();
        int scanned = 0;
        Map<String, List<Holding>> byJis = new java.util.concurrent.ConcurrentHashMap<>();
        List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
        for (int start = 0; start < MAX_ORDERS; start += PAGE) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("beginDate", today.minusDays(days - 1L).toString());
            body.put("endDate", today.toString());
            body.put("startRow", start);
            body.put("maxSize", PAGE);
            ApiResponse<Object> resp = orders.queryOrderManage(body);
            if (resp.getCode() != 200) throw new IllegalStateException("查订单列表失败：" + resp.getMsg());
            List<Object> rows = RescueAgentTools.rowsOf(resp.getData());
            scanned += rows.size();
            for (Object r : rows) {
                if (!(r instanceof Map<?, ?> o) || !IN_FLIGHT.contains(String.valueOf(o.get("caseStatus")))) continue;
                String caseId = String.valueOf(o.get("caseId"));
                jobs.add(pool.submit(() -> {
                    for (Object t : RescueAgentTools.rowsOf(orders.queryRescueTaskListByCaseId(caseId).getData())) {
                        if (!(t instanceof Map<?, ?> m) || m.get("dispatchJisId") == null) continue;
                        Integer st = OrderSimulation.intOrNull(m.get("taskStatus"));
                        int s = st == null ? 0 : st;
                        if (s == 38 || s == 40 || s == 44) continue;
                        byJis.computeIfAbsent(String.valueOf(m.get("dispatchJisId")),
                                k -> java.util.Collections.synchronizedList(new ArrayList<>())).add(new Holding(
                                caseId, OrderSimulation.str(o.get("caseStatusName")), OrderSimulation.str(o.get("rescueCategoryName")),
                                OrderSimulation.str(m.get("taskId")), s, taskStatusName(s), blocking(s),
                                OrderSimulation.str(m.get("jisSignTime")), taskService.activeTaskIds(caseId, null)));
                    }
                }));
            }
            if (rows.size() < PAGE) break;
        }
        for (java.util.concurrent.Future<?> j : jobs) {
            try {
                j.get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("查救援任务失败：" + e.getMessage(), e);
            }
        }
        Scan fresh = new Scan(days, System.currentTimeMillis(), scanned, byJis);
        cache = fresh;
        log.info("[agent] 扫描技师占用：近 {} 天 {} 单，占用 {}", days, scanned, byJis.keySet());
        return fresh;
    }
}
