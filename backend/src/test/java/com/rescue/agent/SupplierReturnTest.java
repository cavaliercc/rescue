package com.rescue.agent;

import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.PreDispatchService;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SupplierReturnTest {

    private static final String CASE = "2612300000001";
    private static final String CASE2 = "2612300000002";

    private OrderClosing closing;
    private TaskService tasks;
    private SupplierReturn service;
    private final Map<String, Map<String, Object>> platform = new HashMap<>();
    /** 每次提交：用的令牌 + 请求体 */
    private final List<Object[]> posted = new ArrayList<>();
    /** 平台收到提交后做什么、回什么 */
    private java.util.function.Function<String, Map<String, Object>> onSubmit = id -> {
        order(id, 0, "未派单", null, null);
        return Map.of("retCode", 1);
    };

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        ExternalOrderController orders = mock(ExternalOrderController.class);
        when(orders.queryOrder(anyString())).thenAnswer(inv -> ApiResponse.ok(platform.get(inv.<String>getArgument(0))));
        PreDispatchService suppliers = mock(PreDispatchService.class);
        when(suppliers.hasAccount(1057L)).thenReturn(true);
        // 和真的一样：抛出来的异常变成失败结果
        when(suppliers.callAsSupplier(anyLong(), anyString(), any())).thenAnswer(inv -> {
            try {
                return ((ExternalCaller.Attempt<?>) inv.getArgument(2)).run("token-" + inv.getArgument(0));
            } catch (Exception e) {
                return ApiResponse.fail(inv.getArgument(1) + ": " + e.getMessage());
            }
        });
        closing = mock(OrderClosing.class);
        when(closing.dict("RESCUE_REJECT_BACK_REASON", "COMPANY_BACK")).thenReturn(List.of(
                new OrderClosing.Option(6, "无救援车或无技师"), new OrderClosing.Option(4, "其它")));
        tasks = mock(TaskService.class);
        RestTemplate http = mock(RestTemplate.class);
        when(http.exchange(eq("https://sos.example/api/rms/supplierBack"), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class)))
                .thenAnswer(inv -> {
                    HttpEntity<?> req = inv.getArgument(2);
                    Map<String, Object> body = (Map<String, Object>) req.getBody();
                    posted.add(new Object[]{req.getHeaders().getFirst("esb-token"), body});
                    return ResponseEntity.ok((Map) onSubmit.apply((String) body.get("caseId")));
                });
        service = new SupplierReturn(orders, suppliers, closing, tasks, http, "https://sos.example", 0);
        order(CASE, 10, "已派单，等待救援", 1057, "测试救援");
    }

    private void order(String id, int status, String name, Integer org, String orgName) {
        Map<String, Object> o = new HashMap<>();
        o.put("caseId", id);
        o.put("caseStatus", status);
        o.put("caseStatusName", name);
        o.put("caseToOrgId", org);
        o.put("caseToOrgName", orgName);
        platform.put(id, o);
    }

    private SupplierReturn.Plan plan() {
        return service.plan(CASE, false, null, null, null);
    }

    private String refused(boolean rejectOnly, String company) {
        String msg = assertThrows(IllegalStateException.class, () -> service.plan(CASE, rejectOnly, company, null, null)).getMessage();
        assertTrue(posted.isEmpty());
        return msg;
    }

    @ParameterizedTest
    @CsvSource({"10, 已派单, 拒绝", "20, 供应商已签收, 退回"})
    void theOrderStatusDecidesTheVerbAndTheCompanysOwnAccountSubmits(int status, String name, String verb) {
        order(CASE, status, name, 1057, "测试救援");
        SupplierReturn.Plan plan = service.plan(CASE, false, "1057", null, "师傅没空");
        assertEquals("供应商" + verb + " " + CASE, plan.title());
        assertTrue(plan.summary().contains("用「测试救援（1057）」自己的调度账号" + verb), plan.summary());
        assertTrue(plan.summary().contains("原因：其它；备注：师傅没空"), plan.summary());
        assertTrue(posted.isEmpty(), "预检不能提交");

        String done = String.valueOf(service.run(plan).get("done"));

        assertEquals(1, posted.size());
        assertEquals("token-1057", posted.get(0)[0]);
        assertEquals(Map.of("caseId", CASE, "handleReason", "4", "remark", "师傅没空", "dataTransMethod", 0, "cancelType", 0), posted.get(0)[1]);
        assertTrue(done.contains("已" + verb + "这单") && done.contains("平台现在是「未派单」（0）"), done);
    }

    @Test
    void afterTheReturnItSaysWhichCompanyGotTheOrderNext() {
        onSubmit = id -> {
            order(id, 10, "已派单", 1030, "三盟");
            return Map.of("retCode", 1);
        };
        String done = String.valueOf(service.run(plan()).get("done"));
        assertTrue(done.contains("在「三盟（1030）」手里"), done);
        assertFalse(done.contains("还没看到变化"), done);
    }

    @Test
    void ordersTheSupplierCannotPushBackAreRefusedWithTheReason() {
        order(CASE, 0, "未派单", null, null);
        assertTrue(refused(false, null).contains("没派给救援公司"));
        order(CASE, 36, "已完成", 1057, "测试救援");
        assertTrue(refused(false, null).contains("return_cost"));
        order(CASE, 35, "救援失败", 1057, "测试救援");
        assertTrue(refused(false, null).contains("救援失败"));
        order(CASE, 20, "供应商已签收", 1057, "测试救援");
        assertTrue(refused(true, null).contains("现在只能退回"));
        assertTrue(refused(false, "1030").contains("现在在「测试救援（1057）」手里"));
        assertTrue(refused(false, "三盟").contains("不是「三盟」"));
        platform.get(CASE).put("policyClauseFlag", 32);
        assertTrue(refused(false, null).contains("自有订单"));
        order(CASE, 10, "已派单", 2114, "重庆同协");
        assertTrue(refused(false, null).contains("EXTERNAL_RESCUE_SUPPLIER_ACCOUNTS"));
    }

    @Test
    void withoutAnOtherReasonTheUserHasToPickOne() {
        when(closing.dict("RESCUE_REJECT_BACK_REASON", "COMPANY_BACK")).thenReturn(List.of(new OrderClosing.Option(3, "无车可派")));
        assertTrue(refused(false, null).contains("3 无车可派"));
        assertEquals(3, service.plan(CASE, false, null, "无车", null).reason().key());
        assertThrows(IllegalArgumentException.class, () -> service.plan(CASE, false, null, "下雨", null));
    }

    private void dispatched(int taskStatus) {
        order(CASE, 22, "供应商已调度", 1057, "测试救援");
        when(closing.currentTask(CASE)).thenReturn(new OrderClosing.RescueTask("W1", "胡伟", taskStatus));
        when(closing.plan(OrderClosing.Kind.CANCEL_TASK, CASE, null, null)).thenReturn(new OrderClosing.Plan(
                OrderClosing.Kind.CANCEL_TASK, CASE, "供应商已调度", "W1", "胡伟", null, null, List.of("TASK_1")));
    }

    @Test
    void aDispatchedTechnicianIsRecalledFirst() {
        dispatched(22);
        SupplierReturn.Plan plan = plan();
        assertTrue(plan.summary().contains("先撤回技师 胡伟") && plan.summary().contains("TASK_1"), plan.summary());
        when(closing.run(any())).thenAnswer(inv -> {
            assertTrue(posted.isEmpty(), "先撤回，再退回");
            order(CASE, 20, "供应商已签收", 1057, "测试救援");
            return Map.of("done", List.of("ok"));
        });
        String done = String.valueOf(service.run(plan).get("done"));
        assertEquals(1, posted.size());
        assertTrue(done.contains("已撤回技师 胡伟") && done.contains("已退回这单"), done);
    }

    @Test
    void ifTheRecallDidNotTakeEffectNothingIsSubmittedAndTheUserIsTold() {
        dispatched(22);
        SupplierReturn.Plan plan = plan();
        String msg = assertThrows(IllegalStateException.class, () -> service.run(plan)).getMessage();
        assertTrue(msg.contains("技师已撤回") && msg.contains("没有继续退回"), msg);
        assertTrue(posted.isEmpty());
    }

    @Test
    void onceTheTechnicianArrivedTheSupplierCannotReturn() {
        dispatched(32);
        assertTrue(refused(false, null).contains("已经到达"));
        verify(closing, never()).run(any());
    }

    @Test
    void whenTheOrderChangedAfterTheCardNothingIsDone() {
        SupplierReturn.Plan plan = plan();
        order(CASE, 20, "供应商已签收", 1057, "测试救援");
        assertTrue(assertThrows(IllegalStateException.class, () -> service.run(plan)).getMessage().contains("状态变了"));
        assertTrue(posted.isEmpty());
    }

    @Test
    void aPlatformRefusalIsReported() {
        onSubmit = id -> Map.of("retCode", 99, "retMsg", "您无权操作此订单");
        String msg = assertThrows(IllegalStateException.class, () -> service.run(plan())).getMessage();
        assertTrue(msg.contains("被平台拒绝 [99] 您无权操作此订单"), msg);
    }

    @Test
    void withoutAnAnswerTheOrderDecidesAndNothingIsSentTwice() {
        onSubmit = id -> {
            throw new ResourceAccessException("Read timed out");
        };
        String msg = assertThrows(IllegalStateException.class, () -> service.run(plan())).getMessage();
        assertTrue(msg.contains("没收到平台的回答") && msg.contains("没有重发"), msg);
        assertEquals(1, posted.size());

        onSubmit = id -> {
            order(id, 0, "未派单", null, null);
            throw new ResourceAccessException("Read timed out");
        };
        assertTrue(String.valueOf(service.run(plan()).get("done")).contains("已拒绝这单"));
        assertEquals(2, posted.size());
    }

    @Test
    void withoutAnAnswerANewReturnTimeProvesItWorkedEvenIfThePlatformSentItBackToTheSameCompany() {
        onSubmit = id -> {
            platform.get(id).put("caseBackTime", "2026-12-30 13:58:03");
            throw new ResourceAccessException("Read timed out");
        };
        assertTrue(String.valueOf(service.run(plan()).get("done")).contains("已拒绝这单"));
        // 以前退回过、这次没生效：旧的退回时间不算
        onSubmit = id -> {
            throw new ResourceAccessException("Read timed out");
        };
        assertTrue(assertThrows(IllegalStateException.class, () -> service.run(plan())).getMessage().contains("没收到平台的回答"));
    }

    @Test
    void severalOrdersGoOnOneCardAndOneFailureDoesNotStopTheRest() {
        order(CASE2, 20, "供应商已签收", 1057, "测试救援");
        SupplierReturn.Batch batch = service.planMany(List.of(CASE, "2612300000009", CASE2), false, null, null, null);
        assertEquals(2, batch.plans().size());
        assertTrue(batch.skipped().get(0).startsWith("2612300000009："), batch.summary());
        assertTrue(batch.summary().contains(CASE + "（已派单，等待救援）：测试救援（1057） 拒绝"), batch.summary());
        var ok = onSubmit;
        onSubmit = id -> id.equals(CASE) ? Map.of("retCode", 99, "retMsg", "不行") : ok.apply(id);
        Map<String, Object> out = service.runMany(batch);
        assertEquals(1, out.get("ok"));
        assertEquals(1, out.get("failed"));
        assertNull(platform.get(CASE2).get("caseToOrgId"));
        assertThrows(IllegalArgumentException.class, () -> service.planMany(java.util.Collections.nCopies(11, CASE), false, null, null, null));
    }
}
