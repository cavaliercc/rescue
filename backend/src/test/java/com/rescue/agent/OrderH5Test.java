package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.PreDispatchController;
import com.rescue.dto.ApiResponse;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.service.AmapService;
import com.rescue.service.H5RescueApiService;
import com.rescue.service.RescueCaseService;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderH5Test {

    private static final String CASE = "2612030000001";

    private ExternalOrderController orders;
    private ExternalAuthController auth;
    private RescueCaseService cases;
    private H5RescueApiService h5Api;
    private TaskService tasks;
    private AmapService amap;
    private OrderSimulation sim;
    private OrderH5 h5;

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        auth = mock(ExternalAuthController.class);
        cases = mock(RescueCaseService.class);
        h5Api = mock(H5RescueApiService.class);
        tasks = mock(TaskService.class);
        amap = mock(AmapService.class);
        sim = new OrderSimulation(orders, auth, mock(PreDispatchController.class), cases, tasks, amap, 1057, "", "");
        sim.taskWaitMs = 0;
        h5 = new OrderH5(auth, h5Api, sim, 1057);

        when(auth.getCachedToken()).thenReturn("operator-token");
        when(tasks.activeTaskIds(anyString(), any())).thenReturn(List.of());
        when(amap.configured()).thenReturn(true);
        when(h5Api.genH5Link(anyInt(), anyString(), anyInt(), anyInt(), any())).thenReturn("H5ID");
        when(h5Api.sendVerifyCode(anyString())).thenReturn("SNO1");
        when(amap.pickDestination(any(), anyDoubleValue())).thenReturn(
                new AmapService.Destination(new AmapService.Point("118.800000", "32.000000"), 9.4, "随机终点路", "320100"));
        when(amap.planDriving(any(), any())).thenReturn(new AmapService.Route(List.of(
                new AmapService.Point("118.700000", "32.000000"),
                new AmapService.Point("118.800000", "32.000000")), 9400, 900));
        TaskService.StartResult started = new TaskService.StartResult();
        started.setTaskId("TASK_H5");
        when(tasks.start(any(), anyList())).thenReturn(started);
    }

    private static double anyDoubleValue() {
        return org.mockito.ArgumentMatchers.anyDouble();
    }

    private void order(int status, Integer toOrg) {
        Map<String, Object> o = new HashMap<>();
        o.put("caseId", CASE);
        o.put("caseStatus", status);
        o.put("caseStatusName", "状态" + status);
        o.put("rescueCategory", "3");
        o.put("rescueCategoryName", "搭电");
        o.put("rescueType", 1);
        o.put("caseFromOrgId", 1069);
        if (toOrg != null) o.put("caseToOrgId", toOrg);
        o.put("rescueAddress", "南京某路");
        o.put("rescueLon", "118.700000");
        o.put("rescueLat", "32.000000");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
    }

    private void rescueTask(String id) {
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", id))));
    }

    private void signed(boolean ok, String error) {
        TaskService.TaskStatus st = new TaskService.TaskStatus();
        st.setSigned(ok);
        st.setFlowError(error);
        when(tasks.getStatus("TASK_H5")).thenReturn(st);
    }

    @Test
    @SuppressWarnings("unchecked")
    void prepareAnUnassignedOrderAssignsDispatchesOfflineLinksAndSendsTheCode() {
        order(0, null);
        rescueTask("W1");
        OrderH5.PreparePlan plan = h5.planPrepare(CASE, null, null, null);
        assertTrue(plan.needAssign());
        assertNull(plan.existingTaskId());
        assertTrue(plan.summary().contains("189****9138"), plan.summary());

        Map<String, Object> out = h5.runPrepare(plan);
        verify(cases).agentAssign(CASE, 1057, "operator-token");
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(h5Api).offlineDispatch(body.capture(), eq(false), isNull());
        assertEquals("3", body.getValue().get("executeFlag"));
        assertEquals("3", body.getValue().get("realRescueCategory"), "必须传订单原救援项目");
        assertEquals("18912979138", body.getValue().get("dispatchJisPhone"));
        assertFalse(body.getValue().containsKey("taskId"));
        verify(h5Api).genH5Link(1, CASE, 1069, 1057, null);
        verify(h5Api).sendVerifyCode("18912979138");
        assertEquals("H5ID", out.get("h5Id"));
        assertEquals("W1", out.get("workId"));
        assertEquals("verifyCode", out.get("waitingFor"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDispatchedOrderIsRedispatchedOfflineWithItsTask() {
        order(22, 1057);
        rescueTask("W9");
        OrderH5.PreparePlan plan = h5.planPrepare(CASE, "13800000000", "老王", null);
        assertFalse(plan.needAssign());
        assertEquals("W9", plan.existingTaskId());
        h5.runPrepare(plan);
        verify(cases, never()).agentAssign(anyString(), any(), any());
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(h5Api).offlineDispatch(body.capture(), eq(true), isNull());
        assertEquals("W9", body.getValue().get("taskId"));
        assertEquals("老王", body.getValue().get("dispatchJisName"));
        verify(h5Api).sendVerifyCode("13800000000");
    }

    @Test
    void prepareRefusesFinishedOrdersOtherCompaniesAndBadPhones() {
        order(36, 1057);
        assertThrows(IllegalStateException.class, () -> h5.planPrepare(CASE, null, null, null));
        order(22, 1030);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> h5.planPrepare(CASE, null, null, null));
        assertTrue(e.getMessage().contains("改派不了"), e.getMessage());
        order(0, null);
        assertThrows(IllegalArgumentException.class, () -> h5.planPrepare(CASE, "12345", null, null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anOrderSignedByAnotherCompanyIsRetractedThenAssignedLikeSimulateOrder() {
        OrderClosing closing = mock(OrderClosing.class);
        sim.setClosing(closing);
        order(22, 1030);
        ((Map<String, Object>) orders.queryOrder(CASE).getData()).put("caseToOrgName", "三盟");
        rescueTask("W_OTHER");
        OrderH5.PreparePlan plan = h5.planPrepare(CASE, null, null, null);
        assertTrue(plan.needAssign());
        assertNull(plan.existingTaskId(), "别家的任务不能拿来改调");
        assertTrue(plan.summary().contains("先收回"), plan.summary());

        rescueTask("W_NEW");
        Map<String, Object> out = h5.runPrepare(plan);
        org.mockito.InOrder seq = org.mockito.Mockito.inOrder(closing, cases, h5Api);
        seq.verify(closing).retractForReassign(CASE, "三盟（1030）");
        seq.verify(cases).agentAssign(CASE, 1057, "operator-token");
        seq.verify(h5Api).offlineDispatch(any(), eq(false), isNull());
        assertEquals("W_NEW", out.get("workId"));
    }

    @Test
    void preparingAgainWithinTheWindowOnlyResendsTheCode() {
        order(0, null);
        rescueTask("W1");
        h5.runPrepare(h5.planPrepare(CASE, null, null, null));
        when(h5Api.sendVerifyCode(anyString())).thenReturn("SNO2");
        OrderH5.PreparePlan again = h5.planPrepare(CASE, null, null, null);
        assertTrue(again.resendOnly());
        h5.runPrepare(again);
        verify(h5Api, org.mockito.Mockito.times(1)).offlineDispatch(any(), anyBoolean(), any());
        assertEquals("SNO2", h5.session(CASE).sno());
        assertEquals("H5ID", h5.session(CASE).h5Id());
    }

    @Test
    void startNeedsAPreparedSessionAndANumericCode() {
        order(0, null);
        assertThrows(IllegalStateException.class, () -> h5.planStart(CASE, "123456", 60, 30, 5, true, null));
        rescueTask("W1");
        h5.runPrepare(h5.planPrepare(CASE, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> h5.planStart(CASE, "abc", 60, 30, 5, true, null));
        assertThrows(IllegalArgumentException.class, () -> h5.planStart(CASE, "123456", 60, 30, 5, true, "dispatched"));
    }

    @Test
    void startRunsTheTaskOnTheH5ChannelWithTheCodeAndSno() {
        order(0, null);
        rescueTask("W1");
        h5.runPrepare(h5.planPrepare(CASE, null, null, null));
        order(22, 1057);
        signed(true, null);
        OrderH5.StartPlan plan = h5.planStart(CASE, " 123456 ", 60, 30, 5, true, "arrived");
        assertTrue(plan.route().random());
        assertTrue(plan.summary().contains("走到「技师已到达」就停"), plan.summary());

        Map<String, Object> out = h5.runStart(plan);
        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertEquals(TaskService.CHANNEL_H5, req.getValue().getChannel());
        assertEquals("H5ID", req.getValue().getH5Id());
        assertEquals("123456", req.getValue().getVerifyCode());
        assertEquals("SNO1", req.getValue().getSno());
        assertEquals("W1", req.getValue().getWorkId());
        assertEquals("arrived", req.getValue().getStopAfter());
        assertTrue(req.getValue().getAutoTechnicianFlow());
        assertTrue(req.getValue().getUploadPhotos());
        assertEquals("TASK_H5", out.get("taskId"));
        assertTrue(String.valueOf(out.get("done")).contains("现在还在跑"));
        assertNull(h5.session(CASE), "启动成功后会话用掉了");
    }

    @Test
    void aWrongCodeStopsTheTaskAndKeepsTheSessionForAResend() {
        order(0, null);
        rescueTask("W1");
        h5.runPrepare(h5.planPrepare(CASE, null, null, null));
        signed(false, "jisSign 失败: [0] 验证码错误");
        OrderH5.StartPlan plan = h5.planStart(CASE, "000000", 60, 30, 5, true, null);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> h5.runStart(plan));
        assertTrue(e.getMessage().contains("验证码错误"), e.getMessage());
        verify(tasks).stop("TASK_H5");
        assertTrue(h5.session(CASE) != null, "验证码错了还能重发再试");
    }

    @Test
    void withoutAWorkIdNoPhotosAreUploaded() {
        order(0, null);
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(List.of()));
        Map<String, Object> out = h5.runPrepare(h5.planPrepare(CASE, null, null, null));
        assertTrue(String.valueOf(out.get("done")).contains("不会传照片"));
        signed(true, null);
        h5.runStart(h5.planStart(CASE, "123456", 60, 30, 5, true, null));
        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertFalse(req.getValue().getUploadPhotos());
        assertNull(req.getValue().getWorkId());
    }
}
