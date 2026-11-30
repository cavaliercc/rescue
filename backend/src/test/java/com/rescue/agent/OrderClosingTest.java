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
        when(http.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            Object body = ((HttpEntity<?>) inv.getArgument(2)).getBody();
            Map<String, Object> resp;
            if (url.endsWith("/getDictItemList")) {
                resp = Map.of("retCode", 1, "list", List.of(Map.of("key", "1", "label", "用户取消"), Map.of("key", "11", "label", "救援不成功")));
            } else {
                posted.add(new Object[]{url, body});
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
    void refusesFinishedOrdersAndOrdersWithoutATechnician() {
        order(36, "已完成");
        assertThrows(IllegalStateException.class, () -> closing.plan(OrderClosing.Kind.CANCEL_TASK, CASE, null, null));
        order(10, "已派单，等待救援");
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 4098)));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> closing.plan(OrderClosing.Kind.EMPTY, CASE, null, null));
        assertTrue(e.getMessage().contains("迪迪客服"), e.getMessage());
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
