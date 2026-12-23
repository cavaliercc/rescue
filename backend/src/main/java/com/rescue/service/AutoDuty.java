package com.rescue.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.rescue.entity.RescueTask;
import com.rescue.mapper.RescueTaskMapper;
import com.rescue.util.CoordUtil;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import static com.rescue.service.TaskContext.isH5;
import static com.rescue.service.TaskContext.isKefu;

/**
 * App 通道的车辆位置上报，和跟它连在一起的自动上班 / 下班（报位置的接口会连带改技师上班状态）。
 * 由 {@link TaskService} 建，每个 TaskService 一个。
 */
@Slf4j
class AutoDuty {

    private final ExternalRescueApiService externalApi;
    private final RescueTaskMapper taskMapper;
    /** TaskService 的任务表：下班前要看同一位技师还有没有别的单在跑 */
    private final Map<String, TaskContext> activeTasks;

    AutoDuty(ExternalRescueApiService externalApi, RescueTaskMapper taskMapper, Map<String, TaskContext> activeTasks) {
        this.externalApi = externalApi;
        this.taskMapper = taskMapper;
        this.activeTasks = activeTasks;
    }

    /** 查技师上没上班；没有它就只更新订单实时位置 */
    private VehicleDuty vehicleDuty;

    void setVehicleDuty(VehicleDuty vehicleDuty) {
        this.vehicleDuty = vehicleDuty;
    }

    /** 自动技师流程的单，技师没上班时自动上班、结束时恢复；关掉就只更新订单实时位置 */
    private boolean autoOnDuty = true;

    void setAutoOnDuty(boolean on) {
        this.autoOnDuty = on;
    }

    boolean isAutoOnDuty() {
        return autoOnDuty;
    }

    /** 同一位技师的上班 / 下班 / 报位置一次只做一件，免得下班之后又被一条晚到的位置改回「接单中」 */
    private final Map<String, Object> dutyLocks = new ConcurrentHashMap<>();
    /** 刚替谁下过班：平台和缓存要几秒才反映出来，这段时间查到的「接单中」不算数 */
    private final Map<String, Long> clockedOffAt = new ConcurrentHashMap<>();
    private static final long CLOCK_OFF_SETTLE_MS = 30_000;
    private long[] clockOffRetryMs = {2_000, 10_000, 30_000};

    void setClockOffRetryMs(long... ms) {
        this.clockOffRetryMs = ms;
    }

    /** 报车辆位置前要先查上班状态（约 1.5 秒），放后台跑，不拖慢逐点上报；单测里换成当场执行 */
    private Executor vehPositionPool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "veh-position");
        t.setDaemon(true);
        return t;
    });

    void setVehPositionPool(Executor pool) {
        this.vehPositionPool = pool;
    }

    /**
     * App 通道报车辆当前位置，没 vehId（或不是数字）跳过。技师上班时走 App 接口，坐席监控地图和订单实时位置都更新；
     * 其它情况（没上班、车没绑这位技师、查不到状态）走按车上报，只更新订单实时位置。
     * 每次都先查技师上没上班：App 接口的报文带着上班状态，中途下班了还接着报很可能把人改回「接单中」。
     */
    void reportVehPosition(TaskContext ctx, double wgsLon, double wgsLat) {
        RescueTask e = ctx.getEntity();
        String vehId = e.getVehId() == null ? "" : e.getVehId().trim();
        if (!vehId.matches("\\d+")) return;
        if (!ctx.getVehPositionBusy().compareAndSet(false, true)) return;
        try {
            vehPositionPool.execute(() -> {
                String note;
                try {
                    synchronized (dutyLock(e)) {
                        note = sendVehPosition(ctx, vehId, wgsLon, wgsLat);
                    }
                } catch (RuntimeException ex) {
                    note = "车辆位置没报上：" + ex.getMessage();
                } finally {
                    ctx.getVehPositionBusy().set(false);
                }
                // 只在变化时记一条，不然每个点刷一行
                if (!note.equals(ctx.getVehPositionNote())) log.info("任务 [{}] {}", e.getTaskId(), note);
                ctx.setVehPositionNote(note);
            });
        } catch (RejectedExecutionException ex) {
            ctx.getVehPositionBusy().set(false);
        }
    }

    private Object dutyLock(RescueTask e) {
        return dutyLocks.computeIfAbsent(String.valueOf(e.getJisId()), k -> new Object());
    }

    private String sendVehPosition(TaskContext ctx, String vehId, double wgsLon, double wgsLat) {
        RescueTask e = ctx.getEntity();
        VehicleDuty.Vehicle veh = null;
        String why;
        try {
            veh = vehicleDuty == null || e.getJisId() == null ? null : vehicleDuty.find(vehId, e.getJisId().trim());
            why = veh == null ? "平台上车辆 " + vehId + " 没绑这位技师" : veh.jisName() + " 未上班，上班后地图自动更新";
        } catch (RuntimeException ex) {
            why = ex.getMessage();
        }
        boolean running = ctx.getState() == TaskService.TaskState.running;
        boolean onDuty = veh != null && veh.onDuty()
                && System.currentTimeMillis() - clockedOffAt.getOrDefault(veh.jisId(), 0L) > CLOCK_OFF_SETTLE_MS;
        if (veh != null && !onDuty && running && autoOnDuty && !ctx.isAutoClockedIn()
                && Boolean.TRUE.equals(e.getAutoTechnicianFlow())) {
            // 先记下「结束时要下班」再上班：中间断了宁可多下一次班，也不能把人留在「接单中」
            saveDutyRestore(e, true);
            ctx.setAutoClockedIn(true);
            clockedOffAt.remove(veh.jisId());
            log.info("任务 [{}] {} 未上班，自动上班", e.getTaskId(), veh.jisName());
            veh = veh.clockedIn();
            onDuty = true;
        }
        // 自动上班的单结束后，晚到的位置不能再走 App 接口，会把人重新改成「接单中」
        if (onDuty && (running || !ctx.isAutoClockedIn())) {
            externalApi.reportVehPosition(veh, wgsLon, wgsLat, e.getAppVersion(), e.getEsbToken());
            return "车辆位置已上报（" + veh.vehNo() + "）" + (ctx.isAutoClockedIn() ? "，已自动上班，结束后恢复成未上班" : "");
        }
        externalApi.reportVehPoint(vehId, wgsLon, wgsLat, e.getEsbToken());
        return "只更新订单实时位置，坐席地图不动：" + why;
    }

    private void saveDutyRestore(RescueTask e, boolean restore) {
        taskMapper.update(null, new UpdateWrapper<RescueTask>()
                .eq("task_id", e.getTaskId()).set("duty_restore", restore));
        e.setDutyRestore(restore);
    }

    /** 任务结束 / 停止 / 暂停：自动上过班的恢复成未上班。没自动上班的什么都不做 */
    void restoreDuty(TaskContext ctx) {
        if (!autoOnDuty && !Boolean.TRUE.equals(ctx.getEntity().getDutyRestore())) return;
        // 有没有自动上过班要拿到锁再看：最后一次上报可能正在替他上班，这会儿还没记下来
        if (isH5(ctx.getEntity()) || isKefu(ctx.getEntity()) || !Boolean.TRUE.equals(ctx.getEntity().getAutoTechnicianFlow())) return;
        try {
            vehPositionPool.execute(() -> {
                for (int i = 0; ; i++) {
                    try {
                        synchronized (dutyLock(ctx.getEntity())) {
                            clockOff(ctx);
                        }
                        return;
                    } catch (RuntimeException ex) {
                        String who = ctx.getEntity().getJisName();
                        ctx.setVehPositionNote("自动下班失败，" + who + " 可能还是「接单中」，请手动下班：" + ex.getMessage());
                        if (i >= clockOffRetryMs.length) {
                            log.error("任务 [{}] 自动下班失败，{} 可能还是「接单中」（下次启动服务再试）: {}",
                                    ctx.getEntity().getTaskId(), who, ex.getMessage());
                            return;
                        }
                        log.warn("任务 [{}] 让 {} 下班失败，稍后重试: {}", ctx.getEntity().getTaskId(), who, ex.getMessage());
                        try {
                            Thread.sleep(clockOffRetryMs[i]);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
            });
        } catch (RejectedExecutionException ex) {
            log.error("任务 [{}] 自动下班没排上: {}", ctx.getEntity().getTaskId(), ex.getMessage());
        }
    }

    private void clockOff(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        if (!Boolean.TRUE.equals(e.getDutyRestore())) return;
        TaskContext now = activeTasks.get(e.getTaskId());
        if (now != null && now.getState() == TaskService.TaskState.running) return; // 又接着跑了，等它结束
        for (TaskContext o : activeTasks.values()) {
            RescueTask oe = o.getEntity();
            if (o.getState() != TaskService.TaskState.running || isH5(oe) || isKefu(oe) || !Objects.equals(oe.getJisId(), e.getJisId())) continue;
            // 同一位技师还有单在跑：下班交给那一单
            saveDutyRestore(oe, true);
            o.setAutoClockedIn(true);
            saveDutyRestore(e, false);
            log.info("任务 [{}] {} 还有 {} 在跑，等那单结束再下班", e.getTaskId(), e.getJisName(), oe.getCaseId());
            return;
        }
        VehicleDuty.Vehicle veh = vehicleDuty == null ? null : vehicleDuty.find(e.getVehId().trim(), e.getJisId().trim());
        if (veh == null) throw new IllegalStateException("平台上车辆 " + e.getVehId() + " 没绑这位技师");
        int idx = Math.max(0, Math.min(ctx.getPoints().size(), e.getCurrentPointIndex() == null ? 0 : e.getCurrentPointIndex()) - 1);
        TaskService.RoutePoint p = ctx.getPoints().get(idx);
        double[] wgs = CoordUtil.gcj02ToWgs84(Double.parseDouble(p.getLon()), Double.parseDouble(p.getLat()));
        externalApi.clockOff(veh, wgs[0], wgs[1], e.getAppVersion(), e.getEsbToken());
        clockedOffAt.put(veh.jisId(), System.currentTimeMillis());
        saveDutyRestore(e, false);
        ctx.setVehPositionNote(veh.jisName() + " 已恢复成未上班");
        log.info("任务 [{}] 已让 {} 恢复成未上班", e.getTaskId(), veh.jisName());
    }
}
