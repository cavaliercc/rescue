package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderResumeTest {

    private static final String CASE = "2611300000007";

    private ExternalOrderController orders;
    private TaskService tasks;
    private OrderSimulation sim;
    private OrderResume resume;

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        tasks = mock(TaskService.class);
        sim = mock(OrderSimulation.class);
        resume = new OrderResume(orders, tasks, sim);
        when(sim.techOf("hu")).thenReturn(new OrderSimulation.Tech("hu", "101", "胡伟", "old"));
        when(sim.techOf("chen")).thenReturn(new OrderSimulation.Tech("chen", "102", "陈", "old"));
        when(sim.login("hu")).thenReturn(new OrderSimulation.Tech("hu", "101", "胡伟", "fresh"));
        order(25, "救援中");
        when(tasks.latestFlow(CASE)).thenReturn(snap("completed", "101", true, true, false, "arrived"));
        when(tasks.activeTaskIds(isNull(), any())).thenReturn(List.of());
        TaskService.TaskStatus st = new TaskService.TaskStatus();
        st.setTaskId("TASK_7");
        when(tasks.continueFlow(eq("TASK_7"), any(), eq("fresh"))).thenReturn(st);
    }

    private void order(int status, String name) {
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(Map.of("caseId", CASE, "caseStatus", status, "caseStatusName", name)));
    }

    private static TaskService.FlowSnapshot snap(String state, String jisId, boolean signed, boolean arrived, boolean started,
                                                 String stopAfter) {
        return new TaskService.FlowSnapshot("TASK_7", CASE, "W7", jisId, "胡伟", state, "APP", true, true,
                signed, arrived, started, false, stopAfter, 3, 12, 30);
    }

    @Test
    void picksUpAnOrderStoppedAtArrivalAndRunsItToTheEnd() {
        OrderResume.Plan plan = resume.plan(CASE, null);

        assertEquals("hu", plan.techKey());
        assertTrue(plan.summary().contains("停在「已到达」"), plan.summary());
        assertTrue(plan.summary().contains("接着走：开始 → 完成，走完全程"), plan.summary());
        assertTrue(plan.summary().contains("剩余 9 个上报点"), plan.summary());

        Map<String, Object> out = resume.run(plan);

        verify(tasks).continueFlow("TASK_7", null, "fresh");
        assertEquals("TASK_7", out.get("taskId"));
        assertTrue(String.valueOf(out.get("done")).contains("从「已到达」接着走到「已完成」"));
    }

    @Test
    void canStopAgainAtALaterStep() {
        OrderResume.Plan plan = resume.plan(CASE, "started");
        assertTrue(plan.summary().contains("接着走：开始，走到「开始救援」再停"), plan.summary());
        assertTrue(plan.summary().contains("接不了别的单"));
        assertThrows(IllegalArgumentException.class, () -> resume.plan(CASE, "signed"), "已经到达，不能退回签收");
        assertThrows(IllegalArgumentException.class, () -> resume.plan(CASE, "dispatched"));
    }

    @Test
    void refusesWhatCannotBeResumed() {
        order(36, "已完成");
        assertThrows(IllegalStateException.class, () -> resume.plan(CASE, null));
        order(25, "救援中");

        when(tasks.latestFlow(CASE)).thenReturn(null);
        assertTrue(assertThrows(IllegalStateException.class, () -> resume.plan(CASE, null)).getMessage().contains("没有订单"));

        when(tasks.latestFlow(CASE)).thenReturn(snap("running", "101", true, false, false, null));
        assertThrows(IllegalStateException.class, () -> resume.plan(CASE, null), "还在跑");

        // 没有 App 账号的技师：客服代点，照样能续跑
        when(tasks.latestFlow(CASE)).thenReturn(snap("completed", "999", true, true, false, "arrived"));
        OrderResume.Plan kefu = resume.plan(CASE, null);
        assertEquals("999", kefu.techKey());
        assertTrue(kefu.summary().contains("客服账号代点"), kefu.summary());

        when(tasks.latestFlow(CASE)).thenReturn(snap("completed", "101", true, true, false, "arrived"));
        when(tasks.activeTaskIds(isNull(), eq("101"))).thenReturn(List.of("TASK_other"));
        assertTrue(assertThrows(IllegalStateException.class, () -> resume.plan(CASE, null)).getMessage().contains("TASK_other"));
        verify(tasks, never()).continueFlow(any(), any(), any());
    }

    @Test
    void theRunChecksAgainBeforeTouchingAnything() {
        OrderResume.Plan plan = resume.plan(CASE, null);
        order(40, "已取消"); // 确认前订单被取消了
        assertThrows(IllegalStateException.class, () -> resume.run(plan));
        verify(sim, never()).login(any());
        verify(tasks, never()).continueFlow(any(), any(), any());
    }
}
