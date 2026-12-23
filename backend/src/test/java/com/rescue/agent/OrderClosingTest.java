package com.rescue.agent;

import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderClosingTest {

    private static final String CASE = "2611300000009";

    private ExternalOrderController orders;
    private TaskService tasks;
    private OrderClosing closing;
    /** 发给平台的每个写请求：url → body */
    private final List<Object[]> posted = new ArrayList<>();
    private Map<String, Object> writeResponse = Map.of("retCode", 1, "retMsg", "Operate Successful!");

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        orders = mock(ExternalOrderController.class);
        tasks = mock(TaskService.class);
        RestTemplate http = mock(RestTemplate.class);
        ExternalCaller caller = mock(ExternalCaller.class);
        when(caller.call(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("op-token"));
        when(caller.callAsCustomerService(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("cs-token"));
        when(http.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            Object body = ((HttpEntity<?>) inv.getArgument(2)).getBody();
            Map<String, Object> resp;
            if (url.contains("/getSubDictItemList/AGENT_CANCEL_REASON/5")) {
                resp = Map.of("retCode", 1, "list", List.of(Map.of("key", "20", "label", "其他平台重复录单"), Map.of("key", "21", "label", "误操作")));
            } else if (url.contains("/getSubDictItemList/")) {
                resp = Map.of("retCode", 4098, "retMsg", "未查询到满足条件的数据");
            } else if (url.endsWith("/getDictItemList") && body instanceof Map<?, ?> m && "AGENT_CANCEL_REASON#0".equals(m.get("dictType"))) {
                resp = Map.of("retCode", 1, "list", List.of(Map.of("key", "5", "label", "重复报案"), Map.of("key", "6", "label", "费用问题")));
            } else if (url.endsWith("/getDictItemList") && body instanceof Map<?, ?> m && OrderClosing.RETRACT_REASON_DICT.equals(m.get("dictType"))) {
                resp = Map.of("retCode", 1, "list", List.of(Map.of("key", "1", "label", "联系不上服务商"), Map.of("key", "99", "label", "其他")));
            } else if (url.endsWith("/getDictItemList")) {
                resp = Map.of("retCode", 1, "list", List.of(Map.of("key", "1", "label", "用户取消"), Map.of("key", "11", "label", "救援不成功")));
            } else {
                posted.add(new Object[]{url, body, ((HttpEntity<?>) inv.getArgument(2)).getHeaders().getFirst("esb-token")});
                resp = writeResponse;
            }
            return ResponseEntity.ok((Map) resp);
        });
        closing = new OrderClosing(orders, caller, http, tasks, "https://sos.example");
        order(25, "救援中");
        // 代理真实回的形状：{retCode, list:[{taskId, taskStatus, dispatchJisName}]}；已取消的旧任务（40）要跳过
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 1, "list", List.of(
                Map.of("taskId", "W_old", "taskStatus", 40, "dispatchJisName", "陈"),
                Map.of("taskId", "W9", "taskStatus", 22, "dispatchJisName", "胡伟")))));
        when(tasks.activeTaskIds(eq(CASE), isNull())).thenReturn(List.of("TASK_9"));
    }

    private void order(int status, String name) {
        Map<String, Object> o = new HashMap<>();
        o.put("caseId", CASE);
        o.put("caseStatus", status);
        o.put("caseStatusName", name);
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
    }

    @Test
    @SuppressWarnings("unchecked")
    void cancellingTheTaskRecallsTheTechnicianAndStopsTheLocalSimulation() {
        OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.CANCEL_TASK, CASE, null, null);
        assertTrue(plan.summary().contains("取消救援任务 W9，把技师 胡伟 撤回"), plan.summary());
        assertTrue(plan.summary().contains("TASK_9"));

        Map<String, Object> out = closing.run(plan);

        assertEquals("https://sos.example/api/rms/taskCancel", posted.get(0)[0]);
        Map<String, Object> body = (Map<String, Object>) posted.get(0)[1];
        assertEquals(Map.of("caseId", CASE, "taskId", "W9"), body);
        verify(tasks).stop("TASK_9");
        assertTrue(String.valueOf(out.get("done")).contains("平台已取消救援任务"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyRunMarksTheRescueTaskWithTheChosenReason() {
        OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.EMPTY, CASE, "救援不成功", null);
        assertTrue(plan.summary().contains("救援任务 W9"));

        closing.run(plan);

        assertEquals("https://sos.example/api/rms/jisEmptyDriver", posted.get(0)[0]);
        Map<String, Object> body = (Map<String, Object>) posted.get(0)[1];
        assertEquals("W9", body.get("taskId"));
        assertEquals("jisEmptyDriver", body.get("jsStatue"));
        assertEquals("11", body.get("handleReason"));
        assertEquals(0, body.get("dataTransMethod"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> closing.plan(OrderClosing.Kind.EMPTY, CASE, "下雨", null));
        assertTrue(e.getMessage().contains("1 用户取消"), e.getMessage());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retractingTakesTheOrderBackEvenAfterTheTechnicianArrived() {
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 1, "list", List.of(
                Map.of("taskId", "W9", "taskStatus", 32, "dispatchJisName", "胡伟")))));
        Map<String, Object> o = new HashMap<>(orders.queryOrder(CASE).getData());
        o.put("caseToOrgId", 1057);
        o.put("caseToOrgName", "123");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));

        OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.RETRACT, CASE, null, null);
        assertEquals(99, plan.reason().key(), "默认原因「其他」");
        assertTrue(plan.summary().contains("从「123（1057）」收回") && plan.summary().contains("W9（技师 胡伟）会一起取消"), plan.summary());

        Map<String, Object> out = closing.run(plan);
        Object[] call = posted.get(0);
        assertTrue(((String) call[0]).endsWith("/api/rms/retractToAgent"));
        Map<String, Object> body = (Map<String, Object>) call[1];
        assertEquals(99, body.get("handleReason"));
        assertEquals(CASE, body.get("caseId"));
        assertFalse(body.containsKey("taskId"));
        verify(tasks).stop("TASK_9");
        assertTrue(String.valueOf(out.get("done")).contains("已一起取消"), String.valueOf(out.get("done")));

        order(0, "未派单");
        assertThrows(IllegalStateException.class, () -> closing.plan(OrderClosing.Kind.RETRACT, CASE, null, null), "没派过不用收");
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 1, "list", List.of())));
        order(10, "已派单，等待救援");
        assertTrue(closing.plan(OrderClosing.Kind.RETRACT, CASE, "联系不上", null).summary().contains("还没派技师"));
    }

    /** 报备页面「取消这批测试单」：整批确认过了，不再逐单出确认卡、也不重复查一遍订单 */
    @Test
    @SuppressWarnings("unchecked")
    void cancelNowSendsTheSameRequestWithoutACard() {
        order(10, "已派单，等待救援");
        Map<String, Object> order = orders.queryOrder(CASE).getData();
        order(40, "已取消");

        List<?> done = closing.cancelNow(CASE, order, "报备测试单取消");

        assertEquals(1, posted.size());
        assertTrue(((String) posted.get(0)[0]).endsWith("/api/rms/agentStaffCancel"));
        assertEquals("cs-token", posted.get(0)[2]);
        Map<String, Object> body = (Map<String, Object>) posted.get(0)[1];
        assertEquals("报备测试单取消", body.get("remark"));
        assertEquals(5, body.get("handleReason"));
        String last = String.valueOf(done.get(done.size() - 1));
        assertTrue(last.startsWith("平台现在是") && last.contains("（40）"), "最后一条是平台现在的状态，报备页面靠它判断取消成没成：" + last);

        order(36, "已完成");
        assertThrows(IllegalStateException.class, () -> closing.cancelNow(CASE, orders.queryOrder(CASE).getData(), "x"));
        assertEquals(1, posted.size(), "已经结束的不发");
    }

    @Test
    @SuppressWarnings("unchecked")
    void cancellingTheOrderGoesOutWithTheCustomerServiceToken() {
        OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.CANCEL_ORDER, CASE, null, null, null);
        assertEquals(5, plan.reason().key(), "默认重复报案");
        assertEquals(21, plan.subReason().key(), "默认误操作");
        assertTrue(plan.summary().contains("重复报案 / 误操作") && plan.summary().contains("W9（技师 胡伟）随订单一起结束"), plan.summary());

        Map<String, Object> out = closing.run(plan);
        Object[] call = posted.get(0);
        assertTrue(((String) call[0]).endsWith("/api/rms/agentStaffCancel"));
        assertEquals("cs-token", call[2], "坐席没有取消权限，必须用客服账号");
        Map<String, Object> body = (Map<String, Object>) call[1];
        assertEquals(5, body.get("handleReason"));
        assertEquals(21, body.get("handleSubReason"));
        assertEquals(0, body.get("cancelType"));
        assertEquals(0, body.get("dataTransMethod"));
        assertEquals("【AI助手】测试单取消", body.get("remark"));
        verify(tasks).stop("TASK_9");
        assertTrue(String.valueOf(out.get("done")).contains("平台已取消订单"), String.valueOf(out.get("done")));

        // 没有子原因的原因不带 handleSubReason；还没派技师的单也能取消
        posted.clear();
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 4098)));
        order(0, "未派单");
        OrderClosing.Plan fee = closing.plan(OrderClosing.Kind.CANCEL_ORDER, CASE, "费用", "客户嫌贵", null);
        assertNull(fee.subReason());
        assertTrue(fee.summary().contains("还没派技师"), fee.summary());
        closing.run(fee);
        Map<String, Object> feeBody = (Map<String, Object>) posted.get(0)[1];
        assertEquals(6, feeBody.get("handleReason"));
        assertFalse(feeBody.containsKey("handleSubReason"));
        assertEquals("客户嫌贵", feeBody.get("remark"));

        IllegalArgumentException bad = assertThrows(IllegalArgumentException.class,
                () -> closing.plan(OrderClosing.Kind.CANCEL_ORDER, CASE, "5", null, "下雨"));
        assertTrue(bad.getMessage().contains("21 误操作"), bad.getMessage());
        order(40, "已取消");
        assertThrows(IllegalStateException.class, () -> closing.plan(OrderClosing.Kind.CANCEL_ORDER, CASE, null, null, null));
    }

    @Test
    void refusesFinishedOrdersAndOrdersWithoutATechnician() {
        order(36, "已完成");
        assertThrows(IllegalStateException.class, () -> closing.plan(OrderClosing.Kind.CANCEL_TASK, CASE, null, null));
        order(10, "已派单，等待救援");
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 4098)));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> closing.plan(OrderClosing.Kind.EMPTY, CASE, null, null));
        assertTrue(e.getMessage().contains("cancel_order"), e.getMessage());
    }

    @Test
    void aTechnicianWhoHasArrivedCanOnlyBeReleasedByAnEmptyRun() {
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 1, "list", List.of(
                Map.of("taskId", "W9", "taskStatus", 32, "dispatchJisName", "胡伟")))));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> closing.plan(OrderClosing.Kind.CANCEL_TASK, CASE, null, null));
        assertTrue(e.getMessage().contains("empty_run"), e.getMessage());
        closing.plan(OrderClosing.Kind.EMPTY, CASE, null, null); // 空驶照常可以
    }

    @Test
    void aPlatformRejectionFailsAndLeavesTheLocalTaskRunning() {
        writeResponse = Map.of("retCode", -1, "retMsg", "任务状态不允许取消");
        OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.CANCEL_TASK, CASE, null, null);

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> closing.run(plan));
        assertTrue(e.getMessage().contains("任务状态不允许取消"));
        verify(tasks, never()).stop(anyString());
    }
}
