package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.PreDispatchController;
import com.rescue.dto.ApiResponse;
import com.rescue.dto.rescue.DispatchTechnicianRequest;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.service.AmapService;
import com.rescue.service.RescueCaseService;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderSimulationTest {

    private static final String CASE = "2611290000001";

    private ExternalOrderController orders;
    private ExternalAuthController auth;
    private PreDispatchController preDispatch;
    private RescueCaseService cases;
    private TaskService tasks;
    private AmapService amap;
    private OrderSimulation sim;

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        auth = mock(ExternalAuthController.class);
        preDispatch = mock(PreDispatchController.class);
        cases = mock(RescueCaseService.class);
        tasks = mock(TaskService.class);
        amap = mock(AmapService.class);
        sim = new OrderSimulation(orders, auth, preDispatch, cases, tasks, amap, 1057, "", "");

        when(amap.configured()).thenReturn(true);
        when(auth.getCachedToken()).thenReturn("operator-token");
        when(auth.appLogin("hu")).thenReturn(ApiResponse.ok(Map.of("token", "tok-hu",
                "user", Map.of("acctId", 101, "realName", "胡伟"))));
        when(auth.appLogin("chen")).thenReturn(ApiResponse.ok(Map.of("token", "tok-chen",
                "user", Map.of("acctId", 102, "realName", "陈123456"))));
        when(preDispatch.vehicles(anyLong(), anyString())).thenReturn(ApiResponse.ok(List.of(
                Map.of("vehId", 9, "vehNo", "苏A00009", "jisId", "102"))));
        when(amap.planDriving(any(), any())).thenReturn(new AmapService.Route(List.of(
                new AmapService.Point("118.700000", "32.000000"),
                new AmapService.Point("118.800000", "32.000000")), 9400, 900));
        TaskService.StartResult started = new TaskService.StartResult();
        started.setTaskId("TASK_1");
        when(tasks.start(any(), anyList())).thenReturn(started);
    }

    private void order(int status, String category, boolean withDest) {
        Map<String, Object> o = new HashMap<>();
        o.put("caseId", CASE);
        o.put("caseStatus", status);
        o.put("caseStatusName", "状态" + status);
        o.put("rescueCategory", category);
        o.put("rescueCategoryName", "搭电");
        o.put("rescueType", 1);
        o.put("caseFromOrgId", 1069);
        o.put("vehNo", "苏A12345");
        o.put("rescueAddress", "南京某路");
        o.put("rescueLon", "118.700000");
        o.put("rescueLat", "32.000000");
        if (withDest) {
            o.put("destLon", "118.800000");
            o.put("destLat", "32.000000");
            o.put("destAddress", "修理厂");
        }
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
    }

    private void rescueTask(String dispatchJisId, String workId) {
        Map<String, Object> t = new HashMap<>();
        if (dispatchJisId != null) t.put("dispatchJisId", dispatchJisId);
        if (workId != null) t.put("rescueTaskId", workId);
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(List.of(t)));
    }

    private static OrderSimulation.Params params(String tech) {
        return new OrderSimulation.Params(CASE, tech, null, 60, 30, 5, true, true, 20);
    }

    @Test
    void refusesFinishedOrdersBeforeTouchingThePlatform() {
        order(36, "3", true);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.plan(params(null)));
        assertTrue(e.getMessage().contains("已在技师流程中或已结束"));
        order(25, "3", true);
        assertThrows(IllegalStateException.class, () -> sim.plan(params(null)), "25 救援中也不能从签收重跑");
        verify(auth, never()).appLogin(anyString());
    }

    @Test
    void anOrderDispatchedToATechnicianWithoutAnAppAccountIsDrivenByCustomerService() {
        order(22, "3", true);
        rescueTask("999", "W1");
        OrderSimulation.Plan plan = sim.plan(params(null));
        assertEquals("999", plan.tech().jisId());
        assertFalse(plan.tech().app());
        assertTrue(plan.summary().contains("客服账号代点"), plan.summary());

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.plan(params("hu")));
        assertTrue(e.getMessage().contains("签收人必须是他"), e.getMessage());

        sim.run(params(null));
        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertEquals(TaskService.CHANNEL_KEFU, req.getValue().getChannel());
        assertNull(req.getValue().getEsbToken(), "没有 App 账号，任务不带技师 token");
        assertEquals("W1", req.getValue().getWorkId());
        verify(cases, never()).dispatchTechnician(anyString(), any(), anyString());
    }

    @Test
    void aTechnicianOfTheRescueCompanyCanBeNamedAndIsDispatchedWithHisCar() {
        VehicleTasks fleet = mock(VehicleTasks.class);
        when(fleet.bindings()).thenReturn(List.of(
                new VehicleTasks.Binding("879", "苏A879", "101", "胡伟"),
                new VehicleTasks.Binding("120", "苏A98C32", "555", "技师王")));
        sim.setVehicleTasks(fleet);
        when(preDispatch.vehicles(anyLong(), anyString())).thenReturn(ApiResponse.ok(List.of(
                Map.of("vehId", 120, "vehNo", "苏A98C32", "jisId", "555"))));
        order(0, "3", true);
        when(orders.queryRescueTaskListByCaseId(CASE))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", "W5", "dispatchJisId", "555"))));

        assertEquals(List.of("胡伟", "陈123456", "技师王"), sim.candidates().stream().map(OrderSimulation.Tech::name).toList(),
                "先 App 账号，再救援公司其他技师，胡伟不重复");
        assertEquals("555", sim.techOf("王").jisId(), "姓名包含也认");
        assertThrows(IllegalArgumentException.class, () -> sim.techOf("李四"));

        OrderSimulation.Plan plan = sim.plan(params("技师王"));
        assertTrue(plan.summary().contains("客服账号代点"), plan.summary());
        assertTrue(plan.vehNote().contains("苏A98C32"), plan.vehNote());

        sim.run(params("技师王"));
        ArgumentCaptor<DispatchTechnicianRequest> d = ArgumentCaptor.forClass(DispatchTechnicianRequest.class);
        verify(cases).dispatchTechnician(eq(CASE), d.capture(), eq("operator-token"));
        assertEquals("555", d.getValue().getRescueJsId());
        assertEquals(120, d.getValue().getRescueVehId());
        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertEquals(TaskService.CHANNEL_KEFU, req.getValue().getChannel());
        assertEquals("W5", req.getValue().getWorkId());
        assertTrue(req.getValue().getAutoTechnicianFlow());
        verify(auth, never()).appLogin("555");
    }

    @Test
    void anOrderAlreadyDispatchedMustBeSignedByThatTechnician() {
        order(22, "3", true);
        rescueTask("102", "W1");
        assertThrows(IllegalStateException.class, () -> sim.plan(params("hu")));
        OrderSimulation.Plan plan = sim.plan(params(null));
        assertEquals("chen", plan.tech().key());
        assertFalse(plan.needDispatch());
    }

    @Test
    void picksAnIdleTechnicianAndRefusesABusyOne() {
        order(0, "3", true);
        rescueTask(null, null);
        when(tasks.activeTaskIds(null, "101")).thenReturn(List.of("TASK_busy"));

        OrderSimulation.Plan plan = sim.plan(params(null));
        assertEquals("chen", plan.tech().key(), "胡伟有活跃任务，自动换陈");
        assertTrue(plan.needAssign());
        assertTrue(plan.needDispatch());
        assertEquals("9", plan.vehId(), "按技师绑定的车自动匹配");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.plan(params("hu")));
        assertTrue(e.getMessage().contains("TASK_busy"));
    }

    @Test
    void anOrderThePlatformAutoAssignedElsewhereIsReassignedBeforeDispatch() {
        order(10, "1", true);
        rescueTask(null, null);
        Map<String, Object> o = new HashMap<>(orders.queryOrder(CASE).getData());
        o.put("caseToOrgId", 1030);
        o.put("caseToOrgName", "三盟");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));

        OrderSimulation.Plan plan = sim.plan(params("hu"));

        assertTrue(plan.needAssign(), "还在已派单（10）的别家单先改派");
        assertEquals("三盟（1030）", plan.reassignFrom());
        assertTrue(plan.summary().contains("改派：从「三盟（1030）」改派给救援机构 1057"), plan.summary());
        verify(preDispatch).vehicles(1057L, CASE);

        when(orders.queryRescueTaskListByCaseId(CASE))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", "W9", "dispatchJisId", "101"))));
        OrderSimulation.Result r = sim.run(params("hu"), plan.route());
        verify(cases).agentAssign(CASE, 1057, "operator-token");
        assertTrue(String.join("", r.done()).contains("已从「三盟（1030）」改派给救援机构 1057"));
    }

    @Test
    void anOrderAlreadySignedByAnotherCompanyIsRefused() {
        order(20, "1", true);
        rescueTask(null, null);
        Map<String, Object> o = new HashMap<>(orders.queryOrder(CASE).getData());
        o.put("caseToOrgId", 1030);
        o.put("caseToOrgName", "三盟");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.plan(params("hu")));
        assertTrue(e.getMessage().contains("已被「三盟」"), e.getMessage());
    }

    @Test
    void anOrderSignedOrDispatchedByAnotherCompanyIsRetractedThenAssigned() {
        OrderClosing closing = mock(OrderClosing.class);
        sim.setClosing(closing);
        order(22, "1", true);
        rescueTask("999", "OTHER"); // 别家技师的任务
        Map<String, Object> o = new HashMap<>(orders.queryOrder(CASE).getData());
        o.put("caseToOrgId", 3497);
        o.put("caseToOrgName", "深圳星际");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));

        OrderSimulation.Plan plan = sim.plan(params("hu"));
        assertTrue(plan.retractFirst() && plan.needAssign() && plan.needDispatch());
        assertEquals("胡伟", plan.tech().name(), "别家技师不绑定");
        assertTrue(plan.summary().contains("先收回：这单已被「深圳星际（3497）」"), plan.summary());

        when(orders.queryRescueTaskListByCaseId(CASE))
                .thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", "W9", "dispatchJisId", "101"))));
        OrderSimulation.Result r = sim.run(params("hu"), plan.route());
        org.mockito.InOrder seq = org.mockito.Mockito.inOrder(closing, cases);
        seq.verify(closing).retractForReassign(CASE, "深圳星际（3497）");
        seq.verify(cases).agentAssign(CASE, 1057, "operator-token");
        seq.verify(cases).dispatchTechnician(eq(CASE), any(), eq("operator-token"));
        assertTrue(String.join("", r.done()).contains("已把订单从「深圳星际（3497）」收回"), r.done().toString());
    }

    private static OrderSimulation.Params fromPage(Map<String, Object> options) {
        return new OrderSimulation.Params(CASE, "hu", null, 60, 30, 5, true, true, 20, null, 0, SimOptions.of(options));
    }

    @Test
    void thePageOnlyTakesAnOrderBackFromAnotherCompanyWhenToldTo() {
        sim.setClosing(mock(OrderClosing.class));
        order(20, "1", true);
        rescueTask(null, null);
        Map<String, Object> o = new HashMap<>(orders.queryOrder(CASE).getData());
        o.put("caseToOrgId", 1030);
        o.put("caseToOrgName", "三盟");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.plan(fromPage(Map.of())));
        assertTrue(e.getMessage().contains("在「三盟（1030）」手里") && e.getMessage().contains("别家已签收的单"), e.getMessage());
        assertTrue(sim.plan(fromPage(Map.of("takeBack", true))).retractFirst());

        // 只是平台自动派过去、还没签收的：直接改派，不用开开关
        o.put("caseStatus", 10);
        assertFalse(sim.plan(fromPage(Map.of())).retractFirst());
    }

    @Test
    void pageOptionsGoIntoTheDispatchAndTheTask() {
        order(0, "3", true);
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", "W9", "dispatchJisId", "101"))));
        Map<String, Object> report = Map.of("reportEnabled", true, "reportCategoryId", 1101, "reportSubType", 2, "reportMile", 12.5,
                "reportTrigger", "arrived", "reportSyncPlatform", true);
        sim.run(fromPage(Map.of("dispatchCategory", 7, "vehId", "88", "companyName", "测试救援", "report", report)));

        ArgumentCaptor<DispatchTechnicianRequest> d = ArgumentCaptor.forClass(DispatchTechnicianRequest.class);
        verify(cases).dispatchTechnician(eq(CASE), d.capture(), eq("operator-token"));
        assertEquals("7", d.getValue().getRealRescueCategory(), "页面显式选了别的项目才覆盖");
        assertEquals("88", String.valueOf(d.getValue().getRescueVehId()));
        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertEquals("测试救援", req.getValue().getCompanyName());
        assertTrue(req.getValue().getReportEnabled());
        assertEquals(1101L, req.getValue().getReportCategoryId());
        assertEquals(2, req.getValue().getReportSubType());
        assertEquals(12.5, req.getValue().getReportMile());
        assertEquals("arrived", req.getValue().getReportTrigger());
        assertTrue(req.getValue().getReportSyncPlatform());
    }

    @Test
    void previewDoesNotLogInAgainOnceTheTechnicianIsKnown() {
        order(0, "3", true);
        rescueTask(null, null);
        sim.plan(params("hu"));
        sim.plan(params("hu"));
        verify(auth, org.mockito.Mockito.times(1)).appLogin("hu");
    }

    @Test
    void aRouteFailureLeavesTheOrderUntouched() {
        order(0, "3", true);
        rescueTask(null, null);
        when(amap.planDriving(any(), any())).thenThrow(new IllegalStateException("路径规划失败：INVALID_USER_KEY"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.run(params("hu")));
        assertTrue(e.getMessage().contains("INVALID_USER_KEY"));
        verify(cases, never()).agentAssign(anyString(), anyInt(), anyString());
        verify(cases, never()).dispatchTechnician(anyString(), any(), anyString());
        verify(tasks, never()).start(any(), anyList());
    }

    @Test
    void runsAssignDispatchAndStartInOrderWithTheOrdersOwnCategoryAndTheTechniciansToken() {
        order(0, "3", false);
        // 第一次查（预检）还没有任务，调度后才有 workId
        when(orders.queryRescueTaskListByCaseId(CASE))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", "W9", "dispatchJisId", "101"))));
        when(amap.pickDestination(any(), anyDouble())).thenReturn(new AmapService.Destination(
                new AmapService.Point("118.800000", "32.000000"), 5.1, "随机路口", "320100"));

        OrderSimulation.Result r = sim.run(params("hu"));

        InOrder order = inOrder(amap, cases, tasks);
        order.verify(amap).planDriving(any(), any());
        order.verify(cases).agentAssign(CASE, 1057, "operator-token");
        ArgumentCaptor<DispatchTechnicianRequest> d = ArgumentCaptor.forClass(DispatchTechnicianRequest.class);
        order.verify(cases).dispatchTechnician(eq(CASE), d.capture(), eq("operator-token"));
        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        order.verify(tasks).start(req.capture(), anyList());

        assertEquals("101", d.getValue().getRescueJsId());
        assertEquals("3", d.getValue().getRealRescueCategory(), "调度必须带订单自己的救援项目");
        assertEquals("tok-hu", req.getValue().getEsbToken(), "任务带技师自己的 App token");
        assertEquals("W9", req.getValue().getWorkId());
        assertTrue(req.getValue().getAutoTechnicianFlow());
        assertTrue(req.getValue().getUploadPhotos());
        assertEquals(1069, req.getValue().getCompanyId());
        assertEquals("TASK_1", r.taskId());
        assertTrue(r.randomDestination());
    }

    @Test
    void noWorkIdMeansNoAutoFlowAndNoPhotos() {
        order(22, "3", true);
        rescueTask("101", null);
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(List.of(Map.of("dispatchJisId", "101"))));

        OrderSimulation.Result r = sim.run(params(null));

        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertFalse(req.getValue().getAutoTechnicianFlow());
        assertFalse(req.getValue().getUploadPhotos());
        assertTrue(String.join("", r.done()).contains("没取到救援任务号"));
        verify(cases, never()).dispatchTechnician(anyString(), any(), isNull());
    }

    @Test
    void thePreviewShowsTheRealRouteAndTheRunReusesItInsteadOfPickingAgain() {
        order(0, "3", false);
        rescueTask(null, null);
        when(amap.pickDestination(any(), anyDouble())).thenReturn(new AmapService.Destination(
                new AmapService.Point("118.800000", "32.000000"), 9.4, "随机路口", "320100"));
        when(orders.queryRescueTaskListByCaseId(CASE))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", "W9", "dispatchJisId", "101"))));

        OrderSimulation.Plan plan = sim.plan(params("hu"));
        assertTrue(plan.summary().contains("驾车 9.4 km"), plan.summary());
        assertTrue(plan.summary().contains("随机路口"));
        assertFalse(plan.summary().contains("⚠"), "9.4 km、19 个点不该有提示");

        OrderSimulation.Result r = sim.run(params("hu"), plan.route());

        verify(amap, org.mockito.Mockito.times(1)).pickDestination(any(), anyDouble());
        verify(amap, org.mockito.Mockito.times(1)).planDriving(any(), any());
        assertEquals(plan.route().points().size(), r.totalPoints());
    }

    private static OrderSimulation.Params maxKm(double km) {
        return new OrderSimulation.Params(CASE, "hu", null, 60, 30, 5, true, true, 20, null, km);
    }

    @Test
    void maxRouteKmCutsAnOrderWithADestinationAndTheRunUsesTheCutRoute() {
        order(0, "1", true);
        when(orders.queryRescueTaskListByCaseId(CASE))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", "W9", "dispatchJisId", "101"))));
        int fullPoints = sim.previewRoute(new AmapService.Point("118.7", "32.0"), new AmapService.Point("118.8", "32.0"),
                "修理厂", 5, 0, 60, 30).points().size();

        OrderSimulation.Plan plan = sim.plan(maxKm(3));

        assertTrue(plan.route().truncated());
        assertEquals(3.0, plan.route().km());
        assertTrue(plan.summary().contains("驾车 3.0 km（全程 9.4 km，只跑前 3.0 km"), plan.summary());
        assertTrue(plan.route().points().size() < fullPoints / 2, plan.route().points().size() + " vs " + fullPoints);
        verify(amap, never()).pickDestination(any(), anyDouble());

        OrderSimulation.Result r = sim.run(maxKm(3), plan.route());
        assertEquals(plan.route().points().size(), r.totalPoints());
        assertEquals(3.0, r.routeKm());
    }

    @Test
    void maxRouteKmIsTheRandomDestinationTargetWhenTheOrderHasNone() {
        order(0, "3", false);
        rescueTask(null, null);
        when(amap.pickDestination(any(), anyDouble())).thenReturn(new AmapService.Destination(
                new AmapService.Point("118.800000", "32.000000"), 9.4, "随机路口", "320100"));

        OrderSimulation.Plan plan = sim.plan(maxKm(2));

        verify(amap).pickDestination(any(), eq(2.0));
        assertEquals(2.0, plan.route().km(), "高德给的路线比 2 km 长也截到 2 km");
    }

    @Test
    void withoutMaxRouteKmTheWholeRouteRuns() {
        order(0, "1", true);
        rescueTask(null, null);

        OrderSimulation.Plan plan = sim.plan(params("hu"));

        assertFalse(plan.route().truncated());
        assertTrue(plan.summary().contains("驾车 9.4 km，"), plan.summary());
    }

    @Test
    void aRouteFarShorterThanTheTargetIsFlaggedOnTheCard() {
        order(0, "3", false);
        rescueTask(null, null);
        when(amap.pickDestination(any(), anyDouble())).thenReturn(new AmapService.Destination(
                new AmapService.Point("118.710000", "32.000000"), 1.0, "钟山风景区某处", "320102"));
        when(amap.planDriving(any(), any())).thenReturn(new AmapService.Route(List.of(
                new AmapService.Point("118.700000", "32.000000"),
                new AmapService.Point("118.710000", "32.000000")), 1000, 120));

        String summary = sim.plan(params("hu")).summary();

        assertTrue(summary.contains("只找到 1.0 km"), summary);
        assertTrue(summary.contains("个上报点，签收→完成会在约"), summary);
    }

    private static OrderSimulation.Params stopAt(String tech, String stop) {
        return new OrderSimulation.Params(CASE, tech, null, 60, 30, 5, true, true, 20, OrderSimulation.normalizeStop(stop));
    }

    @Test
    void dispatchOnlyAssignsAndDispatchesButStartsNoSimulation() {
        order(0, "3", false);
        when(orders.queryRescueTaskListByCaseId(CASE))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of()))
                .thenReturn(ApiResponse.ok(List.of(Map.of("rescueTaskId", "W9", "dispatchJisId", "101"))));

        OrderSimulation.Plan plan = sim.plan(stopAt("hu", "dispatched"));
        assertTrue(plan.summary().contains("只派单 / 调度，不启动 GPS 模拟"), plan.summary());
        verify(amap, never()).pickDestination(any(), anyDouble());

        OrderSimulation.Result r = sim.run(stopAt("hu", "dispatched"));

        verify(cases).agentAssign(CASE, 1057, "operator-token");
        verify(cases).dispatchTechnician(eq(CASE), any(), eq("operator-token"));
        verify(tasks, never()).start(any(), anyList());
        assertEquals(null, r.taskId());
        assertEquals("W9", r.workId());
    }

    @Test
    void dispatchOnlyIsRefusedForAnOrderAlreadyDispatched() {
        order(22, "3", true);
        rescueTask("101", "W1");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.plan(stopAt(null, "dispatched")));
        assertTrue(e.getMessage().contains("不需要再派"));
    }

    @Test
    void stoppingAtArrivalIsPassedToTheTaskAndExplainedOnTheCard() {
        order(22, "3", true);
        rescueTask("101", "W1");

        OrderSimulation.Plan plan = sim.plan(stopAt(null, "arrived"));
        assertTrue(plan.summary().contains("自动 签收→到达"), plan.summary());
        assertTrue(plan.summary().contains("走到「技师已到达」就结束模拟"), plan.summary());
        assertTrue(plan.summary().contains("接不了别的单"));

        sim.run(stopAt(null, "arrived"), plan.route());

        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertEquals("arrived", req.getValue().getStopAfter());
        assertThrows(IllegalArgumentException.class, () -> OrderSimulation.normalizeStop("下班"));
        assertEquals(null, OrderSimulation.normalizeStop("completed"));
    }

    @Test
    void afterACancelledTaskTheNewTaskFromTheRedispatchIsUsed() {
        order(20, "3", true); // 取消救援任务后订单回到 20 供应商已签收
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(
                ApiResponse.ok(Map.of("retCode", 1, "list", List.of(Map.of("taskId", "W_old", "taskStatus", 40, "dispatchJisId", "102")))),
                ApiResponse.ok(Map.of("retCode", 1, "list", List.of(Map.of("taskId", "W_old", "taskStatus", 40, "dispatchJisId", "102")))),
                ApiResponse.ok(Map.of("retCode", 1, "list", List.of(
                        Map.of("taskId", "W_old", "taskStatus", 40, "dispatchJisId", "102"),
                        Map.of("taskId", "W_new", "taskStatus", 22, "dispatchJisId", "101")))));

        OrderSimulation.Plan plan = sim.plan(params("hu"));
        assertTrue(plan.needDispatch());
        assertEquals("", plan.workId(), "已取消的旧任务不算");

        sim.run(params("hu"), plan.route());

        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertEquals("W_new", req.getValue().getWorkId(), "签收要用调度后新生成的任务");
    }

    @Test
    void aFailedSignInStopsTheTaskRightAwayAndSaysWhy() {
        order(22, "3", true);
        rescueTask("101", "W1");
        TaskService.TaskStatus st = new TaskService.TaskStatus();
        st.setTaskId("TASK_1");
        st.setSigned(false);
        st.setFlowError("jisSign 失败：外部接口返回错误 [-1]: 技师已经有执行中的任务，不能同时签收其他任务!");
        when(tasks.getStatus("TASK_1")).thenReturn(st);

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.run(params(null)));

        verify(tasks).stop("TASK_1");
        assertTrue(e.getMessage().contains("技师签收失败"), e.getMessage());
        assertTrue(e.getMessage().contains("还挂着别的单"), e.getMessage());
    }

    @Test
    void resampleKeepsTheFirstPointAndStepsEvenly() {
        // 经线上 0.01° ≈ 1112 m，按 500 m 步长应得 起点 + 2 个点
        List<AmapService.Point> pts = AmapService.resample(List.of(
                new AmapService.Point("118.0", "32.00"),
                new AmapService.Point("118.0", "32.01")), 500);
        assertEquals(3, pts.size());
        assertEquals("118.0", pts.get(0).lon());
        double d = AmapService.haversine(pts.get(0), pts.get(1));
        assertTrue(Math.abs(d - 500) < 1, "步长 " + d);
        assertTrue(pts.get(1).lat().matches("\\d+\\.\\d{7}"), "坐标用点号小数，不受 Locale 影响");
    }

    @Test
    void offsetMovesRoughlyTheRequestedDistance() {
        AmapService.Point from = new AmapService.Point("118.796", "32.060");
        AmapService.Point to = AmapService.offset(from, 3000, 45);
        assertTrue(Math.abs(AmapService.haversine(from, to) - 3000) < 30);
    }

    /** 小鹏同一工单的单：技师正在跑同组另一张时可以并行跑（测联动），不重新登录技师，任务带上工单号 */
    @Test
    void aSecondOrderOfTheSameXpengTicketRunsAlongsideTheFirstWithoutReLoggingIn() {
        order(0, "3", true);
        rescueTask(null, null);
        Map<String, Object> o = new HashMap<>(orders.queryOrder(CASE).getData());
        o.put("caseFromOrgId", 4098);
        o.put("workId", "XP1");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
        com.rescue.service.XpengLink link = mock(com.rescue.service.XpengLink.class);
        when(link.groupOf(any())).thenReturn("XP1");
        when(link.siblings("XP1", CASE)).thenReturn(new java.util.LinkedHashSet<>(List.of("2611290000002")));
        sim.setXpeng(link);
        when(tasks.activeCaseIds("101")).thenReturn(List.of("2611290000002"));

        OrderSimulation.Plan plan = sim.plan(params("hu"));
        assertTrue(plan.summary().contains("并行"), plan.summary());

        sim.run(params("hu"));
        verify(auth, org.mockito.Mockito.times(1)).appLogin("hu");
        ArgumentCaptor<TaskStartRequest> req = ArgumentCaptor.forClass(TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertEquals("XP1", req.getValue().getLinkGroup());
        assertEquals("tok-hu", req.getValue().getEsbToken());

        // 技师手上是别的工单的单：照旧拒
        when(tasks.activeCaseIds("101")).thenReturn(List.of("2611290000777"));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.plan(params("hu")));
        assertTrue(e.getMessage().contains("2611290000777"), e.getMessage());
    }

    // ── 别的救援公司的 App 技师 ──

    private void otherOrgTech() {
        if (!OrderSimulation.TECHS.contains("dd@1035")) OrderSimulation.TECHS.add("dd@1035");
        when(auth.appLogin("dd@1035")).thenReturn(ApiResponse.ok(Map.of("token", "tok-dd",
                "user", Map.of("acctId", 201, "realName", "达达", "acctOrg", Map.of("id", 1035, "name", "南京菜鸟救援")))));
    }

    @org.junit.jupiter.api.AfterEach
    void forgetOtherOrgTechs() {
        OrderSimulation.TECHS.retainAll(List.of("hu", "chen"));
    }

    @Test
    void anotherCompanysTechnicianGetsTheOrderDispatchedToHisCompany() {
        otherOrgTech();
        order(0, "3", true);
        rescueTask(null, null);

        OrderSimulation.Plan plan = sim.check(params("达达"));
        assertEquals(1035, plan.rescueOrgId());
        assertEquals("201", plan.tech().jisId());
        assertTrue(plan.tech().app());
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("救援公司 1035")), plan.warnings().toString());

        rescueTask(null, "W1");
        sim.run(params("dd@1035"));
        verify(cases).agentAssign(CASE, 1035, "operator-token");
        ArgumentCaptor<DispatchTechnicianRequest> d = ArgumentCaptor.forClass(DispatchTechnicianRequest.class);
        verify(cases).dispatchTechnician(eq(CASE), d.capture(), eq("operator-token"));
        assertEquals("201", d.getValue().getRescueJsId());
        ArgumentCaptor<com.rescue.dto.task.TaskStartRequest> req = ArgumentCaptor.forClass(com.rescue.dto.task.TaskStartRequest.class);
        verify(tasks).start(req.capture(), anyList());
        assertEquals("tok-dd", req.getValue().getEsbToken());
        assertEquals("APP", req.getValue().getChannel());
        assertEquals("南京菜鸟救援", req.getValue().getCompanyName());
    }

    @Test
    void aTechnicianCannotBeSentToSomeoneElsesCompany() {
        otherOrgTech();
        order(0, "3", true);
        rescueTask(null, null);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> sim.check(
                new OrderSimulation.Params(CASE, "达达", 1057, 60, 30, 5, true, true, 20)));
        assertTrue(e.getMessage().contains("属于救援公司 1035"), e.getMessage());
    }

    @Test
    void withoutANamedTechnicianOnlyTheDefaultCompanysPeopleArePicked() {
        otherOrgTech();
        order(0, "3", true);
        rescueTask(null, null);
        OrderSimulation.Plan plan = sim.check(params(null));
        assertEquals(1057, plan.rescueOrgId());
        assertTrue(List.of("101", "102").contains(plan.tech().jisId()), plan.tech().toString());
        verify(auth, never()).appLogin("dd@1035");
    }

    // ── 技师被平台禁止接单 ──

    private static final String BANNED = "外部接口返回错误 [-1]: 该技师因违规被禁止接单，请调度其他技师，或向平台申诉。";

    private void bannedFor(String jisId) {
        org.mockito.Mockito.doAnswer(inv -> {
            DispatchTechnicianRequest d = inv.getArgument(1);
            if (d.getRescueJsId().equals(jisId)) throw new RuntimeException(BANNED);
            return null;
        }).when(cases).dispatchTechnician(anyString(), any(), anyString());
    }

    @Test
    void aBannedTechnicianIsReplacedByTheNextOneAndSkippedAfterwards() {
        order(10, "3", true);
        rescueTask(null, "W1");
        bannedFor("101");

        OrderSimulation.Result r = sim.runSwapping(params(null), null,
                tried -> sim.candidates().stream().filter(t -> !tried.contains(t.jisId())).findFirst().orElse(null));

        assertEquals("陈123456", r.techName());
        assertTrue(r.done().contains("胡伟 因违规被平台禁止接单，自动换成 陈123456"), r.done().toString());
        assertTrue(sim.isBanned("101"));
        assertEquals("102", sim.check(params(null)).tech().jisId(), "之后自动挑人直接跳过胡伟");
        assertTrue(sim.check(params("hu")).warnings().stream().anyMatch(w -> w.contains("多半还会失败")));
    }

    @Test
    void withNobodyLeftTheBanIsReported() {
        order(10, "3", true);
        rescueTask(null, "W1");
        bannedFor("101");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> sim.runSwapping(params(null), null, tried -> null));
        assertTrue(e.getMessage().contains("禁止接单") && e.getMessage().contains("没有别的空闲技师"), e.getMessage());
        verify(tasks, never()).start(any(), anyList());
    }

    @Test
    void otherDispatchErrorsDoNotSwap() {
        order(10, "3", true);
        rescueTask(null, "W1");
        org.mockito.Mockito.doThrow(new RuntimeException("网络错误")).when(cases).dispatchTechnician(anyString(), any(), anyString());
        assertThrows(IllegalStateException.class, () -> sim.runSwapping(params(null), null, tried -> {
            throw new AssertionError("不该换人");
        }));
        assertFalse(sim.isBanned("101"));
    }
}
