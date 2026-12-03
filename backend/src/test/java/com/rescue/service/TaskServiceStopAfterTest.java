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
    private RescueTaskMapper mapper;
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
        mapper = mock(RescueTaskMapper.class);
        service = new TaskService(api, mock(H5RescueApiService.class), mock(CaseFileService.class),
                mock(ReportSceneService.class), mock(ReportSimulationService.class), mapper,
                scheduler, new ObjectMapper().findAndRegisterModules(), mock(JdbcTemplate.class));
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
    void aTechnicianWithoutAnAppAccountIsWalkedThroughByCustomerService() {
        KefuIntervene kefu = mock(KefuIntervene.class);
        service.setKefu(kefu);
        TaskStartRequest req = new TaskStartRequest();
        req.setCaseId("2612020000001");
        req.setWorkId("W2");
        req.setInterval(30);
        req.setSpeed(60.0);
        req.setJisId("555");
        req.setJisName("技师王");
        req.setChannel(TaskService.CHANNEL_KEFU);
        req.setAutoTechnicianFlow(true);
        req.setUploadPhotos(false);
        List<TaskService.RoutePoint> pts = new ArrayList<>();
        for (int i = 0; i < 4; i++) pts.add(new TaskService.RoutePoint("118.70" + i, "32.00"));
        String id = service.start(req, pts).getTaskId();

        runAllTicks();

        TaskService.TaskStatus st = service.getStatus(id);
        assertTrue(st.isCompleted());
        assertEquals(TaskService.CHANNEL_KEFU, st.getChannel());
        org.mockito.InOrder seq = org.mockito.Mockito.inOrder(kefu);
        for (String step : List.of("jisSign", "jisArrive", "jisStart", "jisComplete")) {
            seq.verify(kefu).step(org.mockito.ArgumentMatchers.eq(step), org.mockito.ArgumentMatchers.eq("2612020000001"), org.mockito.ArgumentMatchers.eq("W2"), org.mockito.ArgumentMatchers.any());
        }
        verify(api, never()).technicianSign(anyString(), any(), any());
        verify(api, never()).technicianComplete(anyString(), any(), any());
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
    void resumingAStoppedTaskContinuesFromTheNextStepWithAFreshToken() {
        String id = start("arrived", 8);
        runAllTicks();
        assertTrue(service.getStatus(id).isArrived());

        TaskService.FlowSnapshot snap = service.latestFlowFromMemoryForTest(id);
        assertEquals(2, snap.step());
        assertEquals(2, snap.reported());

        TaskService.TaskStatus st = service.continueFlow(id, null, "tok-fresh");
        assertEquals(TaskService.TaskState.running, st.getState());
        // 库里的停止点也要清掉，否则重启恢复后又在「到达」收尾
        verify(mapper).update(org.mockito.ArgumentMatchers.isNull(), any());
        runAllTicks();

        st = service.getStatus(id);
        assertTrue(st.isStarted());
        assertTrue(st.isCompleted());
        assertEquals(TaskService.TaskState.completed, st.getState());
        assertEquals(null, st.getStopAfter());
        verify(api, times(1)).technicianSign(anyString(), any(), anyString());
        verify(api, times(1)).technicianArrive(anyString(), any(), anyString());
        verify(api).technicianStart(anyString(), any(), org.mockito.ArgumentMatchers.eq("tok-fresh"));
        verify(api).technicianComplete(anyString(), any(), org.mockito.ArgumentMatchers.eq("tok-fresh"));
        verify(api, times(8)).reportLocation(anyDouble(), anyDouble(), anyString(), any());
    }

    @Test
    void aRouteAlreadyUsedUpStillAdvancesOneStepPerTick() {
        String id = start("started", 1); // 1 个点：第一拍就 100%，到达 + 开始后停下，路线已用完
        runAllTicks();
        assertTrue(service.getStatus(id).isStarted());
        assertEquals(1, service.latestFlowFromMemoryForTest(id).reported());

        service.continueFlow(id, null, "tok2");
        runAllTicks();

        assertTrue(service.getStatus(id).isCompleted());
    }

    @Test
    void cannotResumeARunningTaskOrStopBeforeTheCurrentStep() {
        String id = start("arrived", 8);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> service.continueFlow(id, null, "t"),
                "还在跑");
        runAllTicks();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> service.continueFlow(id, "signed", "t"),
                "已经到达了，不能停在签收");
    }

    @Test
    void aStageHookRunsOnceWhenThatStepSucceedsAndRightAwayIfItAlreadyHas() throws Exception {
        String id = start(null, 8);
        java.util.List<String> fired = new java.util.concurrent.CopyOnWriteArrayList<>();
        service.registerHookHandler(new StageHookHandler() {
            public String kind() { return "t"; }
            public String run(String payload) { fired.add(payload); return "signed".equals(payload) ? "ok-signed" : "已提交"; }
        });
        service.onStage(id, "signed", "t", "signed"); // 签收在 start() 里已经做完
        service.onStage(id, "arrived", "t", "arrived");
        assertTrue(service.getStatus(id).getStageNote() != null);

        runAllTicks();
        for (int i = 0; i < 50 && fired.size() < 2; i++) Thread.sleep(20);

        assertEquals(java.util.List.of("signed", "arrived"), fired, "每个钩子只跑一次");
        for (int i = 0; i < 50 && !String.valueOf(service.getStatus(id).getStageNote()).contains("已提交"); i++) Thread.sleep(20);
        assertEquals("到达后：已提交", service.getStatus(id).getStageNote());
    }

    @Test
    void aHookSavedBeforeARestartStillFiresAtItsStep() throws Exception {
        StageHookStore store = new StageHookStore.Memory();
        service.setHookStore(store);
        java.util.List<String> fired = new java.util.concurrent.CopyOnWriteArrayList<>();
        service.registerHookHandler(new StageHookHandler() {
            public String kind() { return "report"; }
            public String run(String payload) { fired.add(payload); return "已提交"; }
        });
        String id = start(null, 8);
        store.add(id, "started", "report", "P", "等走到「开始」"); // 好比重启前存进库里的

        runAllTicks();
        for (int i = 0; i < 50 && fired.isEmpty(); i++) Thread.sleep(20);
        assertEquals(java.util.List.of("P"), fired);
        for (int i = 0; i < 50 && !"开始后：已提交".equals(store.latestNote(id)); i++) Thread.sleep(20);
        assertEquals("开始后：已提交", store.latestNote(id));
    }

    @Test
    void routeLengthIsTheSumOfItsLegs() {
        double km = TaskService.routeKm(List.of(new TaskService.RoutePoint("118.70", "32.00"),
                new TaskService.RoutePoint("118.70", "32.01"), new TaskService.RoutePoint("x", "y")));
        assertTrue(Math.abs(km - 1.112) < 0.01, "0.01° 纬度约 1.11 km：" + km);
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
