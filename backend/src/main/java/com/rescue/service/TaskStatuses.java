package com.rescue.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.entity.RescueTask;
import com.rescue.service.TaskService.RoutePoint;
import com.rescue.service.TaskService.TaskState;
import com.rescue.service.TaskService.TaskStatus;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 拼页面和 AI助手看的任务状态：内存里有任务就按内存的，没有就按库里那一行 */
@RequiredArgsConstructor
class TaskStatuses {

    private final ReportSimulationService reportSimulationService;
    private final ObjectMapper objectMapper;

    TaskStatus fromCtx(TaskContext ctx) {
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
    
    TaskStatus fromDb(RescueTask entity) {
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
}
