package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.PreDispatchController;
import com.rescue.controller.VehicleManageController;
import com.rescue.dto.ApiResponse;
import com.rescue.dto.rescue.DispatchTechnicianRequest;
import com.rescue.service.RescueCaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderDispatchTest {

    private static final String CASE = "2611300000016";

    private ExternalOrderController orders;
    private RescueCaseService cases;
    private PreDispatchController preDispatch;
    private VehicleManageController companies;
    private OrderDispatch dispatch;
    private OrderClosing closing;

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        cases = mock(RescueCaseService.class);
        preDispatch = mock(PreDispatchController.class);
        companies = mock(VehicleManageController.class);
        ExternalAuthController auth = mock(ExternalAuthController.class);
        when(auth.getCachedToken()).thenReturn("op");
        OrderSimulation sim = mock(OrderSimulation.class);
        when(sim.techOf("hu")).thenReturn(new OrderSimulation.Tech("hu", "18110199000001", "胡伟", "t"));
        when(sim.techOf("chen")).thenReturn(new OrderSimulation.Tech("chen", "23090182000001", "陈123456", "t"));
        closing = mock(OrderClosing.class);
        dispatch = new OrderDispatch(orders, cases, auth, preDispatch, companies, sim, closing, 1057);
        when(preDispatch.vehicles(eq(1057L), anyString())).thenReturn(ApiResponse.ok(List.of(
                Map.of("vehId", 879, "vehNo", "苏A88888", "jisId", "18110199000001", "jisName", "胡伟"),
                Map.of("vehId", 120, "vehNo", "苏A98C32", "jisId", "19021999000001", "jisName", "技师王"),
                Map.of("vehId", 880, "vehNo", "苏A66666", "jisId", "19022099000001", "jisName", "张林林"))));
        when(companies.companyList(anyMap())).thenReturn(ApiResponse.ok(Map.of("list", List.of(
                Map.of("companyId", 3317, "companyName", "宁波鑫驰道路救援有限公司"),
                Map.of("companyId", 3927, "companyName", "成都鑫驰汽车救援服务有限公司")))));
    }

    /** 平台自动派给了 1030 三盟的单（2611302700016 的实际情况） */
    private void order(int status, Integer toOrg, String toName) {
        Map<String, Object> o = new HashMap<>();
        o.put("caseId", CASE);
        o.put("caseStatus", status);
        o.put("caseStatusName", status == 0 ? "未派单" : status == 10 ? "已派单，等待救援" : "状态" + status);
        o.put("rescueCategory", "1");
        o.put("rescueCategoryName", "拖车");
        if (toOrg != null) {
            o.put("caseToOrgId", toOrg);
            o.put("caseToOrgName", toName);
        }
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
    }

    @Test
    void reassignsAnAutoAssignedOrderAndDispatchesTheNamedTechnicianWithHisCar() {
        order(10, 1030, "三盟");

        OrderDispatch.Plan plan = dispatch.plan(CASE, "1057", "胡伟");
        assertTrue(plan.assign());
        assertTrue(plan.summary().contains("改派：从 三盟（1030）改派给"), plan.summary());
        assertTrue(plan.summary().contains("调度技师 胡伟（18110199000001），车辆 苏A88888（879）"), plan.summary());
        assertTrue(plan.simulatable());

        dispatch.run(plan);

        InOrder seq = inOrder(cases);
        seq.verify(cases).agentAssign(CASE, 1057, "op");
        ArgumentCaptor<DispatchTechnicianRequest> d = ArgumentCaptor.forClass(DispatchTechnicianRequest.class);
        seq.verify(cases).dispatchTechnician(eq(CASE), d.capture(), eq("op"));
        assertEquals("18110199000001", d.getValue().getRescueJsId());
        assertEquals(879, d.getValue().getRescueVehId());
        assertEquals("1", d.getValue().getRealRescueCategory(), "调度必须带订单自己的救援项目");
    }

    @Test
    void anyTechnicianOfTheCompanyCanBeDispatchedButOnlyOursCanBeSimulated() {
        order(10, 1057, "123");
        OrderDispatch.Plan plan = dispatch.plan(CASE, null, "技师王");
        assertFalse(plan.assign(), "已经是 1057 的单不用再派");
        assertFalse(plan.simulatable());
        assertTrue(plan.summary().contains("客服账号代点"), plan.summary());

        assertEquals("胡伟", dispatch.plan(CASE, null, "hu").tech().name(), "hu / chen 也认");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> dispatch.plan(CASE, null, "李四"));
        assertTrue(e.getMessage().contains("技师王") && e.getMessage().contains("张林林"), e.getMessage());
    }

    @Test
    void companiesCanBeNamedAndAmbiguousNamesAreListed() {
        order(0, null, null);
        assertEquals(3317, dispatch.resolveCompany("宁波鑫驰道路救援有限公司").id());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> dispatch.resolveCompany("鑫驰"));
        assertTrue(e.getMessage().contains("3317") && e.getMessage().contains("3927"), e.getMessage());

        OrderDispatch.Plan onlyAssign = dispatch.plan(CASE, null, null);
        assertEquals(1057, onlyAssign.to().id(), "未派单不说公司就派给默认公司");
        assertTrue(onlyAssign.summary().contains("只派单，不调度技师"));
        dispatch.run(onlyAssign);
        verify(cases).agentAssign(CASE, 1057, "op");
        verify(cases, never()).dispatchTechnician(anyString(), any(), anyString());
    }

    @Test
    void changingTheTechnicianRecallsTheCurrentTaskFirst() {
        order(22, 1057, "123");
        when(closing.currentTask(CASE)).thenReturn(new OrderClosing.RescueTask("W1", "胡伟", 22));
        OrderClosing.Plan recall = new OrderClosing.Plan(OrderClosing.Kind.CANCEL_TASK, CASE, "供应商已调度", "W1", "胡伟", null, null, List.of());
        when(closing.plan(OrderClosing.Kind.CANCEL_TASK, CASE, null, null)).thenReturn(recall);

        OrderDispatch.Plan plan = dispatch.plan(CASE, null, "技师王");
        assertEquals("胡伟", plan.recallFrom());
        assertFalse(plan.assign());
        assertTrue(plan.summary().contains("换技师：先撤回 胡伟"), plan.summary());

        dispatch.run(plan);
        InOrder seq = inOrder(closing, cases);
        seq.verify(closing).run(recall);
        seq.verify(cases).dispatchTechnician(eq(CASE), any(), eq("op"));

        assertThrows(IllegalStateException.class, () -> dispatch.plan(CASE, null, "胡伟"), "已经是他");
        assertThrows(IllegalStateException.class, () -> dispatch.plan(CASE, "3317", "技师王"), "调度后不能改派公司");
        when(closing.currentTask(CASE)).thenReturn(new OrderClosing.RescueTask("W1", "胡伟", 32));
        assertThrows(IllegalStateException.class, () -> dispatch.plan(CASE, null, "技师王"), "到达后撤不回");
    }

    @Test
    void refusesWhatCannotBeChangedAnymore() {
        order(22, 1057, "123");
        assertThrows(IllegalStateException.class, () -> dispatch.plan(CASE, null, "胡伟"), "已调度要先撤回");
        order(20, 1030, "三盟");
        assertThrows(IllegalStateException.class, () -> dispatch.plan(CASE, "1057", null), "别家已签收不能改派");
        order(10, 1057, "123");
        assertThrows(IllegalStateException.class, () -> dispatch.plan(CASE, "1057", null), "已经派给它了又没说技师");
        verify(cases, never()).agentAssign(anyString(), anyInt(), anyString());
    }

    private void orderOf(String caseId, int status, Integer toOrg) {
        Map<String, Object> o = new HashMap<>();
        o.put("caseId", caseId);
        o.put("caseStatus", status);
        o.put("caseStatusName", status == 0 ? "未派单" : "已派单，等待救援");
        o.put("rescueCategory", "1");
        o.put("rescueCategoryName", "拖车");
        if (toOrg != null) {
            o.put("caseToOrgId", toOrg);
            o.put("caseToOrgName", "x");
        }
        when(orders.queryOrder(caseId)).thenReturn(ApiResponse.ok(o));
    }

    @Test
    void severalOrdersGoOnOneCardSkippingThoseThatCannotBeDispatchedAndOneFailureDoesNotStopTheRest() {
        orderOf("2612020000001", 0, null);
        orderOf("2612020000002", 10, 1057); // 已派给 1057、又没说技师：预检拒 → 跳过
        orderOf("2612020000003", 0, null);
        OrderDispatch.Batch batch = dispatch.planMany(List.of("2612020000001", "2612020000002", "2612020000003"), "1057", null);
        assertEquals("批量派单 2 单", batch.title());
        assertTrue(batch.summary().contains("1. 2612020000001（未派单，拖车）：派给"), batch.summary());
        assertTrue(batch.summary().contains("跳过 1 单") && batch.summary().contains("- 2612020000002："), batch.summary());

        org.mockito.Mockito.doThrow(new IllegalStateException("[-1] 供应商系统对接派单失败"))
                .when(cases).agentAssign(eq("2612020000001"), anyInt(), anyString());
        Map<String, Object> out = dispatch.runMany(batch);
        verify(cases).agentAssign("2612020000003", 1057, "op");
        assertEquals(1, out.get("ok"));
        assertTrue(String.valueOf(out.get("done")).contains("1. 2612020000001：失败"), String.valueOf(out.get("done")));

        assertThrows(IllegalArgumentException.class, () -> dispatch.planMany(java.util.Collections.nCopies(11, CASE), "1057", null));
        assertThrows(IllegalStateException.class, () -> dispatch.planMany(List.of("2612020000002"), "1057", null), "一单都派不了");
    }
}
