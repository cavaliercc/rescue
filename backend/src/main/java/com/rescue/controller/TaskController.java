package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.service.TaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/task")
@RequiredArgsConstructor
public class TaskController {

    private final TaskService taskService;

    @PostMapping("/start")
    public ApiResponse<TaskService.StartResult> start(@RequestBody Map<String, Object> body) {
        TaskStartRequest req = new TaskStartRequest();
        req.setCaseId((String) body.get("caseId"));
        req.setWorkId((String) body.get("workId"));
        req.setSpeed(body.get("speed") instanceof Number n ? n.doubleValue() : 60.0);
        req.setInterval(body.get("interval") instanceof Number n ? n.intValue() : 30);
        req.setJisId((String) body.get("jisId"));
        req.setJisName((String) body.get("jisName"));
        req.setVehId((String) body.get("vehId"));
        req.setVehNo((String) body.get("vehNo"));
        req.setCompanyName((String) body.get("companyName"));
        req.setCompanyId(body.get("companyId") instanceof Number n ? n.intValue() : null);
        req.setAppVersion((String) body.get("appVersion"));
        req.setEsbToken((String) body.get("esbToken"));
        req.setChannel((String) body.get("channel"));
        req.setH5Id((String) body.get("h5Id"));
        req.setJisPhone((String) body.get("jisPhone"));
        req.setVerifyCode((String) body.get("verifyCode"));
        req.setSno((String) body.get("sno"));
        req.setAutoTechnicianFlow(body.get("autoTechnicianFlow") instanceof Boolean b ? b : Boolean.FALSE);
        req.setUploadPhotos(body.get("uploadPhotos") instanceof Boolean up ? up : Boolean.FALSE);
        req.setStopAfter(body.get("stopAfter") instanceof String sa ? sa : null);
        req.setLinkGroup(body.get("linkGroup") instanceof String lg && !lg.isBlank() ? lg.trim() : null);
        req.setRescueType(body.get("rescueType") instanceof Number n ? n.intValue() : null);
        req.setRescueCategoryName((String) body.get("rescueCategoryName"));
        req.setReportEnabled(body.get("reportEnabled") instanceof Boolean b ? b : Boolean.FALSE);
        req.setReportSceneId(body.get("reportSceneId") instanceof Number n ? n.longValue() : null);
        req.setReportCategoryId(body.get("reportCategoryId") instanceof Number n ? n.longValue() : null);
        req.setReportRandom(body.get("reportRandom") instanceof Boolean b ? b : Boolean.FALSE);
        req.setReportTrigger((String) body.get("reportTrigger"));
        req.setReportRemark((String) body.get("reportRemark"));
        req.setReportInputValue((String) body.get("reportInputValue"));
        req.setReportSubType(body.get("reportSubType") instanceof Number n ? n.intValue() : null);
        req.setReportMile(body.get("reportMile") instanceof Number n ? n.doubleValue() : null);
        req.setReportSyncPlatform(body.get("reportSyncPlatform") instanceof Boolean b ? b : Boolean.FALSE);

        @SuppressWarnings("unchecked")
        List<Map<String, String>> rawPoints = (List<Map<String, String>>) body.get("routePoints");

        List<TaskService.RoutePoint> points = new ArrayList<>();
        if (rawPoints != null) {
            for (Map<String, String> p : rawPoints) {
                points.add(new TaskService.RoutePoint(p.get("lon"), p.get("lat")));
            }
        }

        TaskService.StartResult result = taskService.start(req, points);
        return ApiResponse.ok(result);
    }

    @PostMapping("/pause")
    public ApiResponse<Void> pause(@RequestParam String taskId) {
        taskService.pause(taskId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/resume")
    public ApiResponse<Void> resume(@RequestParam String taskId) {
        taskService.resume(taskId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/stop")
    public ApiResponse<Void> stop(@RequestParam String taskId) {
        taskService.stop(taskId);
        return ApiResponse.ok(null);
    }

    @GetMapping("/status")
    public ApiResponse<TaskService.TaskStatus> status(@RequestParam String taskId) {
        return ApiResponse.ok(taskService.getStatus(taskId));
    }
    
    @GetMapping("/status/all")
    public ApiResponse<List<TaskService.TaskStatus>> statusAll() {
        return ApiResponse.ok(taskService.getAllStatus());
    }

    @GetMapping("/logs")
    public ApiResponse<Map<String, Object>> logs(
            @RequestParam String taskId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(taskService.getLogs(taskId, page, limit));
    }
}
