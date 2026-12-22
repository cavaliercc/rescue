package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderListTest {

    private ExternalOrderController orders;
    private OrderList list;
    private final List<Map<String, Object>> platform = new ArrayList<>();
    private final List<Map<String, Object>> bodies = java.util.Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        list = new OrderList(orders, List.of("caseId", "caseStatus"));
        when(orders.queryOrderManage(anyMap())).thenAnswer(inv -> {
            Map<String, Object> b = inv.getArgument(0);
            bodies.add(b);
            int from = Math.min((int) b.get("startRow"), platform.size());
            int to = Math.min(from + (int) b.get("maxSize"), platform.size());
            return ApiResponse.ok(Map.of("list", new ArrayList<>(platform.subList(from, to)), "totalNum", platform.size()));
        });
    }

    private void add(int n, int status, String name) {
        for (int i = 0; i < n; i++) {
            platform.add(Map.of("caseId", String.valueOf(platform.size()), "caseStatus", status, "caseStatusName", name, "extra", "x"));
        }
    }

    private static OrderList.Query q(Set<Integer> statuses, boolean countOnly, int page, int size) {
        return new OrderList.Query("2026-12-15", "2026-12-22", null, statuses, countOnly, page, size);
    }

    @Test
    void theStatusFilterCoversTheWholeRangeNotJustTheFirstPage() {
        add(2700, 36, "已完成");
        add(3, 0, "未派单");

        Map<String, Object> out = list.run(q(Set.of(0), false, 1, 2));

        assertEquals(2703, out.get("total"));
        assertEquals(3, out.get("matched"));
        assertEquals(2, out.get("count"));
        assertEquals(true, out.get("hasMore"));
        assertEquals(List.of(Map.of("caseId", "2700", "caseStatus", 0), Map.of("caseId", "2701", "caseStatus", 0)), out.get("rows"));
        assertEquals(1, list.run(q(Set.of(0), false, 2, 2)).get("count"));
    }

    @Test
    void countOnlyGivesTheNumbersPerStatus() {
        add(2, 36, "已完成");
        add(1, 40, "已取消");
        Map<String, Object> out = list.run(q(Set.of(), true, 1, 20));
        assertEquals(List.of(Map.of("caseStatus", 36, "name", "已完成", "count", 2), Map.of("caseStatus", 40, "name", "已取消", "count", 1)),
                out.get("byStatus"));
        assertFalse(out.containsKey("rows"));
    }

    @Test
    void withoutAFilterOnlyTheRequestedPageIsFetched() {
        add(45, 36, "已完成");
        Map<String, Object> out = list.run(q(Set.of(), false, 3, 20));
        verify(orders, times(1)).queryOrderManage(anyMap());
        assertEquals(40, bodies.get(0).get("startRow"));
        assertEquals(45, out.get("total"));
        assertEquals(5, out.get("count"));
        assertEquals(false, out.get("hasMore"));
    }

    @Test
    void aRangeThatIsTooBigSaysItsNumbersAreIncomplete() {
        add(OrderList.MAX_SCAN + 1, 36, "已完成");
        assertTrue(String.valueOf(list.run(q(Set.of(), true, 1, 20)).get("warning")).contains("不是全部"));
    }

    @Test
    void statusesAcceptCodesAndNamesButRefuseUnknownOnes() {
        assertEquals(Set.of(0, 10, 22), OrderList.statuses(List.of("0", "已派单", "供应商已调度")));
        assertThrows(IllegalArgumentException.class, () -> OrderList.statuses(List.of("奇怪")));
    }
}
