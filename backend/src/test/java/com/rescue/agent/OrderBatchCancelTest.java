package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.util.PlatformTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderBatchCancelTest {

    private OrderClosing closing;
    private ActionLog actionLog;
    private ExternalOrderController orders;
    private OrderBatchCancel batch;
    private final String today = PlatformTime.now().toLocalDate().toString();
    private final String yesterday = PlatformTime.now().toLocalDate().minusDays(1).toString();

    @BeforeEach
    void setUp() {
        closing = mock(OrderClosing.class);
        actionLog = mock(ActionLog.class);
        orders = mock(ExternalOrderController.class);
        batch = new OrderBatchCancel(closing, actionLog, orders);
    }

    private static OrderClosing.Plan plan(String id, String status, List<String> localTasks) {
        return new OrderClosing.Plan(OrderClosing.Kind.CANCEL_ORDER, id, status, null, null,
                new OrderClosing.Option(5, "重复报案"), "【AI助手】测试单取消", localTasks, null, new OrderClosing.Option(21, "误操作"));
    }

    private void cancellable(String id, String status, List<String> localTasks) {
        when(closing.plan(eq(OrderClosing.Kind.CANCEL_ORDER), eq(id), isNull(), isNull(), isNull())).thenReturn(plan(id, status, localTasks));
    }

    private static OrderBatchCancel.Params params(List<String> ids, String source, boolean includeRunning) {
        return new OrderBatchCancel.Params(ids, source, null, null, null, includeRunning, null, null, null);
    }

    @Test
    void byDefaultTakesTheOrdersTheAssistantCreatedTodayAndSkipsEndedOrRunningOnes() {
        when(actionLog.list(isNull(), eq("create_orders"), eq("done"), isNull(), anyInt(), anyInt())).thenReturn(Map.of(
                "persistent", true, "rows", List.of(
                        Map.of("createdAt", today + " 09:01:00", "result", "✓ 第 1 单（苏A1）订单号 2612020000001\n✓ 第 2 单（苏A2）订单号 2612020000002\n成功 2 单"),
                        Map.of("createdAt", today + " 08:00:00", "result", "{\"done\":[\"✓ 第 1 单（苏A3）订单号 2612020000003\"]}"),
                        Map.of("createdAt", yesterday + " 22:00:00", "result", "✓ 第 1 单（苏A9）订单号 2612010000009"))));
        cancellable("2612020000001", "未派单", List.of());
        when(closing.plan(eq(OrderClosing.Kind.CANCEL_ORDER), eq("2612020000002"), isNull(), isNull(), isNull()))
                .thenThrow(new IllegalStateException("订单 2612020000002 已是「已完成」，没什么可撤的"));
        cancellable("2612020000003", "救援中", List.of("TASK_9"));

        OrderBatchCancel.Plan plan = batch.plan(params(null, null, false));

        assertEquals(List.of("2612020000001"), plan.cancel().stream().map(OrderClosing.Plan::caseId).toList());
        assertEquals(2, plan.skipped().size());
        String card = plan.summary();
        assertTrue(card.contains("AI助手在 " + today), card);
        assertTrue(card.contains("2612020000002：已是「已完成」"), card);
        assertTrue(card.contains("2612020000003：本系统模拟 TASK_9"), card);
        verify(closing, never()).plan(any(), eq("2612010000009"), any(), any(), any());

        // 明确说包括在跑的
        assertEquals(2, batch.plan(params(null, "agent", true)).cancel().size());
    }

    @Test
    void oneFailureDoesNotStopTheRest() {
        cancellable("A0000000000001", "未派单", List.of());
        cancellable("A0000000000002", "已调度", List.of());
        cancellable("A0000000000003", "已派单", List.of());
        OrderBatchCancel.Plan plan = new OrderBatchCancel.Plan("x",
                List.of(plan("1", "未派单", List.of()), plan("2", "已调度", List.of()), plan("3", "已派单", List.of())), List.of(), false);
        when(closing.run(any())).thenAnswer(inv -> {
            OrderClosing.Plan p = inv.getArgument(0);
            if (p.caseId().equals("2")) throw new IllegalStateException("平台回：该订单状态已变更");
            return Map.of("done", List.of("平台已取消订单", "平台现在是「已取消」（40）"));
        });

        Map<String, Object> out = batch.run(plan);

        assertEquals(List.of("1", "3"), out.get("cancelled"));
        assertEquals(List.of("2"), out.get("failed"));
        assertTrue(String.valueOf(out.get("done")).contains("✗ 2：平台回：该订单状态已变更"), String.valueOf(out.get("done")));
        assertTrue(String.valueOf(out.get("done")).contains("✓ 1：平台现在是「已取消」（40）"));
    }

    @Test
    void platformSourceSkipsEndedOrdersAndOtherSources() {
        when(orders.queryOrderManage(anyMap())).thenReturn(ApiResponse.ok(Map.of("list", List.of(
                Map.of("caseId", "1", "caseStatus", 0, "caseFromOrgId", 1069),
                Map.of("caseId", "2", "caseStatus", 36, "caseFromOrgId", 1069),
                Map.of("caseId", "3", "caseStatus", 22, "caseFromOrgId", 134)))));
        cancellable("1", "未派单", List.of());

        OrderBatchCancel.Plan plan = batch.plan(new OrderBatchCancel.Params(null, "platform", today, today, 1069,
                false, null, null, null));

        assertEquals(List.of("1"), plan.cancel().stream().map(OrderClosing.Plan::caseId).toList());
        assertTrue(plan.skipped().isEmpty());
        assertTrue(plan.summary().contains("来源机构 1069"), plan.summary());
    }

    @Test
    void nothingToCancelIsSaidPlainly() {
        when(closing.plan(eq(OrderClosing.Kind.CANCEL_ORDER), eq("2612020000005"), isNull(), isNull(), isNull()))
                .thenThrow(new IllegalStateException("订单 2612020000005 已是「已取消」，没什么可撤的"));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> batch.plan(params(List.of("2612020000005"), null, false)));
        assertTrue(e.getMessage().contains("没有可取消的单"), e.getMessage());

        when(closing.plan(eq(OrderClosing.Kind.CANCEL_ORDER), eq("2612020000006"), eq("乱写"), isNull(), isNull()))
                .thenThrow(new IllegalArgumentException("没有这个取消原因「乱写」"));
        assertThrows(IllegalArgumentException.class, () -> batch.plan(new OrderBatchCancel.Params(List.of("2612020000006"),
                null, null, null, null, false, "乱写", null, null)), "原因写错整批报错");
    }
}
