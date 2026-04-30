package com.rescue.service;

import com.rescue.dto.rescue.TechnicianActionRequest;
import com.rescue.dto.task.TaskStartRequest;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Service
@RequiredArgsConstructor
public class TaskService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    // ── State ────────────────────────────────────────────────────────────────

    public enum TaskState { idle, running, paused, stopped, completed }

    @Data
    public static class RoutePoint {
        private final String lon;
        private final String lat;
    }

    @Data
    public static class TaskStatus {
        private String taskId;
        private TaskState state;
        private int reportedCount;
        private int totalPoints;
        private int progress;
        private int remainingTime;
        private RoutePoint currentPosition;
        private String lastReportTime;
        private boolean lastReportSuccess;
        private boolean autoTechnicianFlow;
        private boolean signed;
        private boolean arrived;
        private boolean started;
        private boolean completed;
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

    private final ExternalRescueApiService externalApi;

    // ── Internal task context ─────────────────────────────────────────────────

    private volatile TaskState state = TaskState.idle;
    private volatile String taskId;
    private volatile String caseId;
    private volatile String workId;
    private volatile String jisId;
    private volatile String jisName;
    private volatile String vehId;
    private volatile String vehNo;
    private volatile String companyName;
    private volatile Integer companyId;
    private volatile String appVersion;
    private volatile String esbToken;
    private volatile List<RoutePoint> points = Collections.emptyList();
    private volatile int intervalSeconds;
    private final AtomicInteger cursor = new AtomicInteger(0);
    private final List<ReportLog> logs = new CopyOnWriteArrayList<>();
    private volatile ReportLog lastLog;

    private volatile boolean autoTechnicianFlow;
    private volatile boolean signed;
    private volatile boolean arrived;
    private volatile boolean started;
    private volatile boolean completed;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private volatile ScheduledFuture<?> reportFuture;

    // ── Public API ────────────────────────────────────────────────────────────

    public synchronized StartResult start(TaskStartRequest req, List<RoutePoint> routePoints) {
        if (state == TaskState.running || state == TaskState.paused) {
            throw new IllegalStateException("任务正在进行中，请先停止");
        }

        taskId = "TASK_" + System.currentTimeMillis();
        caseId = req.getCaseId();
        workId = req.getWorkId();
        jisId = req.getJisId();
        jisName = req.getJisName();
        vehId = req.getVehId();
        vehNo = req.getVehNo();
        companyName = req.getCompanyName();
        companyId = req.getCompanyId();
        appVersion = req.getAppVersion();
        esbToken = req.getEsbToken();
        points = new ArrayList<>(routePoints);
        intervalSeconds = req.getInterval();
        cursor.set(0);
        logs.clear();
        lastLog = null;
        autoTechnicianFlow = Boolean.TRUE.equals(req.getAutoTechnicianFlow());
        if (autoTechnicianFlow && (workId == null || workId.isEmpty())) {
            throw new IllegalArgumentException("自动执行技师流程需要填写任务号(taskId/workId)");
        }
        signed = false;
        arrived = false;
        started = false;
        completed = false;
        state = TaskState.running;

        if (autoTechnicianFlow) {
            triggerSign();
        }

        scheduleNext();

        int total = points.size();
        int estimatedDuration = total * intervalSeconds;

        StartResult result = new StartResult();
        result.setTaskId(taskId);
        result.setTotalPoints(total);
        result.setEstimatedDuration(estimatedDuration);
        result.setRouteDistance(0);
        return result;
    }

    public synchronized void pause() {
        if (state != TaskState.running) throw new IllegalStateException("任务未在运行");
        state = TaskState.paused;
        cancelFuture();
    }

    public synchronized void resume() {
        if (state != TaskState.paused) throw new IllegalStateException("任务未暂停");
        state = TaskState.running;
        scheduleNext();
    }

    public synchronized void stop() {
        cancelFuture();
        state = TaskState.stopped;
    }

    public TaskStatus getStatus() {
        TaskStatus s = new TaskStatus();
        s.setTaskId(taskId);
        s.setState(state);

        int reported = logs.size();
        int total = points.size();
        s.setReportedCount(reported);
        s.setTotalPoints(total);
        s.setProgress(total > 0 ? (int) ((reported * 100.0) / total) : 0);

        int remaining = total > reported ? (total - reported) * intervalSeconds : 0;
        s.setRemainingTime(remaining);

        int idx = Math.max(0, cursor.get() - 1);
        if (!points.isEmpty() && idx < points.size()) {
            s.setCurrentPosition(points.get(idx));
        }

        if (lastLog != null) {
            s.setLastReportTime(lastLog.getTimestamp());
            s.setLastReportSuccess(lastLog.isSuccess());
        }
        s.setAutoTechnicianFlow(autoTechnicianFlow);
        s.setSigned(signed);
        s.setArrived(arrived);
        s.setStarted(started);
        s.setCompleted(completed);
        return s;
    }

    public Map<String, Object> getLogs(int page, int limit) {
        List<ReportLog> all = new ArrayList<>(logs);
        Collections.reverse(all);
        int total = all.size();
        int from = Math.min((page - 1) * limit, total);
        int to = Math.min(from + limit, total);
        Map<String, Object> result = new HashMap<>();
        result.put("total", total);
        result.put("logs", all.subList(from, to));
        return result;
    }

    // ── Internal ─────────────────────────────────────────────────────────────

    private void scheduleNext() {
        reportFuture = scheduler.schedule(this::reportTick, intervalSeconds, TimeUnit.SECONDS);
    }

    private void reportTick() {
        if (state != TaskState.running) return;

        int idx = cursor.getAndIncrement();
        if (idx >= points.size()) {
            state = TaskState.completed;
            return;
        }

        RoutePoint point = points.get(idx);
        boolean success = true;
        String msg = "ok";

        try {
            double lon = Double.parseDouble(point.getLon());
            double lat = Double.parseDouble(point.getLat());
            Map<String, Object> resp = externalApi.reportLocation(lon, lat, caseId, esbToken);
            log.info("上报位置 [{}/{}] lon={} lat={} resp={}", idx + 1, points.size(), point.getLon(), point.getLat(), resp);
            Object respCode = resp != null ? resp.get("code") : null;
            if (respCode != null && !respCode.toString().equals("200") && !respCode.toString().equals("0")) {
                success = false;
                msg = resp.get("msg") != null ? resp.get("msg").toString() : "上报失败";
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
        logs.add(entry);
        lastLog = entry;

        if (autoTechnicianFlow && !points.isEmpty()) {
            double progress = (idx + 1) * 1.0 / points.size();
            if (progress >= 0.25 && !arrived) triggerArrive();
            if (progress >= 0.50 && !started) triggerStart();
            if (progress >= 1.00 && !completed) triggerComplete();
        }

        if (state == TaskState.running && cursor.get() < points.size()) {
            scheduleNext();
        } else if (cursor.get() >= points.size()) {
            state = TaskState.completed;
        }
    }

    private void triggerSign() {
        if (tryWithRetry("jisSign", () -> externalApi.technicianSign(caseId, buildAutoActionRequest(), esbToken))) {
            signed = true;
        }
    }

    private void triggerArrive() {
        if (tryWithRetry("jisArrive", () -> externalApi.technicianArrive(caseId, buildAutoActionRequest(), esbToken))) {
            arrived = true;
        }
    }

    private void triggerStart() {
        if (tryWithRetry("jisStart", () -> externalApi.technicianStart(caseId, buildAutoActionRequest(), esbToken))) {
            started = true;
        }
    }

    private void triggerComplete() {
        if (tryWithRetry("jisComplete", () -> externalApi.technicianComplete(caseId, buildAutoActionRequest(), esbToken))) {
            completed = true;
        }
    }

    private boolean tryWithRetry(String name, Runnable action) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                action.run();
                log.info("[auto] {} 成功 caseId={} attempt={}", name, caseId, attempt);
                return true;
            } catch (RuntimeException e) {
                log.warn("[auto] {} 失败 caseId={} attempt={}: {}", name, caseId, attempt, e.getMessage());
            }
        }
        log.error("[auto] {} 重试后仍失败 caseId={}", name, caseId);
        return false;
    }

    private TechnicianActionRequest buildAutoActionRequest() {
        TechnicianActionRequest r = new TechnicianActionRequest();
        r.setTaskId(workId);
        r.setHandleUserId(jisId);
        r.setHandleUserName(jisName);
        if (companyId != null) {
            r.setHandleOrgId(String.valueOf(companyId));
            r.setCaseFromOrgId(companyId);
        }
        if (appVersion != null && !appVersion.isEmpty()) {
            r.setAppVersion(appVersion);
        }
        int idx = Math.max(0, cursor.get() - 1);
        if (!points.isEmpty() && idx < points.size()) {
            RoutePoint p = points.get(idx);
            try {
                r.setRescueRealAddressLon(Double.parseDouble(p.getLon()));
                r.setRescueRealAddressLat(Double.parseDouble(p.getLat()));
            } catch (NumberFormatException ignored) {}
        }
        return r;
    }

    private void cancelFuture() {
        if (reportFuture != null && !reportFuture.isDone()) {
            reportFuture.cancel(false);
        }
    }
}
