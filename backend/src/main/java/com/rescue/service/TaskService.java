package com.rescue.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.dto.rescue.TechnicianActionRequest;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.entity.ReportScene;
import com.rescue.entity.RescueTask;
import com.rescue.mapper.RescueTaskMapper;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class TaskService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public enum TaskState { idle, running, paused, stopped, completed }

    @Data
    public static class RoutePoint {
        private final String lon;
        private final String lat;
    }

    @Data
    public static class TaskStatus {
        private String taskId;
        private String caseId;
        private TaskState state;
        private int reportedCount;
        private int totalPoints;
        private int progress;
        private int remainingTime;
        private RoutePoint currentPosition;
        private String lastReportTime;
        private boolean lastReportSuccess;
        private String lastReportMsg;
        private String channel;
        private boolean autoTechnicianFlow;
        private boolean signed;
        private boolean arrived;
        private boolean started;
        private boolean completed;
        /** 模拟报备：是否挂了场景、场景/未命中说明、是否已提交、系统回复、是否报备客户、客服是否介入 */
        private boolean reportEnabled;
        private String reportMessage;
        private boolean reportDone;
        private String reportReply;
        private boolean reportCustomerNotified;
        private boolean reportCsIntervene;
        private Long reportRecordId;
        /** 同步到平台的结果（「已提交…」/「失败…」），没开同步就是空 */
        private String reportPlatformResult;
        /** 救援过程中按步骤传照片：是否开启 + 当前进度说明（只在内存里，重启后为空） */
        private boolean uploadPhotos;
        private String photoMessage;
        /** 车辆位置有没有报到坐席监控地图、没报是为什么（只在内存里；H5 / 没有车辆的单为空） */
        private String vehPositionNote;
        /** 自动技师流程的停止点（signed / arrived / started），空 = 走到完成 */
        private String stopAfter;
        /** 最近一次技师步骤失败的原因（平台原话），没有失败为空 */
        private String flowError;
        /** 步骤钩子（如「到达时报备」）的状态 / 结果 */
        private String stageNote;
        /** 小鹏多项目拆单：所属小鹏工单号 + 签收 / 到达 / 开始前的联动探测记录（一步一行），见 XpengLink */
        private String linkGroup;
        private String linkNote;
    }

    @Data
    public static class ReportLog {
        private int seq;
        private String timestamp;
        private String lon;
        private String lat;
        private boolean success;
        private int responseCode;
        private String responseMsg;
    }

    @Data
    public static class StartResult {
        private String taskId;
        private int totalPoints;
        private int estimatedDuration;
        private int routeDistance;
    }

    public static final String CHANNEL_H5 = "H5";
    /** 技师没有 App 账号：签收 / 到达 / 开始 / 完成由客服账号「调度介入」代点（{@link KefuIntervene}）。
     *  客服代点没有技师手机，平台上本来就没有车辆点和轨迹：不报任何位置，只走本地进度 */
    public static final String CHANNEL_KEFU = "KEFU";

    private final ExternalRescueApiService externalApi;
    private final H5RescueApiService h5Api;
    private final CaseFileService caseFileService;
    private final ReportSceneService reportSceneService;
    private final ReportSimulationService reportSimulationService;
    private final RescueTaskMapper taskMapper;
    private final ThreadPoolTaskScheduler taskScheduler;
    private final ObjectMapper objectMapper;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    // 内存中的任务句柄集合
    private final Map<String, TaskContext> activeTasks = new ConcurrentHashMap<>();
    /** jis* 报错时回查平台是否已生效；单测里可以不设 */
    private StepLanded stepLanded;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStepLanded(StepLanded stepLanded) {
        this.stepLanded = stepLanded;
    }

    /** 小鹏同组联动探测；单测里可以不设 */
    private XpengLink xpengLink;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setXpengLink(XpengLink xpengLink) {
        this.xpengLink = xpengLink;
    }

    /** KEFU 通道的技师步骤；单测里可以直接设 */
    private KefuIntervene kefu;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setKefu(KefuIntervene kefu) {
        this.kefu = kefu;
    }

    /** 查技师上没上班；没有它就只更新订单实时位置 */
    private VehicleDuty vehicleDuty;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setVehicleDuty(VehicleDuty vehicleDuty) {
        this.vehicleDuty = vehicleDuty;
    }

    /** 自动技师流程的单，技师没上班时自动上班、结束时恢复；关掉就只更新订单实时位置 */
    @org.springframework.beans.factory.annotation.Value("${task.auto-on-duty:true}")
    private boolean autoOnDuty = true;

    void setAutoOnDuty(boolean on) {
        this.autoOnDuty = on;
    }

    public boolean isAutoOnDuty() {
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
    private java.util.concurrent.Executor vehPositionPool = java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "veh-position");
        t.setDaemon(true);
        return t;
    });

    void setVehPositionPool(java.util.concurrent.Executor pool) {
        this.vehPositionPool = pool;
    }

    @Data
    private static class TaskContext {
        private RescueTask entity;
        private List<RoutePoint> points;
        private List<ReportLog> logs;
        private ScheduledFuture<?> future;
        private TaskState state;
        private ReportLog lastLog;
        /** 最近一次分步传照片的后台任务；没传完之前不触发下一个技师动作 */
        private volatile Future<?> photoJob;
        /** 第 1 步照片（到达前）/ 第 4 步起的照片（完成前）是否已发起上传，避免每一拍重复传 */
        private volatile boolean arrivePhotosQueued;
        private volatile boolean finishPhotosQueued;
        /** 最近一次推进被没传完的照片挡住了：后面还有步骤要点，路线跑完也不能收尾 */
        private volatile boolean heldByPhotos;
        /** 点「到达」成功时已上报的点数：完工整段轨迹按它切成「签收→到达」「到达→完成」两段（只在内存，缺了按 25% 估） */
        private volatile Integer arriveReportedCount;
        private volatile String photoMessage;
        private volatile String vehPositionNote;
        /** 这次运行已经替技师自动上过班：只上一次，之后他又变成未上班就是有人让他下班了，不再改回来 */
        private volatile boolean autoClockedIn;
        /** 上一次车辆位置还没报完就跳过这一拍，避免平台慢的时候越积越多 */
        private final java.util.concurrent.atomic.AtomicBoolean vehPositionBusy = new java.util.concurrent.atomic.AtomicBoolean();
        /** 最近一次技师步骤（jis*）重试后仍失败的原因，成功一步就清空；只在内存 */
        private volatile String flowError;
        /** 步骤钩子（AI助手「到达时报备」这类）的执行结果，只在内存 */
        private volatile String stageNote;
        /** 路线跑完、还在等照片 / 完成时的起始时间 */
        private Long endWaitSince;
        /** H5 签收用的验证码 + sno（只在启动签收那一次用，不入库） */
        private String verifyCode;
        private String sno;
        /** H5 完成时要带的救援项目（逗号串），首次从 getOrderInfo 取回后缓存 */
        private volatile String h5RescueCategory;
    }

    private static boolean isH5(RescueTask entity) {
        return CHANNEL_H5.equalsIgnoreCase(entity.getChannel());
    }

    private static boolean isKefu(RescueTask entity) {
        return CHANNEL_KEFU.equalsIgnoreCase(entity.getChannel());
    }

    /** 路线折线长度（km）；坐标解析不了的点跳过 */
    static double routeKm(List<RoutePoint> pts) {
        if (pts == null) return 0;
        double km = 0;
        double[] prev = null;
        for (RoutePoint p : pts) {
            double[] cur;
            try {
                cur = new double[]{Double.parseDouble(p.getLon()), Double.parseDouble(p.getLat())};
            } catch (RuntimeException ex) {
                continue;
            }
            if (prev != null) {
                double dLat = Math.toRadians(cur[1] - prev[1]);
                double dLon = Math.toRadians(cur[0] - prev[0]);
                double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(prev[1])) * Math.cos(Math.toRadians(cur[1]))
                        * Math.sin(dLon / 2) * Math.sin(dLon / 2);
                km += 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
            }
            prev = cur;
        }
        return km;
    }

    /** 非 H5 的技师动作：KEFU 通道走客服介入，APP 通道用技师自己的 App token */
    private Runnable techStep(TaskContext ctx, String step, Runnable app) {
        RescueTask e = ctx.getEntity();
        if (!isKefu(e)) return app;
        return () -> {
            if (kefu == null) throw new IllegalStateException("客服介入未启用");
            kefu.step(step, e.getCaseId(), e.getWorkId(), routeKm(ctx.getPoints()));
        };
    }

    @PostConstruct
    public void init() {
        // stop_after 是后加的列：MyBatis-Plus 会 SELECT 实体的所有字段，老库缺列连恢复任务都会失败，所以先补上
        try {
            jdbc.execute("ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS stop_after VARCHAR(16)");
            jdbc.execute("ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS link_group VARCHAR(64)");
            jdbc.execute("ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS link_note TEXT");
            jdbc.execute("ALTER TABLE rescue_task ADD COLUMN IF NOT EXISTS duty_restore BOOLEAN");
        } catch (RuntimeException e) {
            log.warn("rescue_task.stop_after 加列失败: {}", e.getMessage());
        }
        log.info("初始化 TaskService，准备从数据库恢复运行中的任务...");
        List<RescueTask> runningTasks = taskMapper.selectList(
            new LambdaQueryWrapper<RescueTask>().eq(RescueTask::getStatus, "running")
        );
        for (RescueTask task : runningTasks) {
            try {
                restoreTask(task);
            } catch (Exception e) {
                log.error("恢复任务失败, taskId: {}", task.getTaskId(), e);
            }
        }
        finishPendingClockOffs();
    }

    /** 上次停服务前自动上了班、还没恢复成未上班的（任务已结束 / 暂停）：接着恢复 */
    void finishPendingClockOffs() {
        try {
            for (RescueTask e : taskMapper.selectList(new LambdaQueryWrapper<RescueTask>()
                    .eq(RescueTask::getDutyRestore, true).ne(RescueTask::getStatus, "running"))) {
                TaskContext ctx = new TaskContext();
                ctx.setEntity(e);
                ctx.setState(TaskState.stopped);
                ctx.setPoints(objectMapper.readValue(e.getRoutePointsJson(), new TypeReference<List<RoutePoint>>() {}));
                log.info("任务 [{}] 上次没来得及让 {} 下班，接着恢复", e.getTaskId(), e.getJisName());
                restoreDuty(ctx);
            }
        } catch (Exception ex) {
            log.error("恢复技师未上班状态失败: {}", ex.getMessage());
        }
    }

    @PreDestroy
    public void destroy() {
        log.info("TaskService 正在关闭，停止所有调度器任务...");
        activeTasks.values().forEach(ctx -> {
            if (ctx.getFuture() != null && !ctx.getFuture().isDone()) {
                ctx.getFuture().cancel(false);
            }
        });
    }

    public synchronized StartResult start(TaskStartRequest req, List<RoutePoint> routePoints) {
        if (req.getCaseId() == null || req.getCaseId().isEmpty()) {
            throw new IllegalArgumentException("Case ID is required");
        }

        // Check if there is an active task for this case
        boolean caseHasActiveTask = activeTasks.values().stream()
                .anyMatch(ctx -> ctx.getEntity().getCaseId().equals(req.getCaseId()) && 
                         (ctx.getState() == TaskState.running || ctx.getState() == TaskState.paused));
        
        if (caseHasActiveTask) {
            throw new IllegalStateException("当前案件已存在运行中的任务，请先停止");
        }

        boolean autoTechnicianFlow = Boolean.TRUE.equals(req.getAutoTechnicianFlow());
        boolean reqH5 = CHANNEL_H5.equalsIgnoreCase(req.getChannel());
        if (autoTechnicianFlow && !reqH5 && (req.getWorkId() == null || req.getWorkId().isEmpty())) {
            throw new IllegalArgumentException("自动执行技师流程需要填写任务号(taskId/workId)");
        }
        if (reqH5) {
            if (req.getH5Id() == null || req.getH5Id().isBlank()) {
                throw new IllegalArgumentException("H5 模拟需要链接 id(h5Id)，请先生成技师 H5 链接");
            }
            if (autoTechnicianFlow && (req.getVerifyCode() == null || req.getVerifyCode().isBlank()
                    || req.getSno() == null || req.getSno().isBlank())) {
                throw new IllegalArgumentException("H5 自动流程需要短信验证码（请先发送验证码并填入）");
            }
        }

        String taskId = "TASK_" + System.currentTimeMillis();
        
        RescueTask entity = new RescueTask();
        entity.setTaskId(taskId);
        entity.setCaseId(req.getCaseId());
        entity.setWorkId(req.getWorkId());
        entity.setStatus("running");
        entity.setCurrentPointIndex(0);
        entity.setIntervalSeconds(req.getInterval());
        entity.setAutoTechnicianFlow(autoTechnicianFlow);
        entity.setUploadPhotos(Boolean.TRUE.equals(req.getUploadPhotos()));
        entity.setStopAfter(autoTechnicianFlow ? normalizeStopAfter(req.getStopAfter()) : null);
        entity.setLinkGroup(req.getLinkGroup() == null || req.getLinkGroup().isBlank() ? null : req.getLinkGroup().trim());
        entity.setSigned(false);
        entity.setArrived(false);
        entity.setStarted(false);
        entity.setCompleted(false);
        entity.setJisId(req.getJisId());
        entity.setJisName(req.getJisName());
        entity.setVehId(req.getVehId());
        entity.setVehNo(req.getVehNo());
        entity.setCompanyName(req.getCompanyName());
        entity.setCompanyId(req.getCompanyId());
        entity.setAppVersion(req.getAppVersion());
        entity.setEsbToken(req.getEsbToken());
        boolean h5 = CHANNEL_H5.equalsIgnoreCase(req.getChannel());
        entity.setChannel(h5 ? CHANNEL_H5 : CHANNEL_KEFU.equalsIgnoreCase(req.getChannel()) ? CHANNEL_KEFU : "APP");
        entity.setH5Id(req.getH5Id());
        entity.setJisPhone(req.getJisPhone());
        // H5 设备号：任务级生成一个并绑定，之后每步都用它
        entity.setDeviceNumber(h5 ? ("h5sim-" + UUID.randomUUID()) : null);
        entity.setRescueType(req.getRescueType());
        entity.setRescueCategoryName(req.getRescueCategoryName());
        entity.setReportDone(false);
        if (Boolean.TRUE.equals(req.getReportEnabled())) {
            resolveReportScene(entity, req, autoTechnicianFlow);
        }
        entity.setCreatedAt(LocalDateTime.now());
        entity.setUpdatedAt(LocalDateTime.now());
        
        try {
            entity.setRoutePointsJson(objectMapper.writeValueAsString(routePoints));
            entity.setLogsJson("[]");
        } catch (JsonProcessingException e) {
            throw new RuntimeException("序列化任务数据失败", e);
        }
        
        taskMapper.insert(entity);

        TaskContext ctx = new TaskContext();
        ctx.setEntity(entity);
        ctx.setPoints(new ArrayList<>(routePoints));
        ctx.setLogs(new CopyOnWriteArrayList<>());
        ctx.setState(TaskState.running);
        ctx.setVerifyCode(req.getVerifyCode());
        ctx.setSno(req.getSno());

        activeTasks.put(taskId, ctx);

        if (autoTechnicianFlow) {
            triggerSign(ctx);
        }
        fireReportIfDue(ctx, REPORT_STAGE_START);

        scheduleNext(ctx);

        StartResult result = new StartResult();
        result.setTaskId(taskId);
        result.setTotalPoints(routePoints.size());
        result.setEstimatedDuration(routePoints.size() * req.getInterval());
        result.setRouteDistance(0);
        return result;
    }

    public synchronized void pause(String taskId) {
        TaskContext ctx = getActiveTask(taskId);
        if (ctx.getState() != TaskState.running) throw new IllegalStateException("任务未在运行");
        ctx.setState(TaskState.paused);
        if (ctx.getFuture() != null) ctx.getFuture().cancel(false);
        updateTaskStatusInDb(ctx);
    }

    public synchronized void resume(String taskId) {
        TaskContext ctx = getActiveTask(taskId);
        if (ctx.getState() != TaskState.paused) throw new IllegalStateException("任务未暂停");
        // 暂停时已恢复成未上班的，继续跑就再上一次班
        ctx.setAutoClockedIn(Boolean.TRUE.equals(ctx.getEntity().getDutyRestore()));
        ctx.setState(TaskState.running);
        updateTaskStatusInDb(ctx);
        scheduleNext(ctx);
    }

    public synchronized void stop(String taskId) {
        TaskContext ctx = getActiveTask(taskId);
        if (ctx.getFuture() != null) ctx.getFuture().cancel(false);
        ctx.setState(TaskState.stopped);
        updateTaskStatusInDb(ctx);
        // Optional: remove from activeTasks or keep it for a while to let frontend query it
    }

    public TaskStatus getStatus(String taskId) {
        TaskContext ctx = activeTasks.get(taskId);
        if (ctx == null) {
            // maybe taskId is actually workId? Look up active tasks by workId
            for (TaskContext t : activeTasks.values()) {
                if (taskId.equals(t.getEntity().getWorkId())) {
                    return buildStatusFromCtx(t);
                }
            }

            // fallback to db (check both taskId and workId)
            RescueTask entity = taskMapper.selectOne(new LambdaQueryWrapper<RescueTask>()
                    .eq(RescueTask::getTaskId, taskId)
                    .or()
                    .eq(RescueTask::getWorkId, taskId)
                    .orderByDesc(RescueTask::getCreatedAt)
                    .last("LIMIT 1"));
            if (entity == null) {
                throw new IllegalArgumentException("任务不存在: " + taskId);
            }
            return buildStatusFromDb(entity);
        }
        return buildStatusFromCtx(ctx);
    }

    /** 任务大盘只展示最近 N 天创建的任务，避免长时间运行后任务无限堆积。 */
    private static final int DASHBOARD_RETENTION_DAYS = 7;

    public List<TaskStatus> getAllStatus() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(DASHBOARD_RETENTION_DAYS);
        return activeTasks.values().stream()
                .filter(ctx -> {
                    LocalDateTime created = ctx.getEntity().getCreatedAt();
                    return created == null || !created.isBefore(cutoff);
                })
                .map(this::buildStatusFromCtx)
                .collect(Collectors.toList());
    }

    public Map<String, Object> getLogs(String taskId, int page, int limit) {
        TaskContext ctx = activeTasks.get(taskId);
        if (ctx == null) {
            // maybe taskId is actually workId?
            for (TaskContext t : activeTasks.values()) {
                if (taskId.equals(t.getEntity().getWorkId())) {
                    ctx = t;
                    break;
                }
            }
        }
        
        List<ReportLog> all;
        if (ctx != null) {
            all = new ArrayList<>(ctx.getLogs());
        } else {
            RescueTask entity = taskMapper.selectOne(new LambdaQueryWrapper<RescueTask>()
                    .eq(RescueTask::getTaskId, taskId)
                    .or()
                    .eq(RescueTask::getWorkId, taskId)
                    .orderByDesc(RescueTask::getCreatedAt)
                    .last("LIMIT 1"));
            if (entity == null) throw new IllegalArgumentException("任务不存在: " + taskId);
            try {
                all = objectMapper.readValue(entity.getLogsJson(), new TypeReference<List<ReportLog>>() {});
            } catch (Exception e) {
                all = new ArrayList<>();
            }
        }
        
        Collections.reverse(all);
        int total = all.size();
        int from = Math.min((page - 1) * limit, total);
        int to = Math.min(from + limit, total);
        Map<String, Object> result = new HashMap<>();
        result.put("total", total);
        result.put("logs", all.subList(from, to));
        return result;
    }

    /**
     * 还在跑（running / paused）的任务，按 caseId 或技师 jisId 找。平台一位技师同时只能有一个执行中任务，
     * 一单也只允许一个活跃任务，自然语言控制在派单前用它挡掉注定失败的组合。
     */
    public List<String> activeTaskIds(String caseId, String jisId) {
        return activeTasks.values().stream()
                .filter(ctx -> ctx.getState() == TaskState.running || ctx.getState() == TaskState.paused)
                .filter(ctx -> (caseId != null && caseId.equals(ctx.getEntity().getCaseId()))
                        || (jisId != null && jisId.equals(ctx.getEntity().getJisId())))
                .map(ctx -> ctx.getEntity().getTaskId())
                .collect(Collectors.toList());
    }

    /** 技师手上还在跑（running / paused）的任务各属哪一单：小鹏同组的单允许同一技师并行 */
    public List<String> activeCaseIds(String jisId) {
        if (jisId == null) return List.of();
        return activeTasks.values().stream()
                .filter(ctx -> ctx.getState() == TaskState.running || ctx.getState() == TaskState.paused)
                .filter(ctx -> jisId.equals(ctx.getEntity().getJisId()))
                .map(ctx -> ctx.getEntity().getCaseId())
                .distinct()
                .collect(Collectors.toList());
    }

    /** 这单最近一次模拟任务的联动探测记录（小鹏同组单）；没有回 null */
    public String latestLinkNote(String caseId) {
        RescueTask row = taskMapper.selectOne(new LambdaQueryWrapper<RescueTask>()
                .eq(RescueTask::getCaseId, caseId)
                .orderByDesc(RescueTask::getCreatedAt)
                .last("LIMIT 1"));
        if (row == null) return null;
        TaskContext ctx = activeTasks.get(row.getTaskId());
        return ctx != null ? ctx.getEntity().getLinkNote() : row.getLinkNote();
    }

    /** 续跑要看的：这单最近一次模拟任务走到了哪 */
    public record FlowSnapshot(String taskId, String caseId, String workId, String jisId, String jisName, String state,
                               String channel, boolean autoFlow, boolean uploadPhotos, boolean signed, boolean arrived,
                               boolean started, boolean completed, String stopAfter, int reported, int total,
                               int intervalSeconds) {
        /** 已走到的步骤：0 还没签收 / 1 签收 / 2 到达 / 3 开始 / 4 完成 */
        public int step() {
            return completed ? 4 : started ? 3 : arrived ? 2 : signed ? 1 : 0;
        }
    }

    /** 这单最近一次（按创建时间）的模拟任务；内存里有就用内存的（标志位比库里新），没有回 null */
    public FlowSnapshot latestFlow(String caseId) {
        RescueTask row = taskMapper.selectOne(new LambdaQueryWrapper<RescueTask>()
                .eq(RescueTask::getCaseId, caseId)
                .orderByDesc(RescueTask::getCreatedAt)
                .last("LIMIT 1"));
        return row == null ? null : snapshotOf(row);
    }

    /** 测试用：不经库，直接按内存里的任务取快照 */
    FlowSnapshot latestFlowFromMemoryForTest(String taskId) {
        TaskContext ctx = activeTasks.get(taskId);
        return ctx == null ? null : snapshotOf(ctx.getEntity());
    }

    private FlowSnapshot snapshotOf(RescueTask row) {
        TaskContext ctx = activeTasks.get(row.getTaskId());
        RescueTask e = ctx != null ? ctx.getEntity() : row;
        String state = ctx != null ? ctx.getState().name() : String.valueOf(e.getStatus());
        int total;
        if (ctx != null) {
            total = ctx.getPoints().size();
        } else {
            try {
                total = objectMapper.readValue(e.getRoutePointsJson(), new TypeReference<List<RoutePoint>>() {}).size();
            } catch (Exception ex) {
                total = 0;
            }
        }
        int reported = e.getCurrentPointIndex() == null ? 0 : e.getCurrentPointIndex();
        return new FlowSnapshot(e.getTaskId(), e.getCaseId(), e.getWorkId(), e.getJisId(), e.getJisName(), state,
                e.getChannel() == null ? "APP" : e.getChannel(),
                Boolean.TRUE.equals(e.getAutoTechnicianFlow()), Boolean.TRUE.equals(e.getUploadPhotos()),
                Boolean.TRUE.equals(e.getSigned()), Boolean.TRUE.equals(e.getArrived()),
                Boolean.TRUE.equals(e.getStarted()), Boolean.TRUE.equals(e.getCompleted()),
                e.getStopAfter(), Math.min(reported, total), total,
                e.getIntervalSeconds() == null ? 30 : e.getIntervalSeconds());
    }

    /**
     * 续跑：把一单停在中途（停止点 / 中途失败）的模拟<b>接着同一个任务</b>往下走——同一个 taskId、日志接着记，
     * 剩下的路线照常上报，到达 / 开始 / 完成照常按进度和照片闸门触发；路线已跑完就每一拍推一步。
     * 还没签收的先补签收。技师 App token 换成调用方刚登录拿到的（旧的可能已被别的登录挤掉）。
     *
     * @param stopAfter 这次走到哪停（signed / arrived / started），null = 走到完成；必须在当前步骤之后
     */
    public TaskStatus continueFlow(String taskId, String stopAfter, String esbToken) {
        TaskContext old = activeTasks.get(taskId);
        RescueTask e = old != null ? old.getEntity()
                : taskMapper.selectOne(new LambdaQueryWrapper<RescueTask>().eq(RescueTask::getTaskId, taskId).last("LIMIT 1"));
        if (e == null) throw new IllegalArgumentException("任务不存在: " + taskId);
        if (old != null && (old.getState() == TaskState.running || old.getState() == TaskState.paused)) {
            throw new IllegalStateException("任务 " + taskId + " 还在跑（" + old.getState() + "），不用续跑");
        }
        if (isH5(e)) throw new IllegalStateException("H5 通道的任务不支持续跑");
        if (!Boolean.TRUE.equals(e.getAutoTechnicianFlow()) || e.getWorkId() == null) {
            throw new IllegalStateException("任务 " + taskId + " 没开自动技师流程（或没有救援任务号），续跑不了");
        }
        if (Boolean.TRUE.equals(e.getCompleted())) throw new IllegalStateException("任务 " + taskId + " 已经走到完成了");
        String stop = normalizeStopAfter(stopAfter);
        int current = Boolean.TRUE.equals(e.getStarted()) ? 3 : Boolean.TRUE.equals(e.getArrived()) ? 2
                : Boolean.TRUE.equals(e.getSigned()) ? 1 : 0;
        if (stepIndex(stop) <= current) {
            throw new IllegalArgumentException("已经走到第 " + current + " 步了，停止点要在它之后");
        }
        e.setStopAfter(stop);
        if (esbToken != null && !esbToken.isBlank()) e.setEsbToken(esbToken);
        e.setStatus(TaskState.running.name());
        e.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(e);
        if (stop == null) {
            // updateById 不写 null 字段（MyBatis-Plus 默认 NOT_NULL）：不显式清掉的话库里还是旧停止点，
            // 后端一重启恢复出来就又在那一步收尾了（2026-12-02 2612022700003 续跑到完成时发现）
            taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<RescueTask>()
                    .eq("task_id", taskId).set("stop_after", null));
        }
        try {
            restoreTask(e);
        } catch (Exception ex) {
            e.setStatus(TaskState.stopped.name());
            taskMapper.updateById(e);
            throw new IllegalStateException("恢复任务失败：" + ex.getMessage(), ex);
        }
        TaskContext ctx = activeTasks.get(taskId);
        log.info("[续跑] 任务 {} 订单 {} 从第 {} 步接着走，停止点 {}", taskId, e.getCaseId(), current, stop == null ? "完成" : stop);
        if (!Boolean.TRUE.equals(e.getSigned())) {
            triggerSign(ctx);
            if (!Boolean.TRUE.equals(e.getSigned())) {
                if (ctx.getFuture() != null) ctx.getFuture().cancel(false);
                ctx.setState(TaskState.stopped);
                updateTaskStatusInDb(ctx);
                throw new IllegalStateException("续跑时技师签收失败，任务已停下（看任务日志）");
            }
        }
        return buildStatusFromCtx(ctx);
    }

    public String getActiveWorkIdByCaseId(String caseId) {
        if (caseId == null || caseId.isBlank()) return null;

        // 1. Search in active in-memory tasks
        for (TaskContext ctx : activeTasks.values()) {
            if (caseId.equals(ctx.getEntity().getCaseId())) {
                return ctx.getEntity().getWorkId();
            }
        }

        // 2. Fallback to DB query
        RescueTask dbTask = taskMapper.selectOne(
            new LambdaQueryWrapper<RescueTask>()
                .eq(RescueTask::getCaseId, caseId)
                .orderByDesc(RescueTask::getCreatedAt)
                .last("LIMIT 1")
        );

        if (dbTask != null) {
            return dbTask.getWorkId();
        }
        return null;
    }

    // ── Internal ─────────────────────────────────────────────────────────────

    private TaskContext getActiveTask(String taskId) {
        TaskContext ctx = activeTasks.get(taskId);
        if (ctx == null) {
            // try by workId
            for (TaskContext t : activeTasks.values()) {
                if (taskId.equals(t.getEntity().getWorkId())) {
                    ctx = t;
                    break;
                }
            }
        }
        if (ctx == null) throw new IllegalArgumentException("任务不活跃或不存在: " + taskId);
        return ctx;
    }

    private void restoreTask(RescueTask task) throws Exception {
        TaskContext ctx = new TaskContext();
        ctx.setEntity(task);
        ctx.setAutoClockedIn(Boolean.TRUE.equals(task.getDutyRestore()));
        ctx.setState(TaskState.running);
        ctx.setPoints(objectMapper.readValue(task.getRoutePointsJson(), new TypeReference<List<RoutePoint>>() {}));
        ctx.setLogs(new CopyOnWriteArrayList<>(objectMapper.readValue(task.getLogsJson(), new TypeReference<List<ReportLog>>() {})));
        if (!ctx.getLogs().isEmpty()) {
            ctx.setLastLog(ctx.getLogs().get(ctx.getLogs().size() - 1));
        }
        try {
            ctx.setStageNote(hookStore.latestNote(task.getTaskId()));
        } catch (RuntimeException ex) {
            log.warn("恢复任务 {} 的钩子提示失败: {}", task.getTaskId(), ex.getMessage());
        }
        activeTasks.put(task.getTaskId(), ctx);
        log.info("恢复任务 {}, 当前进度 {}/{}", task.getTaskId(), task.getCurrentPointIndex(), ctx.getPoints().size());
        
        // 恢复进度后立即重新调度
        scheduleNext(ctx);
    }

    private void scheduleNext(TaskContext ctx) {
        ctx.setFuture(taskScheduler.schedule(() -> reportTick(ctx), 
            new Date(System.currentTimeMillis() + ctx.getEntity().getIntervalSeconds() * 1000L)));
    }

    private void reportTick(TaskContext ctx) {
        if (ctx.getState() != TaskState.running) return;

        RescueTask entity = ctx.getEntity();
        int idx = entity.getCurrentPointIndex();
        
        if (idx >= ctx.getPoints().size()) {
            // 路线已跑完，只剩照片 / 技师完成没走完
            advanceTechnicianFlow(ctx, 1.0);
            if (waitingForPhotos(ctx) && !stopPointReached(ctx)) {
                scheduleNext(ctx);
            } else {
                ctx.setState(TaskState.completed);
                updateTaskStatusInDb(ctx);
            }
            return;
        }

        RoutePoint point = ctx.getPoints().get(idx);
        boolean success = true;
        String msg = "ok";

        try {
            double lon = Double.parseDouble(point.getLon());
            double lat = Double.parseDouble(point.getLat());
            if (isH5(entity)) {
                try {
                    h5Api.uploadPosition(entity.getH5Id(), entity.getCaseId(), lon, lat);
                } catch (RuntimeException e) {
                    log.warn("H5 位置上报失败 caseId={} (已忽略): {}", entity.getCaseId(), e.getMessage());
                }
                log.info("任务 [{}] H5上报位置 [{}/{}] lon={} lat={}",
                        entity.getTaskId(), idx + 1, ctx.getPoints().size(), point.getLon(), point.getLat());
            } else if (isKefu(entity)) {
                msg = "客服执行，不上报位置";
            } else {
                // 路线是高德 GCJ-02；平台把逐点上报的坐标当 WGS-84、存的时候再转成 GCJ-02，不先转回去会偏几百米。车辆位置同样按 WGS-84 报
                double[] wgs = com.rescue.util.CoordUtil.gcj02ToWgs84(lon, lat);
                // 开了自动技师流程的单完工会传整段轨迹，再逐点报会把其中一段顶成 1 个点（见 reportLocation）
                Map<String, Object> resp = Boolean.TRUE.equals(entity.getAutoTechnicianFlow()) ? null
                        : externalApi.reportLocation(wgs[0], wgs[1], entity.getCaseId(), entity.getEsbToken());
                reportVehPosition(ctx, wgs[0], wgs[1]);
                log.info("任务 [{}] 上报位置 [{}/{}] lon={} lat={} resp={}",
                    entity.getTaskId(), idx + 1, ctx.getPoints().size(), point.getLon(), point.getLat(), resp);
                Object respCode = resp != null ? resp.get("code") : null;
                if (respCode != null && !respCode.toString().equals("200") && !respCode.toString().equals("0")) {
                    success = false;
                    msg = resp.get("msg") != null ? resp.get("msg").toString() : "上报失败";
                }
            }
        } catch (Exception e) {
            success = false;
            msg = e.getMessage();
        }

        ReportLog entry = new ReportLog();
        entry.setSeq(idx + 1);
        entry.setTimestamp(LocalDateTime.now().format(FMT));
        entry.setLon(point.getLon());
        entry.setLat(point.getLat());
        entry.setSuccess(success);
        entry.setResponseCode(success ? 200 : 500);
        entry.setResponseMsg(msg);
        
        ctx.getLogs().add(entry);
        ctx.setLastLog(entry);
        
        // Update DB index
        entity.setCurrentPointIndex(idx + 1);
        entity.setUpdatedAt(LocalDateTime.now());
        
        advanceTechnicianFlow(ctx, (idx + 1) * 1.0 / ctx.getPoints().size());
        
        updateTaskProgressInDb(ctx);

        if (ctx.getState() == TaskState.running && stopPointReached(ctx)) {
            log.info("任务 [{}] 已走到停止点 {}，模拟结束", entity.getTaskId(), entity.getStopAfter());
            ctx.setState(TaskState.completed);
            updateTaskStatusInDb(ctx);
            return;
        }
        if (ctx.getState() == TaskState.running
                && (entity.getCurrentPointIndex() < ctx.getPoints().size() || waitingForPhotos(ctx))) {
            scheduleNext(ctx);
        } else if (entity.getCurrentPointIndex() >= ctx.getPoints().size()) {
            ctx.setState(TaskState.completed);
            updateTaskStatusInDb(ctx);
        }
    }

    private void updateTaskStatusInDb(TaskContext ctx) {
        RescueTask entity = ctx.getEntity();
        entity.setStatus(ctx.getState().name());
        entity.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(entity);
        if (ctx.getState() != TaskState.running) restoreDuty(ctx);
    }
    
    private void updateTaskProgressInDb(TaskContext ctx) {
        RescueTask entity = ctx.getEntity();
        try {
            entity.setLogsJson(objectMapper.writeValueAsString(ctx.getLogs()));
        } catch (Exception e) {
            log.error("Failed to serialize logs", e);
        }
        taskMapper.updateById(entity);
    }

    /**
     * 小鹏同组联动（{@link XpengLink}）：签收 / 到达 / 开始之前看平台是不是已经替这单做了——做了就不再点（返回 true），
     * 该联动没联动就照常自己点；探测结果一步一行记进 link_note。不是这类单（没有 linkGroup）、H5 通道不查。
     */
    private boolean linkedAlready(TaskContext ctx, String jisStep) {
        RescueTask e = ctx.getEntity();
        if (xpengLink == null || isH5(e) || e.getLinkGroup() == null || e.getLinkGroup().isBlank()) return false;
        XpengLink.Step step = XpengLink.Step.of(jisStep);
        if (step == null) return false;
        XpengLink.Probe p = xpengLink.probe(step, e.getCaseId(), e.getWorkId(), e.getJisId(), e.getLinkGroup());
        if (p.note() != null) {
            String line = com.rescue.util.PlatformTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " " + p.note();
            e.setLinkNote(e.getLinkNote() == null || e.getLinkNote().isBlank() ? line : e.getLinkNote() + "\n" + line);
            log.info("[xpeng] {} caseId={} {}", jisStep, e.getCaseId(), p.note());
        }
        if (p.skip()) {
            ctx.setFlowError(null);
            updateTaskProgressInDb(ctx);
        }
        return p.skip();
    }

    private void triggerSign(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        Runnable action = isH5(e)
                ? () -> {
                    double[] p = currentLonLat(ctx);
                    h5Api.checkVerifyCode(e.getJisPhone(), ctx.getSno(), ctx.getVerifyCode(),
                            e.getCaseId(), e.getDeviceNumber(), resolveH5RescueCategory(ctx));
                    h5Api.checkDevice(e.getCaseId(), e.getDeviceNumber());
                    h5Api.jisSign(e.getH5Id(), e.getCaseId(), e.getJisName(), e.getJisPhone(), p[0], p[1]);
                }
                : techStep(ctx, "jisSign", () -> externalApi.technicianSign(e.getCaseId(), buildAutoActionRequest(ctx), e.getEsbToken()));
        if (linkedAlready(ctx, "jisSign") || tryWithRetry("jisSign", ctx, action)) {
            e.setSigned(true);
            updateTaskProgressInDb(ctx);
            fireReportIfDue(ctx, "signed");
        }
    }

    private void triggerArrive(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        Runnable action = isH5(e)
                ? () -> {
                    double[] p = currentLonLat(ctx);
                    h5Api.checkDevice(e.getCaseId(), e.getDeviceNumber());
                    h5Api.jisArrive(e.getH5Id(), e.getCaseId(), e.getJisName(), p[0], p[1]);
                }
                : techStep(ctx, "jisArrive", () -> externalApi.technicianArrive(e.getCaseId(), buildAutoActionRequest(ctx), e.getEsbToken()));
        if (linkedAlready(ctx, "jisArrive") || tryWithRetry("jisArrive", ctx, action)) {
            e.setArrived(true);
            ctx.setArriveReportedCount(e.getCurrentPointIndex());
            updateTaskProgressInDb(ctx);
            startStepPhotos(ctx, 2, 2, "到场照片");
            fireReportIfDue(ctx, "arrived");
        }
    }

    private void triggerStart(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        Runnable action = isH5(e)
                ? () -> {
                    double[] p = currentLonLat(ctx);
                    h5Api.checkDevice(e.getCaseId(), e.getDeviceNumber());
                    h5Api.jisStart(e.getH5Id(), e.getCaseId(), e.getJisName(), p[0], p[1]);
                }
                : techStep(ctx, "jisStart", () -> externalApi.technicianStart(e.getCaseId(), buildAutoActionRequest(ctx), e.getEsbToken()));
        if (linkedAlready(ctx, "jisStart") || tryWithRetry("jisStart", ctx, action)) {
            e.setStarted(true);
            updateTaskProgressInDb(ctx);
            startStepPhotos(ctx, 3, 3, "施救照片");
            fireReportIfDue(ctx, "started");
        }
    }

    private void triggerComplete(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        Runnable action = isH5(e)
                ? () -> {
                    double[] p = currentLonLat(ctx);
                    h5Api.checkDevice(e.getCaseId(), e.getDeviceNumber());
                    h5Api.jisComplete(e.getH5Id(), e.getCaseId(), e.getJisName(), p[0], p[1], resolveH5RescueCategory(ctx));
                }
                : techStep(ctx, "jisComplete", () -> externalApi.technicianComplete(e.getCaseId(), buildAutoActionRequest(ctx), e.getEsbToken()));
        if (tryWithRetry("jisComplete", ctx, action)) {
            e.setCompleted(true);
            updateTaskProgressInDb(ctx);
            // 技师 App 点完成后会把整段定位轨迹一次性传上去；H5 通道走技师 H5 页面、客服代点没有手机，都没有这一步
            if (!isH5(e) && !isKefu(e)) uploadAppTrack(ctx);
            fireReportIfDue(ctx, "completed");
        }
    }

    /** 完工整段轨迹：已上报的点按到达切两段，转 WGS-84、时间转北京时间，里程按轨迹累加；失败只记日志 */
    private void uploadAppTrack(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        try {
            int total = ctx.getPoints().size();
            int arrive = ctx.getArriveReportedCount() != null ? ctx.getArriveReportedCount()
                    : (int) Math.ceil(0.25 * total - 1e-9);
            AppTrack t = buildAppTrack(ctx.getLogs(), arrive, java.time.ZoneId.systemDefault());
            externalApi.uploadAppTrack(e.getCaseId(), e.getWorkId(), t.kilomiles(), t.signToArrive(), t.arriveToFinish(), e.getEsbToken());
            log.info("[auto] 完工轨迹已上传 caseId={} {} km，签收→到达 {} 点，到达→完成 {} 点",
                    e.getCaseId(), t.kilomiles(), t.signToArrive().size(), t.arriveToFinish().size());
        } catch (RuntimeException ex) {
            log.warn("[auto] 完工轨迹上传失败 caseId={}（不影响订单）: {}", e.getCaseId(), ex.getMessage());
        }
    }

    /**
     * App 通道报车辆当前位置，没 vehId（或不是数字）跳过。技师上班时走 App 接口，坐席监控地图和订单实时位置都更新；
     * 其它情况（没上班、车没绑这位技师、查不到状态）走按车上报，只更新订单实时位置。
     * 每次都先查技师上没上班：App 接口的报文带着上班状态，中途下班了还接着报很可能把人改回「接单中」。
     */
    private void reportVehPosition(TaskContext ctx, double wgsLon, double wgsLat) {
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
        } catch (java.util.concurrent.RejectedExecutionException ex) {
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
        boolean running = ctx.getState() == TaskState.running;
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
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<RescueTask>()
                .eq("task_id", e.getTaskId()).set("duty_restore", restore));
        e.setDutyRestore(restore);
    }

    /** 任务结束 / 停止 / 暂停：自动上过班的恢复成未上班。没自动上班的什么都不做 */
    private void restoreDuty(TaskContext ctx) {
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
        } catch (java.util.concurrent.RejectedExecutionException ex) {
            log.error("任务 [{}] 自动下班没排上: {}", ctx.getEntity().getTaskId(), ex.getMessage());
        }
    }

    private void clockOff(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        if (!Boolean.TRUE.equals(e.getDutyRestore())) return;
        TaskContext now = activeTasks.get(e.getTaskId());
        if (now != null && now.getState() == TaskState.running) return; // 又接着跑了，等它结束
        for (TaskContext o : activeTasks.values()) {
            RescueTask oe = o.getEntity();
            if (o.getState() != TaskState.running || isH5(oe) || isKefu(oe) || !Objects.equals(oe.getJisId(), e.getJisId())) continue;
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
        RoutePoint p = ctx.getPoints().get(idx);
        double[] wgs = com.rescue.util.CoordUtil.gcj02ToWgs84(Double.parseDouble(p.getLon()), Double.parseDouble(p.getLat()));
        externalApi.clockOff(veh, wgs[0], wgs[1], e.getAppVersion(), e.getEsbToken());
        clockedOffAt.put(veh.jisId(), System.currentTimeMillis());
        saveDutyRestore(e, false);
        ctx.setVehPositionNote(veh.jisName() + " 已恢复成未上班");
        log.info("任务 [{}] 已让 {} 恢复成未上班", e.getTaskId(), veh.jisName());
    }

    record AppTrack(List<Map<String, Object>> signToArrive, List<Map<String, Object>> arriveToFinish, double kilomiles) {}

    /**
     * 把上报记录转成 App 轨迹：seq ≤ arriveCount 归「签收→到达」，其余归「到达→完成」；同一 seq 只留最后一次（重启续跑会重报）。
     * 记录里的坐标是高德 GCJ-02，转成 WGS-84（与真机一致）；时间是服务器本地时区（容器 UTC），转成北京时间。
     */
    static AppTrack buildAppTrack(List<ReportLog> logs, int arriveCount, java.time.ZoneId logZone) {
        java.util.TreeMap<Integer, ReportLog> bySeq = new java.util.TreeMap<>();
        if (logs != null) for (ReportLog l : logs) bySeq.put(l.getSeq(), l);
        List<Map<String, Object>> a = new ArrayList<>(), b = new ArrayList<>();
        double km = 0;
        double[] prev = null;
        for (ReportLog l : bySeq.values()) {
            double[] w;
            try {
                w = com.rescue.util.CoordUtil.gcj02ToWgs84(Double.parseDouble(l.getLon()), Double.parseDouble(l.getLat()));
            } catch (RuntimeException ex) {
                continue;
            }
            if (prev != null) km += haversineKm(prev, w);
            prev = w;
            String time = l.getTimestamp();
            try {
                time = LocalDateTime.parse(l.getTimestamp(), FMT).atZone(logZone)
                        .withZoneSameInstant(com.rescue.util.PlatformTime.ZONE).toLocalDateTime().format(FMT);
            } catch (RuntimeException ignored) {
                // 解析不了就原样
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("lat", w[1]);
            p.put("lon", w[0]);
            p.put("type", "unknow");
            p.put("time", time);
            p.put("ang", -1.0);
            p.put("speed", -1.0);
            (l.getSeq() <= arriveCount ? a : b).add(p);
        }
        return new AppTrack(a, b, Math.round(km * 100) / 100.0);
    }

    private static double haversineKm(double[] p, double[] q) {
        double r = 6371.0088;
        double dLat = Math.toRadians(q[1] - p[1]), dLon = Math.toRadians(q[0] - p[0]);
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(p[1])) * Math.cos(Math.toRadians(q[1])) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(h));
    }

    /** 当前采样点的 [lon, lat]（double）；没有点时回退 [0,0] */
    private double[] currentLonLat(TaskContext ctx) {
        List<RoutePoint> pts = ctx.getPoints();
        if (pts.isEmpty()) return new double[]{0, 0};
        int idx = Math.min(Math.max(0, ctx.getEntity().getCurrentPointIndex() - 1), pts.size() - 1);
        RoutePoint p = pts.get(idx);
        try {
            return new double[]{Double.parseDouble(p.getLon()), Double.parseDouble(p.getLat())};
        } catch (NumberFormatException ex) {
            return new double[]{0, 0};
        }
    }

    /** H5 完成 / 验证码校验要带的救援项目（逗号串）；从 getOrderInfo 的 rescueCategoryList 取一次后缓存 */
    @SuppressWarnings("unchecked")
    private String resolveH5RescueCategory(TaskContext ctx) {
        if (ctx.getH5RescueCategory() != null) return ctx.getH5RescueCategory();
        String result = "1";
        try {
            Map<String, Object> info = h5Api.getOrderInfo(ctx.getEntity().getH5Id());
            Object list = info.get("rescueCategoryList");
            if (list instanceof List<?> l && !l.isEmpty()) {
                result = l.stream().map(String::valueOf).collect(Collectors.joining(","));
            }
        } catch (RuntimeException ex) {
            log.warn("H5 取 rescueCategory 失败 caseId={}，用默认 1: {}", ctx.getEntity().getCaseId(), ex.getMessage());
        }
        ctx.setH5RescueCategory(result);
        return result;
    }

    // ── 救援过程中传照片 ─────────────────────────────────────────

    /** 路线跑完后最多再等多久（照片传完 + 技师完成），超时就按已完成收尾 */
    private static final long END_WAIT_LIMIT_MS = 15 * 60 * 1000L;

    /**
     * 按进度推进技师动作。开了传照片时，上一步的照片没传完就先不点下一步，与技师 App（H5 app-signed.vue）一致：
     * 拍完第 1 步（到达里程照 / 到达现场照…）才能「到达」，到达后拍完第 2 步才能「开始」，
     * 开始后拍第 3 步（上板 / 施救），第 4 步起（目的地里程照 / 到达终点照 / 卸车 / 确认书…）拍完才能「救援完成」。
     * 所以第 1 步在到达点（25%）传、传完再点到达；第 4 步起在路线终点传、传完再点完成——照片的位置和时间都对得上。
     */
    private void advanceTechnicianFlow(TaskContext ctx, double progress) {
        RescueTask entity = ctx.getEntity();
        if (!Boolean.TRUE.equals(entity.getAutoTechnicianFlow()) || ctx.getPoints().isEmpty()) return;
        if (heldByPhotos(ctx)) return;
        int limit = stepIndex(entity.getStopAfter());
        if (limit >= 2 && progress >= 0.25 && !Boolean.TRUE.equals(entity.getArrived())) {
            if (!ctx.isArrivePhotosQueued()) {
                ctx.setArrivePhotosQueued(true);
                startStepPhotos(ctx, 1, 1, "到达照片");
                if (heldByPhotos(ctx)) return;
            }
            triggerArrive(ctx);
            if (heldByPhotos(ctx)) return;
        }
        if (limit >= 3 && progress >= 0.50 && Boolean.TRUE.equals(entity.getArrived()) && !Boolean.TRUE.equals(entity.getStarted())) {
            triggerStart(ctx);
            if (heldByPhotos(ctx)) return;
        }
        if (limit >= 4 && progress >= 1.00 && Boolean.TRUE.equals(entity.getStarted()) && !Boolean.TRUE.equals(entity.getCompleted())) {
            if (!ctx.isFinishPhotosQueued()) {
                ctx.setFinishPhotosQueued(true);
                startStepPhotos(ctx, 4, Integer.MAX_VALUE, "完工照片");
                if (heldByPhotos(ctx)) return;
            }
            triggerComplete(ctx);
        }
    }

    /** 停止点：signed 1 / arrived 2 / started 3 / 其它（空、completed）4 = 走到完成 */
    static int stepIndex(String stopAfter) {
        if (stopAfter == null) return 4;
        return switch (stopAfter) {
            case "signed" -> 1;
            case "arrived" -> 2;
            case "started" -> 3;
            default -> 4;
        };
    }

    static String normalizeStopAfter(String v) {
        if (v == null) return null;
        String s = v.trim().toLowerCase();
        return switch (s) {
            case "signed", "arrived", "started" -> s;
            default -> null;
        };
    }

    /**
     * 设了停止点、且那一步已成功、它的照片也传完了：模拟到此为止。平台上订单就停在这一步，
     * 技师在平台上仍挂着这单（一位技师同时只能有一个执行中任务）
     */
    private boolean stopPointReached(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        if (e.getStopAfter() == null || !Boolean.TRUE.equals(e.getAutoTechnicianFlow())) return false;
        boolean done = switch (stepIndex(e.getStopAfter())) {
            case 1 -> Boolean.TRUE.equals(e.getSigned());
            case 2 -> Boolean.TRUE.equals(e.getArrived());
            case 3 -> Boolean.TRUE.equals(e.getStarted());
            default -> false;
        };
        return done && photosIdle(ctx);
    }

    private static boolean photosIdle(TaskContext ctx) {
        Future<?> job = ctx.getPhotoJob();
        return job == null || job.isDone();
    }

    /** 照片还没传完，这一拍不往下走 */
    private static boolean heldByPhotos(TaskContext ctx) {
        boolean held = !photosIdle(ctx);
        ctx.setHeldByPhotos(held);
        return held;
    }

    /** 路线已跑完，但照片还在传（或传完还没来得及点完成）——任务先别结束 */
    private boolean waitingForPhotos(TaskContext ctx) {
        RescueTask entity = ctx.getEntity();
        if (!Boolean.TRUE.equals(entity.getAutoTechnicianFlow()) || !Boolean.TRUE.equals(entity.getUploadPhotos())) return false;
        if (entity.getCurrentPointIndex() < ctx.getPoints().size()) return false;
        if (Boolean.TRUE.equals(entity.getCompleted())) return false;
        if (ctx.getEndWaitSince() == null) ctx.setEndWaitSince(System.currentTimeMillis());
        if (System.currentTimeMillis() - ctx.getEndWaitSince() > END_WAIT_LIMIT_MS) {
            log.warn("[photo] 任务 {} 跑完后等照片/完成超时，按已完成收尾", entity.getTaskId());
            return false;
        }
        // 不能看此刻照片传没传完：它可能刚好在「先不点完成」之后传完，那样就没有下一拍去点完成，单子停在救援中
        return ctx.isHeldByPhotos();
    }

    private void startStepPhotos(TaskContext ctx, int minStep, int maxStep, String label) {
        RescueTask entity = ctx.getEntity();
        // App 通道走技师 App 的 caseFile/appUploadSingleImage（失败兜底 H5），H5 通道走 uploadImageAndDrawWatermark
        // + from-where didisosJisH5；需要开了开关且拿到了救援任务号(workId)
        if (!Boolean.TRUE.equals(entity.getUploadPhotos()) || entity.getWorkId() == null) return;
        ctx.setPhotoMessage(label + "准备上传");
        ctx.setPhotoJob(caseFileService.uploadStepPhotosAsync(
                new CaseFileService.StepUpload(entity.getCaseId(), entity.getWorkId(), entity.getEsbToken(),
                        entity.getJisName(), minStep, maxStep, label, isH5(entity) ? entity.getH5Id() : null,
                        // 只有技师 App 通道带 operId 走 App 上传；客服代点（技师没 App 账号）仍按 H5 传
                        isH5(entity) || isKefu(entity) ? null : entity.getJisId()),
                () -> currentSpot(ctx),
                ctx::setPhotoMessage));
    }

    private CaseFileService.PhotoSpot currentSpot(TaskContext ctx) {
        List<RoutePoint> pts = ctx.getPoints();
        int idx = Math.min(Math.max(0, ctx.getEntity().getCurrentPointIndex() - 1), pts.size() - 1);
        RoutePoint p = pts.get(idx);
        return new CaseFileService.PhotoSpot(p.getLon(), p.getLat());
    }

    // ── 模拟报备 ─────────────────────────────────────────────────

    private static final String REPORT_STAGE_START = "start";

    /**
     * 启动时把报备场景定下来：前端指定了场景就用它，否则在给定类型下按订单来源 / 服务类型匹配。
     * 没命中不算启动失败，只在状态里说明原因。没开自动技师流程就没有签收/到达那些阶段，触发点退回到启动。
     */
    private void resolveReportScene(RescueTask entity, TaskStartRequest req, boolean autoTechnicianFlow) {
        ReportScene scene = null;
        if (req.getReportSceneId() != null) {
            scene = reportSceneService.getScene(req.getReportSceneId());
            if (scene == null) {
                entity.setReportMessage("指定的报备场景不存在");
                return;
            }
        } else {
            scene = reportSceneService.match(req.getReportCategoryId(), req.getCompanyId(), req.getRescueType(),
                    Boolean.TRUE.equals(req.getReportRandom()));
            if (scene == null) {
                entity.setReportMessage("没有适用于该订单来源/服务类型的报备场景");
                return;
            }
        }
        String trigger = req.getReportTrigger() == null || req.getReportTrigger().isBlank()
                ? REPORT_STAGE_START : req.getReportTrigger();
        if (!autoTechnicianFlow && !REPORT_STAGE_START.equals(trigger)) trigger = REPORT_STAGE_START;
        entity.setReportSceneId(scene.getId());
        entity.setReportTrigger(trigger);
        entity.setReportRemark(req.getReportRemark());
        entity.setReportInputValue(req.getReportInputValue());
        entity.setReportSubType(req.getReportSubType());
        entity.setReportMile(req.getReportMile());
        entity.setReportSyncPlatform(Boolean.TRUE.equals(req.getReportSyncPlatform()));
        entity.setReportMessage(reportSceneService.scenePath(scene));
    }

    // ── 步骤钩子 ─────────────────────────────────────────────────

    /** 钩子存哪：线上是 task_stage_hook 表（重启不丢），单测 / 没有库时是内存 */
    private StageHookStore hookStore = new StageHookStore.Memory();
    /** kind → 处理者；处理者构造时自己登记（见 {@link StageHookHandler}） */
    private final Map<String, StageHookHandler> hookHandlers = new ConcurrentHashMap<>();
    private final java.util.concurrent.ExecutorService hookPool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "task-stage-hook");
        t.setDaemon(true);
        return t;
    });

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHookStore(StageHookStore hookStore) {
        this.hookStore = hookStore;
    }

    public void registerHookHandler(StageHookHandler handler) {
        hookHandlers.put(handler.kind(), handler);
    }

    /**
     * 技师步骤成功后跑一次的钩子（signed / arrived / started / completed），异步执行，结果写进任务状态的 {@code stageNote}。
     * 钩子只存 kind + payload（落库），后端重启后照样在那一步触发。注册时那一步已经过了（签收在 {@code start()} 里同步做完）就马上跑。
     */
    public void onStage(String taskId, String stage, String kind, String payload) {
        TaskContext ctx = activeTasks.get(taskId);
        if (ctx == null) throw new IllegalArgumentException("任务不存在: " + taskId);
        if (!hookHandlers.containsKey(kind)) throw new IllegalArgumentException("没有这种步骤钩子：" + kind);
        RescueTask e = ctx.getEntity();
        boolean passed = switch (stage) {
            case "signed" -> Boolean.TRUE.equals(e.getSigned());
            case "arrived" -> Boolean.TRUE.equals(e.getArrived());
            case "started" -> Boolean.TRUE.equals(e.getStarted());
            case "completed" -> Boolean.TRUE.equals(e.getCompleted());
            default -> throw new IllegalArgumentException("没有这个步骤：" + stage);
        };
        String waiting = "等走到「" + stageLabel(stage) + "」";
        hookStore.add(taskId, stage, kind, payload, waiting);
        if (passed) {
            runHooks(ctx, stage);
        } else {
            ctx.setStageNote(waiting);
        }
    }

    /** 把这一步登记的钩子逐个取走执行（取走是原子的，每个只跑一次） */
    private void runHooks(TaskContext ctx, String stage) {
        StageHookStore.Hook hook;
        while ((hook = hookStore.claim(ctx.getEntity().getTaskId(), stage)) != null) {
            runHook(ctx, hook);
        }
    }

    private void runHook(TaskContext ctx, StageHookStore.Hook hook) {
        String label = stageLabel(hook.stage());
        StageHookHandler handler = hookHandlers.get(hook.kind());
        if (handler == null) {
            String note = label + "后：没有「" + hook.kind() + "」的处理者，没有执行";
            ctx.setStageNote(note);
            hookStore.note(hook.id(), note, true);
            log.warn("[hook] 任务 {} {}", ctx.getEntity().getTaskId(), note);
            return;
        }
        String running = label + "后：执行中…";
        ctx.setStageNote(running);
        hookStore.note(hook.id(), running, false);
        hookPool.submit(() -> {
            String note;
            try {
                note = handler.run(hook.payload());
            } catch (RuntimeException ex) {
                note = "失败：" + ex.getMessage();
            }
            String text = label + "后：" + note;
            ctx.setStageNote(text);
            hookStore.note(hook.id(), text, true);
            log.info("[hook] 任务 {} {} 钩子：{}", ctx.getEntity().getTaskId(), hook.stage(), note);
        });
    }

    private static String stageLabel(String stage) {
        return switch (stage) {
            case "signed" -> "签收";
            case "arrived" -> "到达";
            case "started" -> "开始";
            case "completed" -> "完成";
            default -> stage;
        };
    }

    /** 到了任务上配置的触发阶段就把报备交给 ReportSimulationService（异步），只提交一次；同时跑这一步登记的钩子 */
    private void fireReportIfDue(TaskContext ctx, String stage) {
        runHooks(ctx, stage);
        RescueTask entity = ctx.getEntity();
        if (entity.getReportSceneId() == null || Boolean.TRUE.equals(entity.getReportDone())) return;
        if (!stage.equals(entity.getReportTrigger())) return;
        entity.setReportDone(true); // 先占位，免得下一拍再触发一次
        updateTaskProgressInDb(ctx);
        reportSimulationService.simulateAsync(ReportSimulationService.fromTask(entity, stage), rec -> {
            entity.setReportRecordId(rec.getId());
            updateTaskProgressInDb(ctx);
        });
    }

    private void fillReportStatus(TaskStatus s, RescueTask entity) {
        s.setReportEnabled(entity.getReportSceneId() != null);
        s.setReportMessage(entity.getReportMessage());
        s.setReportDone(Boolean.TRUE.equals(entity.getReportDone()));
        s.setReportRecordId(entity.getReportRecordId());
        if (entity.getReportRecordId() != null) {
            try {
                var rec = reportSimulationService.getRecord(entity.getReportRecordId());
                if (rec != null) {
                    s.setReportReply(rec.getSystemReply());
                    s.setReportCustomerNotified(Boolean.TRUE.equals(rec.getNotifyCustomer()));
                    s.setReportCsIntervene(Boolean.TRUE.equals(rec.getCsIntervene()));
                    s.setReportPlatformResult(rec.getPlatformResult());
                }
            } catch (Exception ignored) {}
        }
    }

    private boolean tryWithRetry(String name, TaskContext ctx, Runnable action) {
        String caseId = ctx.getEntity().getCaseId();
        String last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                action.run();
                log.info("[auto] {} 成功 caseId={} attempt={}", name, caseId, attempt);
                ctx.setFlowError(null);
                return true;
            } catch (RuntimeException e) {
                last = e.getMessage();
                log.warn("[auto] {} 失败 caseId={} attempt={}: {}", name, caseId, attempt, e.getMessage());
                // 报错不一定是没成：上一次请求可能平台已处理、只是回包丢了（重试会回「任务状态已变更」）
                if (!isH5(ctx.getEntity()) && stepLanded != null
                        && stepLanded.landed(name, caseId, ctx.getEntity().getWorkId())) {
                    log.info("[auto] {} 报错但平台上已生效，按成功处理 caseId={}", name, caseId);
                    ctx.setFlowError(null);
                    return true;
                }
            }
        }
        log.error("[auto] {} 重试后仍失败 caseId={}", name, caseId);
        ctx.setFlowError(name + " 失败：" + (last == null ? "未知原因" : last));
        return false;
    }

    private TechnicianActionRequest buildAutoActionRequest(TaskContext ctx) {
        RescueTask entity = ctx.getEntity();
        TechnicianActionRequest r = new TechnicianActionRequest();
        r.setTaskId(entity.getWorkId());
        r.setHandleUserId(entity.getJisId());
        r.setHandleUserName(entity.getJisName());
        if (entity.getCompanyId() != null) {
            r.setHandleOrgId(String.valueOf(entity.getCompanyId()));
            r.setCaseFromOrgId(entity.getCompanyId());
        }
        if (entity.getAppVersion() != null && !entity.getAppVersion().isEmpty()) {
            r.setAppVersion(entity.getAppVersion());
        }
        
        int idx = Math.max(0, entity.getCurrentPointIndex() - 1);
        if (!ctx.getPoints().isEmpty() && idx < ctx.getPoints().size()) {
            RoutePoint p = ctx.getPoints().get(idx);
            try {
                r.setRescueRealAddressLon(Double.parseDouble(p.getLon()));
                r.setRescueRealAddressLat(Double.parseDouble(p.getLat()));
            } catch (NumberFormatException ignored) {}
        }
        return r;
    }

    private TaskStatus buildStatusFromCtx(TaskContext ctx) {
        RescueTask entity = ctx.getEntity();
        TaskStatus s = new TaskStatus();
        s.setTaskId(entity.getTaskId());
        s.setCaseId(entity.getCaseId());
        s.setState(ctx.getState());

        int reported = entity.getCurrentPointIndex();
        int total = ctx.getPoints().size();
        s.setReportedCount(reported);
        s.setTotalPoints(total);
        s.setProgress(total > 0 ? (int) ((reported * 100.0) / total) : 0);

        int remaining = total > reported ? (total - reported) * entity.getIntervalSeconds() : 0;
        s.setRemainingTime(remaining);

        int idx = Math.max(0, reported - 1);
        if (!ctx.getPoints().isEmpty() && idx < ctx.getPoints().size()) {
            s.setCurrentPosition(ctx.getPoints().get(idx));
        }

        if (ctx.getLastLog() != null) {
            s.setLastReportTime(ctx.getLastLog().getTimestamp());
            s.setLastReportSuccess(ctx.getLastLog().isSuccess());
            s.setLastReportMsg(ctx.getLastLog().getResponseMsg());
        }
        s.setChannel(entity.getChannel() != null ? entity.getChannel() : "APP");
        s.setAutoTechnicianFlow(Boolean.TRUE.equals(entity.getAutoTechnicianFlow()));
        s.setSigned(Boolean.TRUE.equals(entity.getSigned()));
        s.setArrived(Boolean.TRUE.equals(entity.getArrived()));
        s.setStarted(Boolean.TRUE.equals(entity.getStarted()));
        s.setCompleted(Boolean.TRUE.equals(entity.getCompleted()));
        s.setUploadPhotos(Boolean.TRUE.equals(entity.getUploadPhotos()));
        s.setPhotoMessage(ctx.getPhotoMessage());
        s.setVehPositionNote(ctx.getVehPositionNote());
        s.setStopAfter(entity.getStopAfter());
        s.setFlowError(ctx.getFlowError());
        s.setStageNote(ctx.getStageNote());
        s.setLinkGroup(entity.getLinkGroup());
        s.setLinkNote(entity.getLinkNote());
        fillReportStatus(s, entity);
        return s;
    }
    
    private TaskStatus buildStatusFromDb(RescueTask entity) {
        TaskStatus s = new TaskStatus();
        s.setTaskId(entity.getTaskId());
        s.setCaseId(entity.getCaseId());
        try {
            s.setState(TaskState.valueOf(entity.getStatus()));
        } catch (Exception e) {
            s.setState(TaskState.idle);
        }

        int reported = entity.getCurrentPointIndex() != null ? entity.getCurrentPointIndex() : 0;
        
        List<RoutePoint> points = new ArrayList<>();
        try {
            if (entity.getRoutePointsJson() != null) {
                points = objectMapper.readValue(entity.getRoutePointsJson(), new TypeReference<List<RoutePoint>>() {});
            }
        } catch (Exception ignored) {}
        
        int total = points.size();
        s.setReportedCount(reported);
        s.setTotalPoints(total);
        s.setProgress(total > 0 ? (int) ((reported * 100.0) / total) : 0);
        s.setRemainingTime(total > reported ? (total - reported) * (entity.getIntervalSeconds() != null ? entity.getIntervalSeconds() : 5) : 0);
        
        int idx = Math.max(0, reported - 1);
        if (!points.isEmpty() && idx < points.size()) {
            s.setCurrentPosition(points.get(idx));
        }
        
        s.setChannel(entity.getChannel() != null ? entity.getChannel() : "APP");
        s.setAutoTechnicianFlow(Boolean.TRUE.equals(entity.getAutoTechnicianFlow()));
        s.setSigned(Boolean.TRUE.equals(entity.getSigned()));
        s.setArrived(Boolean.TRUE.equals(entity.getArrived()));
        s.setStarted(Boolean.TRUE.equals(entity.getStarted()));
        s.setCompleted(Boolean.TRUE.equals(entity.getCompleted()));
        s.setStopAfter(entity.getStopAfter());
        s.setLinkGroup(entity.getLinkGroup());
        s.setLinkNote(entity.getLinkNote());
        fillReportStatus(s, entity);
        return s;
    }
}
