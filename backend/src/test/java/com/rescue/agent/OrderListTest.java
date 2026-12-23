package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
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

/** 假平台和真平台一样：按状态区间筛、新单在前、totalNum 是准确总数 */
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
            int lo = (int) b.getOrDefault("beginCaseStatus", Integer.MIN_VALUE), hi = (int) b.getOrDefault("endCaseStatus", Integer.MAX_VALUE);
            List<Map<String, Object>> hit = platform.stream().filter(o -> (int) o.get("caseStatus") >= lo && (int) o.get("caseStatus") <= hi)
                    .sorted(Comparator.comparing((Map<String, Object> o) -> (String) o.get("caseReptTime")).reversed()).toList();
            int from = Math.min((int) b.get("startRow"), hit.size());
            int to = Math.min(from + (int) b.get("maxSize"), hit.size());
            return ApiResponse.ok(Map.of("list", new ArrayList<>(hit.subList(from, to)), "totalNum", hit.size()));
        });
    }

    /** 越晚加的报案时间越早（排在越后面） */
    private void add(int n, int status) {
        for (int i = 0; i < n; i++) {
            platform.add(Map.of("caseId", String.valueOf(platform.size()), "caseStatus", status, "extra", "x",
                    "caseReptTime", "2026-12-22 " + String.format("%06d", 900_000 - platform.size())));
        }
    }

    private static OrderList.Query q(Set<Integer> statuses, boolean countOnly, int page, int size) {
        return new OrderList.Query("2026-12-15", "2026-12-22", null, statuses, countOnly, page, size);
    }

    private static Map<String, Object> order(int id, int status) {
        return Map.of("caseId", String.valueOf(id), "caseStatus", status);
    }

    @Test
    void thePlatformFiltersByStatusSoOnlyTheRequestedPageIsRead() {
        add(9000, 36);
        add(3, 0);

        Map<String, Object> out = list.run(q(Set.of(0), false, 1, 2));

        assertEquals(9003, out.get("total"));
        assertEquals(3, out.get("matched"));
        assertEquals(2, out.get("count"));
        assertEquals(true, out.get("hasMore"));
        assertEquals(List.of(order(9000, 0), order(9001, 0)), out.get("rows"));
        assertTrue(bodies.stream().allMatch(b -> (int) b.get("maxSize") <= 2), "不把整个范围翻一遍");
        Map<String, Object> second = list.run(q(Set.of(0), false, 2, 2));
        assertEquals(List.of(order(9002, 0)), second.get("rows"));
        assertEquals(false, second.get("hasMore"));
    }

    @Test
    void countOnlyGivesTheNumbersPerStatus() {
        add(2, 36);
        add(1, 40);
        Map<String, Object> out = list.run(q(Set.of(), true, 1, 20));
        assertEquals(3, out.get("total"));
        assertEquals(List.of(Map.of("caseStatus", 36, "name", "已完成", "count", 2), Map.of("caseStatus", 40, "name", "已取消", "count", 1)),
                out.get("byStatus"));
        assertFalse(out.containsKey("rows"));
    }

    @Test
    void aStatusNobodyHasSeenYetIsStillCounted() {
        add(1, 36);
        add(2, 99);
        assertEquals(List.of(Map.of("caseStatus", 36, "name", "已完成", "count", 1), Map.of("name", "其他状态", "count", 2)),
                list.run(q(Set.of(), true, 1, 20)).get("byStatus"));
    }

    @Test
    void neighbouringStatusesAreOneQuery() {
        assertEquals(List.of(new OrderList.Range(0, 25)), OrderList.ranges(Set.of(25, 0, 10, 22, 20)));
        assertEquals(List.of(new OrderList.Range(36, 38)), OrderList.ranges(Set.of(36, 38)));
        assertEquals(List.of(new OrderList.Range(0, 0), new OrderList.Range(36, 36), new OrderList.Range(40, 40)), OrderList.ranges(Set.of(0, 36, 40)));
    }

    @Test
    void statusesThatAreNotNeighboursAreMergedNewestFirst() {
        add(1, 40);
        add(1, 36);
        add(1, 0);
        add(1, 40);
        add(1, 0);
        Map<String, Object> first = list.run(q(Set.of(0, 40), false, 1, 3));
        assertEquals(List.of(order(0, 40), order(2, 0), order(3, 40)), first.get("rows"));
        assertEquals(4, first.get("matched"));
        assertEquals(true, first.get("hasMore"));
        Map<String, Object> second = list.run(q(Set.of(0, 40), false, 2, 3));
        assertEquals(List.of(order(4, 0)), second.get("rows"));
        assertEquals(false, second.get("hasMore"));
    }

    @Test
    void withoutAFilterOnlyTheRequestedPageIsFetched() {
        add(45, 36);
        Map<String, Object> out = list.run(q(Set.of(), false, 3, 20));
        verify(orders, times(1)).queryOrderManage(anyMap());
        assertEquals(40, bodies.get(0).get("startRow"));
        assertEquals(45, out.get("total"));
        assertEquals(5, out.get("count"));
        assertEquals(false, out.get("hasMore"));
    }

    @Test
    void aDayWithoutOrdersIsZeroNotAnError() {
        Map<String, Object> out = list.run(q(Set.of(0), false, 1, 20));
        assertEquals(0, out.get("total"));
        assertEquals(0, out.get("matched"));
        assertEquals(List.of(), out.get("rows"));
        assertEquals(List.of(), out.get("byStatus"));
    }

    @Test
    void statusesAcceptCodesAndNamesButRefuseUnknownOnes() {
        assertEquals(Set.of(0, 10, 22, 35), OrderList.statuses(List.of("0", "已派单", "供应商已调度", "救援失败")));
        assertThrows(IllegalArgumentException.class, () -> OrderList.statuses(List.of("奇怪")));
        assertThrows(IllegalArgumentException.class, () -> OrderList.statuses(List.of("99")), "不能悄悄当成「没有这种单」");
    }
}
