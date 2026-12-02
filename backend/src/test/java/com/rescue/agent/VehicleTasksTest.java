package com.rescue.agent;

import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VehicleTasksTest {

    private RestTemplate http;
    private VehicleTasks fast;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        http = mock(RestTemplate.class);
        ExternalCaller caller = mock(ExternalCaller.class);
        when(caller.call(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("op"));
        when(http.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            Map<String, Object> resp;
            if (url.endsWith("/queryBindVehJis/1057")) {
                resp = Map.of("retCode", 1, "list", List.of(
                        Map.of("vehId", 879, "vehNo", "苏A88888", "jisId", "18110199000001", "jisName", "胡伟"),
                        Map.of("vehId", 873, "vehNo", "苏A28N39", "jisId", "23090182000001", "jisName", "陈123456")));
            } else if (url.endsWith("/vehTaskList/879")) {
                resp = Map.of("retCode", 1, "taskList", List.of(
                        Map.of("caseId", "2611242700006", "caseStatus", 22, "statusDesc", "供应商已调度(已调度)", "rescueCategoryDesc", "拖车",
                                "jisId", "18110199000001", "taskStatus", 22),
                        Map.of("caseId", "X", "caseStatus", 25, "statusDesc", "救援中", "rescueCategoryDesc", "搭电",
                                "jisId", "18110199000001", "taskStatus", 32)));
            } else if (url.endsWith("/vehTaskList/873")) {
                resp = Map.of("retCode", 4098, "retMsg", "未查询到满足条件的数据", "taskList", List.of());
            } else {
                resp = Map.of("retCode", -1, "retMsg", "boom");
            }
            return ResponseEntity.ok((Map) resp);
        });
        fast = new VehicleTasks(caller, http, "https://sos.example", 1057);
    }

    @Test
    void readsTheTechniciansCarAndItsCurrentTasks() {
        List<VehicleTasks.VehTask> hu = fast.tasksOf("18110199000001");
        assertEquals(2, hu.size());
        assertEquals("2611242700006", hu.get(0).caseId());
        assertEquals(32, hu.get(1).taskStatus());
        assertTrue(fast.tasksOf("23090182000001").isEmpty(), "4098 = 车上没任务，不是查询失败");
        assertNull(fast.tasksOf("19021999000001"), "没绑车：快路查不了");
    }

    @Test
    void techBusyUsesTheFastPathAndOnlyScansWhenItCannot() {
        ExternalOrderController orders = mock(ExternalOrderController.class);
        OrderSimulation sim = mock(OrderSimulation.class);
        TaskService tasks = mock(TaskService.class);
        OrderSimulation.Tech huT = new OrderSimulation.Tech("hu", "18110199000001", "胡伟", "t");
        OrderSimulation.Tech chenT = new OrderSimulation.Tech("chen", "23090182000001", "陈123456", "t");
        when(sim.techOf("hu")).thenReturn(huT);
        when(sim.techOf("chen")).thenReturn(chenT);
        when(sim.candidates()).thenReturn(List.of(huT, chenT));
        when(tasks.activeTaskIds(anyString(), isNull())).thenReturn(List.of());
        when(tasks.activeTaskIds(isNull(), anyString())).thenReturn(List.of());
        TechBusy busy = new TechBusy(orders, sim, tasks, fast);

        List<TechBusy.Holding> blocking = busy.blockingFor("18110199000001", 14);
        assertEquals(List.of("X"), blocking.stream().map(TechBusy.Holding::caseId).toList(), "只有到达(32)的算占着，22 不算");
        assertTrue(busy.blockingFor("23090182000001", 14).isEmpty());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> techs = (List<Map<String, Object>>) busy.check(null, 14).get("techs");
        assertFalse((Boolean) techs.get(0).get("free"));
        assertTrue((Boolean) techs.get(1).get("free"));
        verify(orders, never()).queryOrderManage(anyMap());

        // 没绑车的技师：退回扫描
        when(orders.queryOrderManage(anyMap())).thenReturn(com.rescue.dto.ApiResponse.ok(Map.of("list", List.of())));
        busy.blockingFor("19021999000001", 14);
        verify(orders).queryOrderManage(anyMap());
    }
}
