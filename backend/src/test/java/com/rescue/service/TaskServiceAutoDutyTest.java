package com.rescue.service;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.entity.RescueTask;
import com.rescue.mapper.RescueTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.*;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 模拟时自动上班、结束恢复：最要紧的是不把技师留在「接单中」（平台会派真实订单给他） */
class TaskServiceAutoDutyTest {

    private ExternalRescueApiService api;
    private RescueTaskMapper mapper;
    private VehicleDuty duty;
    private TaskService service;
    private final Deque<Runnable> ticks = new ArrayDeque<>();
    /** 假平台：技师现在上没上班 */
    private boolean onDuty;

    private static VehicleDuty.Vehicle vehicle(boolean on) {
        return new VehicleDuty.Vehicle("879", "苏A88888", "101", "胡伟", 1057, "123", on ? "接单中" : "未上班", on ? 1 : 0);
    }

    @BeforeEach
    void setUp() {
        api = mock(ExternalRescueApiService.class);
        mapper = mock(RescueTaskMapper.class);
        duty = mock(VehicleDuty.class);
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        when(scheduler.schedule(any(Runnable.class), any(Date.class))).thenAnswer(inv -> {
            ticks.add(inv.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        when(duty.find("879", "101")).thenAnswer(inv -> vehicle(onDuty));
        when(api.reportVehPosition(any(), anyDouble(), anyDouble(), any(), any())).thenAnswer(inv -> {
            onDuty = true;
            return Map.of("retCode", 1);
        });
        when(api.clockOff(any(), anyDouble(), anyDouble(), any(), any())).thenAnswer(inv -> {
            onDuty = false;
            return Map.of("retCode", 1);
        });
        service = new TaskService(api, mock(H5RescueApiService.class), mock(CaseFileService.class),
                mock(ReportSceneService.class), mock(ReportSimulationService.class), mapper,
                scheduler, JsonMapper.builderWithJackson2Defaults().build(), mock(JdbcTemplate.class));
        service.setVehicleDuty(duty);
        service.setVehPositionPool(Runnable::run);
        service.setClockOffRetryMs(0, 0);
    }

    private String start(String caseId, boolean autoFlow) throws InterruptedException {
        TaskStartRequest req = new TaskStartRequest();
        req.setCaseId(caseId);
        req.setWorkId("W" + caseId);
        req.setVehId("879");
        req.setInterval(10);
        req.setSpeed(60.0);
        req.setJisId("101");
        req.setJisName("胡伟");
        req.setEsbToken("tok");
        req.setAutoTechnicianFlow(autoFlow);
        List<TaskService.RoutePoint> pts = new ArrayList<>();
        for (int i = 0; i < 4; i++) pts.add(new TaskService.RoutePoint("118.70" + i, "32.00"));
        Thread.sleep(2); // taskId 用毫秒时间戳
        return service.start(req, pts).getTaskId();
    }

    private void run(int n) {
        for (; n > 0 && !ticks.isEmpty(); n--) ticks.poll().run();
    }

    @Test
    void offDutyTechnicianIsClockedInForTheRunAndBackOffAfterwards() throws Exception {
        String id = start("C1", true);
        run(1);
        assertTrue(onDuty);
        assertTrue(service.getStatus(id).getVehPositionNote().contains("已自动上班"));
        run(60);

        assertTrue(service.getStatus(id).isCompleted());
        assertFalse(onDuty);
        InOrder seq = inOrder(mapper, api);
        seq.verify(mapper).update(isNull(), any()); // 先记下要恢复，再上班
        seq.verify(api).reportVehPosition(eq(vehicle(true)), anyDouble(), anyDouble(), any(), eq("tok"));
        verify(api, times(4)).reportVehPosition(any(), anyDouble(), anyDouble(), any(), any());
        verify(api, times(1)).clockOff(any(), anyDouble(), anyDouble(), any(), eq("tok"));
        assertEquals("胡伟 已恢复成未上班", service.getStatus(id).getVehPositionNote());
    }

    @Test
    void technicianAlreadyOnDutyIsLeftOnDuty() throws Exception {
        onDuty = true;
        start("C1", true);
        run(60);
        assertTrue(onDuty);
        verify(api, never()).clockOff(any(), anyDouble(), anyDouble(), any(), any());
    }

    @Test
    void manualRunsAndTheSwitchOffNeverClockAnyoneIn() throws Exception {
        start("C1", false);
        run(60);
        service.setAutoOnDuty(false);
        start("C2", true);
        run(60);
        assertFalse(onDuty);
        verify(api, never()).reportVehPosition(any(), anyDouble(), anyDouble(), any(), any());
        verify(api, times(8)).reportVehPoint(eq("879"), anyDouble(), anyDouble(), any());
    }

    @Test
    void stoppingOrPausingClocksOffAndResumingClocksInAgain() throws Exception {
        String id = start("C1", true);
        run(1);
        service.pause(id);
        assertFalse(onDuty);
        ticks.clear();

        service.resume(id);
        run(1);
        // 刚下过班，查到的状态要等一会儿才作数；这里查到的是未上班，直接重新上班
        assertTrue(onDuty);
        service.stop(id);
        assertFalse(onDuty);
    }

    /** 中途有人让他下班：不再替他上班 */
    @Test
    void clockingOffByHandDuringTheRunIsRespected() throws Exception {
        start("C1", true);
        run(1);
        onDuty = false;
        run(60);
        assertFalse(onDuty);
        verify(api, times(1)).reportVehPosition(any(), anyDouble(), anyDouble(), any(), any());
    }

    @Test
    void anotherOrderOfTheSameTechnicianTakesOverTheClockOff() throws Exception {
        String a = start("C1", true);
        run(1);
        String b = start("C2", true);
        service.stop(a);
        assertTrue(onDuty, "还有 C2 在跑");
        verify(api, never()).clockOff(any(), anyDouble(), anyDouble(), any(), any());
        service.stop(b);
        assertFalse(onDuty);
    }

    /** 下班后平台 / 缓存还会短暂显示「接单中」：下一单不能把它当成技师自己上的班，否则跑完没人让他下班 */
    @Test
    void staleOnDutyStateRightAfterClockingOffIsNotTrusted() throws Exception {
        start("C1", true);
        run(60);
        assertFalse(onDuty);
        reset(duty);
        when(duty.find("879", "101")).thenReturn(vehicle(true));
        start("C2", true);
        run(60);
        verify(api, times(2)).clockOff(any(), anyDouble(), anyDouble(), any(), any());
        assertFalse(onDuty);
    }

    @Test
    void aPositionArrivingAfterTheEndDoesNotClockHimInAgain() throws Exception {
        String id = start("C1", true);
        run(1);
        Deque<Runnable> late = new ArrayDeque<>();
        service.setVehPositionPool(late::add);
        run(1);                                  // 这一拍的位置还压在线程池里
        Runnable position = late.poll();
        service.setVehPositionPool(Runnable::run);
        service.stop(id);
        assertFalse(onDuty);
        position.run();
        assertFalse(onDuty);
    }

    @Test
    void failedClockOffIsRetriedThenReported() throws Exception {
        String id = start("C1", true);
        run(1);
        when(api.clockOff(any(), anyDouble(), anyDouble(), any(), any()))
                .thenThrow(new RuntimeException("超时")).thenAnswer(inv -> {
                    onDuty = false;
                    return Map.of();
                });
        service.stop(id);
        assertFalse(onDuty);

        reset(api);
        ticks.clear();
        String id2 = start("C2", true);
        run(1);
        when(api.clockOff(any(), anyDouble(), anyDouble(), any(), any())).thenThrow(new RuntimeException("平台挂了"));
        service.stop(id2);
        verify(api, times(3)).clockOff(any(), anyDouble(), anyDouble(), any(), any());
        assertTrue(service.getStatus(id2).getVehPositionNote().contains("请手动下班"));
    }

    @Test
    void restartFinishesAClockOffThatNeverHappened() {
        RescueTask e = new RescueTask();
        e.setTaskId("T1");
        e.setCaseId("C1");
        e.setJisId("101");
        e.setJisName("胡伟");
        e.setVehId("879");
        e.setChannel("APP");
        e.setAutoTechnicianFlow(true);
        e.setDutyRestore(true);
        e.setStatus("completed");
        e.setEsbToken("tok");
        e.setCurrentPointIndex(1);
        e.setRoutePointsJson("[{\"lon\":\"118.700\",\"lat\":\"32.00\"}]");
        when(mapper.selectList(any())).thenReturn(List.of(e));
        onDuty = true;

        service.finishPendingClockOffs();

        assertFalse(onDuty);
        assertEquals(false, e.getDutyRestore());
    }
}
