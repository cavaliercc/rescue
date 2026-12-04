package com.rescue.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.mapper.RescueTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 照片节奏与技师 App 一致：第 1 步在到达点传完才「到达」，第 2 步到达后传，第 3 步开始后传，
 * 第 4 步起在路线终点传完才「完成」。
 */
class TaskServicePhotoStageTest {

    private ExternalRescueApiService api;
    private CaseFileService files;
    private TaskService service;
    private final Deque<Runnable> ticks = new ArrayDeque<>();
    /** 每次发起分步上传时：步骤范围 + 当时已上报到第几个点 */
    private final List<String> uploads = new ArrayList<>();
    private String taskId;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        api = mock(ExternalRescueApiService.class);
        files = mock(CaseFileService.class);
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        when(scheduler.schedule(any(Runnable.class), any(Date.class))).thenAnswer(inv -> {
            ticks.add(inv.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        when(api.reportLocation(anyDouble(), anyDouble(), anyString(), any())).thenReturn(Map.of("code", 200));
        when(files.uploadStepPhotosAsync(any(), any(), any())).thenAnswer(inv -> {
            CaseFileService.StepUpload req = inv.getArgument(0);
            uploads.add(req.minStep() + "-" + req.maxStep() + "@" + service.getStatus(taskId).getReportedCount());
            return CompletableFuture.completedFuture(null);
        });
        service = new TaskService(api, mock(H5RescueApiService.class), files,
                mock(ReportSceneService.class), mock(ReportSimulationService.class), mock(RescueTaskMapper.class),
                scheduler, new ObjectMapper().findAndRegisterModules(), mock(JdbcTemplate.class));
    }

    private void start(String stopAfter, boolean uploadPhotos) {
        TaskStartRequest req = new TaskStartRequest();
        req.setCaseId("2612042700010");
        req.setWorkId("W1");
        req.setInterval(30);
        req.setSpeed(60.0);
        req.setJisId("101");
        req.setJisName("陈");
        req.setEsbToken("tok");
        req.setAutoTechnicianFlow(true);
        req.setUploadPhotos(uploadPhotos);
        req.setStopAfter(stopAfter);
        List<TaskService.RoutePoint> pts = new ArrayList<>();
        for (int i = 0; i < 8; i++) pts.add(new TaskService.RoutePoint("118.70" + i, "32.00"));
        taskId = service.start(req, pts).getTaskId();
    }

    private void runAllTicks() {
        for (int n = 0; !ticks.isEmpty() && n < 60; n++) ticks.poll().run();
    }

    @Test
    void photosFollowTheAppSteps() {
        start(null, true);
        runAllTicks();

        assertTrue(service.getStatus(taskId).isCompleted());
        // 8 个点：25% = 第 2 个点到达，50% = 第 4 个点开始，100% = 第 8 个点完成；签收时不传照片
        assertEquals(List.of("1-1@2", "2-2@2", "3-3@4", "4-" + Integer.MAX_VALUE + "@8"), uploads);

        InOrder seq = inOrder(api, files);
        seq.verify(api).technicianSign(anyString(), any(), any());
        seq.verify(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 1), any(), any());
        seq.verify(api).technicianArrive(anyString(), any(), any());
        seq.verify(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 2), any(), any());
        seq.verify(api).technicianStart(anyString(), any(), any());
        seq.verify(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 3 && r.maxStep() == 3), any(), any());
        seq.verify(files).uploadStepPhotosAsync(argThat(r -> r != null && r.minStep() == 4), any(), any());
        seq.verify(api).technicianComplete(anyString(), any(), any());
    }

    @Test
    void eachStageUploadsOnlyOnce() {
        start(null, true);
        runAllTicks();
        verify(files, times(4)).uploadStepPhotosAsync(any(), any(), any());
    }

    @Test
    void stopAfterStartedNeverUploadsFinishPhotos() {
        start("started", true);
        runAllTicks();
        assertEquals(3, uploads.size());
        verify(api, never()).technicianComplete(anyString(), any(), any());
    }
}
