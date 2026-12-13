package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrderCheckTest {

    private static final String CASE = "2612060000001";

    private ExternalOrderController orders;
    private TaskService tasks;
    private OrderAudit audit;
    private OrderCheck check;

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        tasks = mock(TaskService.class);
        audit = mock(OrderAudit.class);
        check = new OrderCheck(orders, tasks, audit);
        when(tasks.getStatus("T1")).thenReturn(new TaskService.TaskStatus());
        logs(0);
        pictures(12);
    }

    private void platform(int status, String name) {
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(Map.of("caseStatus", status, "caseStatusName", name)));
    }

    /** step：1 签收 2 到达 3 开始 4 完成 */
    private void flow(String state, int step, String stopAfter) {
        when(tasks.latestFlow(CASE)).thenReturn(new TaskService.FlowSnapshot("T1", CASE, "W1", "J1", "胡伟", state, "APP",
                true, true, step >= 1, step >= 2, step >= 3, step >= 4, stopAfter, 10, 20, 30));
    }

    private void pictures(int valid, String... missing) {
        when(audit.pictures(CASE)).thenReturn(new OrderAudit.Pictures(valid, List.of(missing)));
    }

    private void logs(int failed) {
        List<TaskService.ReportLog> list = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            TaskService.ReportLog l = new TaskService.ReportLog();
            l.setSuccess(i >= failed);
            list.add(l);
        }
        when(tasks.getLogs(eq("T1"), anyInt(), anyInt())).thenReturn(Map.of("logs", list));
    }

    @SuppressWarnings("unchecked")
    private static List<String> problems(Map<String, Object> out) {
        return (List<String>) out.get("problems");
    }

    @Test
    void aFinishedRunWithAllPhotosIsFine() {
        platform(36, "已完成");
        flow("completed", 4, null);
        Map<String, Object> out = check.check(CASE);
        assertEquals("正常", out.get("verdict"));
        assertTrue(problems(out).isEmpty(), String.valueOf(out));
        assertTrue(String.valueOf(out.get("details")).contains("照片：平台上有效 12 张"));
    }

    @Test
    void mismatchesMissingPhotosFailedReportsAndFlowErrorsAreProblems() {
        platform(25, "救援中");
        flow("completed", 4, null);
        pictures(8, "施救后照片", "车辆托运照片");
        logs(2);
        TaskService.TaskStatus st = new TaskService.TaskStatus();
        st.setFlowError("jisComplete 失败: [10001] 任务状态已变更");
        when(tasks.getStatus("T1")).thenReturn(st);

        Map<String, Object> out = check.check(CASE);
        assertEquals("有问题", out.get("verdict"));
        String p = String.valueOf(problems(out));
        assertTrue(p.contains("平台却是「救援中」"), p);
        assertTrue(p.contains("缺 2 种必拍照片：施救后照片、车辆托运照片"), p);
        assertTrue(p.contains("GPS 上报失败 2 次"), p);
        assertTrue(p.contains("任务状态已变更"), p);
    }

    @Test
    void stoppingWhereItWasToldIsNotAProblemButStoppingEarlyIs() {
        platform(25, "救援中");
        flow("completed", 2, "arrived");
        pictures(3, "施救后照片");
        Map<String, Object> out = check.check(CASE);
        assertEquals("正常", out.get("verdict"), String.valueOf(out));
        assertTrue(String.valueOf(out.get("details")).contains("后面步骤的照片本来就还没传"));

        flow("stopped", 1, null);
        out = check.check(CASE);
        assertEquals("有问题", out.get("verdict"));
        assertTrue(String.valueOf(problems(out)).contains("模拟没走完：停在「签收」"), String.valueOf(out));
    }

    @Test
    void aRunningSimulationIsReportedAsSuchAndOrdersWithoutOneAreStillChecked() {
        platform(25, "救援中");
        flow("running", 2, null);
        pictures(3, "施救后照片");
        assertEquals("还在跑", check.check(CASE).get("verdict"));

        when(tasks.latestFlow(CASE)).thenReturn(null);
        platform(36, "已完成");
        pictures(5, "施救后照片");
        Map<String, Object> out = check.check(CASE);
        assertEquals("有问题", out.get("verdict"), "平台已完成就该传齐");
        assertTrue(String.valueOf(out.get("details")).contains("本系统没有这单的模拟记录"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void severalOrdersAreCheckedTogetherAndOneThatCannotBeQueriedDoesNotStopTheRest() {
        platform(36, "已完成");
        flow("completed", 4, null);
        when(orders.queryOrder("2612060000002")).thenReturn(ApiResponse.fail("查询失败"));
        Map<String, Object> out = check.checkMany(List.of(CASE, "2612060000002"));
        assertEquals("共 2 单：正常 1 单，查询失败 1 单", out.get("summary"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("orders");
        assertEquals("正常", rows.get(0).get("verdict"));
        assertTrue(!rows.get(0).containsKey("details"), "批量不带明细");
        assertEquals("查询失败", rows.get(1).get("verdict"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> check.checkMany(java.util.Collections.nCopies(11, CASE)));
    }
}
