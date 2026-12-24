package com.rescue.service;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.entity.ReportScene;
import com.rescue.entity.RescueTask;
import com.rescue.mapper.RescueTaskMapper;
import com.rescue.util.CoordUtil;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

import static com.rescue.service.TaskContext.isH5;
import static com.rescue.service.TaskContext.isKefu;

@Slf4j
@Service
public class TaskService {

    /** 上报日志里的时间 */
    static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public enum TaskState { idle, running, paused, stopped, completed }

    @Data
    public static class RoutePoint {
        private final String lon;
        private final String lat;

        /** 重启恢复时从 route_points_json 读回来；注解不能省，框架不保证能认出参数名 */
        @JsonCreator
        public RoutePoint(@JsonProperty("lon") String lon, @JsonProperty("lat") String lat) {
            this.lon = lon;
            this.lat = lat;
        }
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
    private final ReportSceneService reportSceneService;
    private final ReportSimulationService reportSimulationService;
    private final RescueTaskMapper taskMapper;
    private final ThreadPoolTaskScheduler taskScheduler;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;

    // 内存中的任务句柄集合
    private final Map<String, TaskContext> activeTasks = new ConcurrentHashMap<>();

    /** 技师步骤 + 照片闸门 / 车辆位置 + 自动上下班 / 步骤钩子 / 拼状态 */
    private final TechnicianFlow flow;
    private final AutoDuty duty;
    private final StageHooks hooks = new StageHooks();
    private final TaskStatuses statuses;

    public TaskService(ExternalRescueApiService externalApi, H5RescueApiService h5Api, CaseFileService caseFileService,
                       ReportSceneService reportSceneService, ReportSimulationService reportSimulationService,
                       RescueTaskMapper taskMapper, ThreadPoolTaskScheduler taskScheduler, ObjectMapper objectMapper,
                       JdbcTemplate jdbc) {
        this.externalApi = externalApi;
        this.h5Api = h5Api;
        this.reportSceneService = reportSceneService;
        this.reportSimulationService = reportSimulationService;
        this.taskMapper = taskMapper;
        this.taskScheduler = taskScheduler;
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
        this.flow = new TechnicianFlow(externalApi, h5Api, caseFileService, this::updateTaskProgressInDb, this::fireReportIfDue);
        this.duty = new AutoDuty(externalApi, taskMapper, activeTasks);
        this.statuses = new TaskStatuses(reportSimulationService, objectMapper);
    }

    /** jis* 报错时回查平台是否已生效；单测里可以不设 */
    @Autowired(required = false)
    void setStepLanded(StepLanded stepLanded) {
        flow.setStepLanded(stepLanded);
    }

    /** 小鹏同组联动探测；单测里可以不设 */
    @Autowired(required = false)
    void setXpengLink(XpengLink xpengLink) {
        flow.setXpengLink(xpengLink);
    }

    /** KEFU 通道的技师步骤；单测里可以直接设 */
    @Autowired(required = false)
    void setKefu(KefuIntervene kefu) {
        flow.setKefu(kefu);
    }

    /** 查技师上没上班；没有它就只更新订单实时位置 */
    @Autowired(required = false)
    void setVehicleDuty(VehicleDuty vehicleDuty) {
        duty.setVehicleDuty(vehicleDuty);
    }

    @Autowired
    void setAutoOnDuty(@Value("${task.auto-on-duty:true}") boolean on) {
        duty.setAutoOnDuty(on);
    }

    public boolean isAutoOnDuty() {
        return duty.isAutoOnDuty();
    }

    void setClockOffRetryMs(long... ms) {
        duty.setClockOffRetryMs(ms);
    }

    void setVehPositionPool(Executor pool) {
        duty.setVehPositionPool(pool);
    }

    @Autowired(required = false)
    public void setHookStore(StageHookStore hookStore) {
        hooks.setHookStore(hookStore);
    }

    /** 处理者构造时自己登记（见 {@link StageHookHandler}） */
    public void registerHookHandler(StageHookHandler handler) {
        hooks.register(handler);
    }

    /** 技师步骤成功后跑一次的钩子（signed / arrived / started / completed），结果写进任务状态的 {@code stageNote} */
    public void onStage(String taskId, String stage, String kind, String payload) {
        TaskContext ctx = activeTasks.get(taskId);
        if (ctx == null) throw new IllegalArgumentException("任务不存在: " + taskId);
        hooks.add(ctx, stage, kind, payload);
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
                duty.restoreDuty(ctx);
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
        entity.setStopAfter(autoTechnicianFlow ? TechnicianFlow.normalizeStopAfter(req.getStopAfter()) : null);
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
        } catch (JacksonException e) {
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
            flow.triggerSign(ctx);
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
                    return statuses.fromCtx(t);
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
            return statuses.fromDb(entity);
        }
        return statuses.fromCtx(ctx);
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
                .map(statuses::fromCtx)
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
        String stop = TechnicianFlow.normalizeStopAfter(stopAfter);
        int current = Boolean.TRUE.equals(e.getStarted()) ? 3 : Boolean.TRUE.equals(e.getArrived()) ? 2
                : Boolean.TRUE.equals(e.getSigned()) ? 1 : 0;
        if (TechnicianFlow.stepIndex(stop) <= current) {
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
            taskMapper.update(null, new UpdateWrapper<RescueTask>()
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
            flow.triggerSign(ctx);
            if (!Boolean.TRUE.equals(e.getSigned())) {
                if (ctx.getFuture() != null) ctx.getFuture().cancel(false);
                ctx.setState(TaskState.stopped);
                updateTaskStatusInDb(ctx);
                throw new IllegalStateException("续跑时技师签收失败，任务已停下（看任务日志）");
            }
        }
        return statuses.fromCtx(ctx);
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
            ctx.setStageNote(hooks.latestNote(task.getTaskId()));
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
            flow.advanceTechnicianFlow(ctx, 1.0);
            if (flow.waitingForPhotos(ctx) && !flow.stopPointReached(ctx)) {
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
                double[] wgs = CoordUtil.gcj02ToWgs84(lon, lat);
                // 开了自动技师流程的单完工会传整段轨迹，再逐点报会把其中一段顶成 1 个点（见 reportLocation）
                Map<String, Object> resp = Boolean.TRUE.equals(entity.getAutoTechnicianFlow()) ? null
                        : externalApi.reportLocation(wgs[0], wgs[1], entity.getCaseId(), entity.getEsbToken());
                duty.reportVehPosition(ctx, wgs[0], wgs[1]);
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
        
        flow.advanceTechnicianFlow(ctx, (idx + 1) * 1.0 / ctx.getPoints().size());
        
        updateTaskProgressInDb(ctx);

        if (ctx.getState() == TaskState.running && flow.stopPointReached(ctx)) {
            log.info("任务 [{}] 已走到停止点 {}，模拟结束", entity.getTaskId(), entity.getStopAfter());
            ctx.setState(TaskState.completed);
            updateTaskStatusInDb(ctx);
            return;
        }
        if (ctx.getState() == TaskState.running
                && (entity.getCurrentPointIndex() < ctx.getPoints().size() || flow.waitingForPhotos(ctx))) {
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
        if (ctx.getState() != TaskState.running) duty.restoreDuty(ctx);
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

    /** 到了任务上配置的触发阶段就把报备交给 ReportSimulationService（异步），只提交一次；同时跑这一步登记的钩子 */
    private void fireReportIfDue(TaskContext ctx, String stage) {
        hooks.run(ctx, stage);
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

}
