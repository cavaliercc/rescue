package com.rescue.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CreateThenTest {

    private final List<String> called = new ArrayList<>();
    private Map<String, Object> args;

    private BiFunction<String, Map<String, Object>, PendingActions.Proposal> tool(Object result) {
        return (name, a) -> {
            called.add(name);
            args = a;
            return new PendingActions.Proposal("t", "s", () -> result);
        };
    }

    private static OrderCreation.Result created(String... ids) {
        return new OrderCreation.Result(List.of(ids), ids.length, 0, List.of("✓ 第 1 单（苏A1）订单号 2612222700001"));
    }

    @Test
    void nothingToFollowMeansNull() {
        assertNull(CreateThen.of(null, null, List.of(), 0, null, 2));
    }

    @Test
    void followUpOptionsWithoutThenAreRefusedBeforeAnyOrderIsCreated() {
        assertThrows(IllegalArgumentException.class, () -> CreateThen.of(null, null, List.of("胡伟"), 0, null, 1));
        assertThrows(IllegalArgumentException.class, () -> CreateThen.of("dispatch", null, List.of(), 3, null, 1));
        assertThrows(IllegalArgumentException.class, () -> CreateThen.of("simulate", "鑫驰", List.of(), 0, null, 1));
        assertThrows(IllegalArgumentException.class, () -> CreateThen.of("simulate", null, List.of("胡伟"), 0, "arrived", 2));
        assertThrows(IllegalArgumentException.class, () -> CreateThen.of("settle", null, List.of(), 0, null, 1));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dispatchesAllCreatedOrdersInOneCall() {
        CreateThen t = CreateThen.of("dispatch", "1035", List.of(), 0, null, 2);
        Map<String, Object> out = t.run(created("1", "2"), tool(Map.of("done", List.of("已完成 2 / 2 单"))));

        assertEquals(List.of("dispatch_order"), called);
        assertEquals(Map.of("caseIds", List.of("1", "2"), "company", "1035"), args);
        assertEquals(List.of("1", "2"), out.get("caseIds"));
        List<String> done = (List<String>) out.get("done");
        assertTrue(done.get(0).contains("订单号 2612222700001"), "批量取消靠这句找单号，不能丢");
        assertTrue(done.contains("已完成 2 / 2 单"));
    }

    @Test
    void oneOrderUsesTheSingleSimulationAndTheTaskIdReachesThePage() {
        CreateThen t = CreateThen.of("simulate", null, List.of("胡伟"), 3, null, 1);
        Map<String, Object> out = t.run(created("1"), tool(new OrderSimulation.Result("TASK_1", "w", "胡伟", 9, 3, 5,
                false, true, true, List.of("已启动"))));

        assertEquals(List.of("simulate_order"), called);
        assertEquals("1", args.get("caseId"));
        assertEquals("胡伟", args.get("tech"));
        assertEquals(3.0, args.get("maxRouteKm"));
        assertEquals("TASK_1", out.get("taskId"));
    }

    @Test
    void severalOrdersUseTheBatchAndTheBatchIdReachesThePage() {
        CreateThen t = CreateThen.of("simulate", "1057", List.of(), 0, null, 3);
        Map<String, Object> out = t.run(created("1", "2"), tool(Map.of("batchId", "BATCH_1", "done", List.of("x"))));

        assertEquals(List.of("simulate_orders"), called);
        assertEquals(1057, args.get("rescueOrgId"));
        assertFalse(args.containsKey("techs"));
        assertEquals("BATCH_1", out.get("batchId"));
    }

    @Test
    void aFailedFollowUpKeepsTheCreatedOrdersInTheResult() {
        CreateThen t = CreateThen.of("dispatch", null, List.of(), 0, null, 1);
        Map<String, Object> out = t.run(created("1"), (n, a) -> {
            throw new IllegalStateException("平台没开通");
        });

        assertEquals(List.of("1"), out.get("caseIds"));
        assertEquals(false, out.get("followed"));
        assertTrue(String.valueOf(out.get("done")).contains("订单已经建好，但派单没成：平台没开通"), String.valueOf(out));
    }

    @Test
    void noCreatedOrderMeansNoFollowUp() {
        CreateThen t = CreateThen.of("dispatch", null, List.of(), 0, null, 1);
        t.run(new OrderCreation.Result(List.of(), 0, 1, List.of("✗ 失败")), tool(Map.of()));
        assertTrue(called.isEmpty());
    }
}
