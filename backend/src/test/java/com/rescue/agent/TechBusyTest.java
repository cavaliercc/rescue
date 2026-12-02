package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TechBusyTest {

    @Test
    @SuppressWarnings("unchecked")
    void findsTheOrderThatKeepsATechnicianBusyAndIgnoresFinishedOrUnsignedTasks() {
        ExternalOrderController orders = mock(ExternalOrderController.class);
        OrderSimulation sim = mock(OrderSimulation.class);
        TaskService tasks = mock(TaskService.class);
        OrderSimulation.Tech huT = new OrderSimulation.Tech("hu", "101", "胡伟", "t");
        OrderSimulation.Tech chenT = new OrderSimulation.Tech("chen", "102", "陈", "t");
        when(sim.techOf("hu")).thenReturn(huT);
        when(sim.techOf("chen")).thenReturn(chenT);
        when(sim.candidates()).thenReturn(List.of(huT, chenT));
        when(tasks.activeTaskIds(anyString(), isNull())).thenReturn(List.of());
        when(tasks.activeTaskIds(isNull(), anyString())).thenReturn(List.of());
        when(orders.queryOrderManage(anyMap())).thenReturn(ApiResponse.ok(Map.of("list", List.of(
                Map.of("caseId", "A", "caseStatus", 25, "caseStatusName", "救援中", "rescueCategoryName", "拖车"),
                Map.of("caseId", "B", "caseStatus", 22, "caseStatusName", "供应商已调度", "rescueCategoryName", "搭电"),
                Map.of("caseId", "C", "caseStatus", 36, "caseStatusName", "已完成", "rescueCategoryName", "搭电"),
                Map.of("caseId", "D", "caseStatus", 20, "caseStatusName", "供应商已签收", "rescueCategoryName", "拖车")))));
        when(orders.queryRescueTaskListByCaseId("A")).thenReturn(ApiResponse.ok(Map.of("list", List.of(
                Map.of("taskId", "WA", "taskStatus", 30, "dispatchJisId", "102", "jisSignTime", "11:34")))));
        when(orders.queryRescueTaskListByCaseId("B")).thenReturn(ApiResponse.ok(Map.of("list", List.of(
                Map.of("taskId", "WB", "taskStatus", 22, "dispatchJisId", "101")))));
        when(orders.queryRescueTaskListByCaseId("D")).thenReturn(ApiResponse.ok(Map.of("list", List.of(
                Map.of("taskId", "WD", "taskStatus", 44, "dispatchJisId", "102")))));
        TechBusy busy = new TechBusy(orders, sim, tasks);

        Map<String, Object> out = busy.check(null, 14);

        List<Map<String, Object>> techs = (List<Map<String, Object>>) out.get("techs");
        Map<String, Object> hu = techs.get(0), chen = techs.get(1);
        assertTrue((Boolean) hu.get("free"), "胡伟只有一单已派未签收，不挡");
        assertEquals(1, ((List<?>) hu.get("orders")).size());
        assertFalse((Boolean) chen.get("free"));
        assertTrue(String.valueOf(chen.get("summary")).contains("A"), String.valueOf(chen.get("summary")));
        assertEquals(1, ((List<?>) chen.get("orders")).size(), "44 已结束的任务不算");
        verify(orders, never()).queryRescueTaskListByCaseId("C");
        assertEquals("A", busy.blockingFor("102", 14).get(0).caseId());
        assertTrue(busy.blockingFor("101", 14).isEmpty());

        // 缓存之后 A 被空驶了：预检现查确认，不能拿旧缓存误拒
        when(orders.queryRescueTaskListByCaseId("A")).thenReturn(ApiResponse.ok(Map.of("list", List.of(
                Map.of("taskId", "WA", "taskStatus", 38, "dispatchJisId", "102")))));
        assertTrue(busy.blockingFor("102", 14).isEmpty(), "被占的结论要现查确认");
    }
}
