package com.rescue.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.mapper.RescueTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 自动技师流程的停止点：走到那一步就结束模拟，后面的 jis* 一个都不点 */
class TaskServiceStopAfterTest {

    private ExternalRescueApiService api;
    private TaskService service;
    /** 调度器收到的每一拍，测试里手动一拍一拍地跑 */
    private final Deque<Runnable> ticks = new ArrayDeque<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        api = mock(ExternalRescueApiService.class);
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        when(scheduler.schedule(any(Runnable.class), any(Date.class))).thenAnswer(inv -> {
            ticks.add(inv.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        when(api.reportLocation(anyDouble(), anyDouble(), anyString(), any())).thenReturn(Map.of("code", 200));
        service = new TaskService(api, mock(H5RescueApiService.class), mock(CaseFileService.class),
                mock(ReportSceneService.class), mock(ReportSimulationService.class), mock(RescueTaskMapper.class),
                scheduler, new ObjectMapper(), mock(JdbcTemplate.class));
    }

    private String start(String stopAfter, int points) {
        TaskStartRequest req = new TaskStartRequest();
        req.setCaseId("2611300000001");
        req.setWorkId("W1");
        req.setInterval(30);
        req.setSpeed(60.0);
        req.setJisId("101");
        req.setJisName("胡伟");
        req.setEsbToken("tok");
        req.setAutoTechnicianFlow(true);
        req.setUploadPhotos(false);
        req.setStopAfter(stopAfter);
        List<TaskService.RoutePoint> pts = new ArrayList<>();
        for (int i = 0; i < points; i++) pts.add(new TaskService.RoutePoint("118.70" + i, "32.00"));
        return service.start(req, pts).getTaskId();
    }

    private int runAllTicks() {
        int n = 0;
        while (!ticks.isEmpty() && n < 50) {
            ticks.poll().run();
            n++;
        }
        return n;
    }

    @Test
    void stopsRightAfterArrivingWithoutStartingOrCompleting() {
        String id = start("arrived", 8);

        int ran = runAllTicks();

        TaskService.TaskStatus st = service.getStatus(id);
        assertEquals(TaskService.TaskState.completed, st.getState());
        assertTrue(st.isSigned());
        assertTrue(st.isArrived());
        assertFalse(st.isStarted());
        assertFalse(st.isCompleted());
        assertEquals("arrived", st.getStopAfter());
        assertEquals(2, ran, "到达在 25%（8 点里的第 2 点），到了就不再上报");
        verify(api, times(1)).technicianArrive(anyString(), any(), anyString());
        verify(api, never()).technicianStart(anyString(), any(), anyString());
        verify(api, never()).technicianComplete(anyString(), any(), anyString());
    }

    @Test
    void stoppingAfterStartSkipsOnlyTheCompletion() {
        String id = start("started", 8);

        runAllTicks();

        TaskService.TaskStatus st = service.getStatus(id);
        assertTrue(st.isStarted());
        assertFalse(st.isCompleted());
        verify(api, never()).technicianComplete(anyString(), any(), anyString());
        verify(api, times(4)).reportLocation(anyDouble(), anyDouble(), anyString(), any());
    }

    @Test
    void withoutAStopPointTheWholeFlowRuns() {
        String id = start(null, 4);

        runAllTicks();

        TaskService.TaskStatus st = service.getStatus(id);
        assertTrue(st.isCompleted());
        assertEquals(null, st.getStopAfter());
        assertEquals(TaskService.TaskState.completed, st.getState());
    }

    @Test
    void unknownStopValuesMeanRunToTheEnd() {
        assertEquals(null, TaskService.normalizeStopAfter("completed"));
        assertEquals(null, TaskService.normalizeStopAfter("乱写"));
        assertEquals("arrived", TaskService.normalizeStopAfter(" Arrived "));
        assertEquals(4, TaskService.stepIndex(null));
        assertEquals(2, TaskService.stepIndex("arrived"));
    }
}
