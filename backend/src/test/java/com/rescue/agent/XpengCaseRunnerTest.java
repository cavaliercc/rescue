package com.rescue.agent;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.TaskService;
import com.rescue.service.XpengLink;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XpengCaseRunnerTest {

    private XpengOrders xpeng;
    private XpengLink link;
    private OrderSimulation sim;
    private OrderClosing closing;
    private TaskService tasks;
    private ExternalOrderController orders;
    private XpengCaseRunner runner;

    @BeforeEach
    void setUp() {
        xpeng = mock(XpengOrders.class);
        link = mock(XpengLink.class);
        sim = mock(OrderSimulation.class);
        closing = mock(OrderClosing.class);
        tasks = mock(TaskService.class);
        orders = mock(ExternalOrderController.class);
        runner = new XpengCaseRunner(xpeng, link, sim, closing, tasks, orders, JsonMapper.builderWithJackson2Defaults().build(), "/tmp/xpeng-test");
        runner.pollMs = 0;
        runner.settleMs = 0;
        runner.defaultWithinSec = 0;
    }

    // ── 用例文件 ──

    private static final Set<String> OPS = Set.of("create", "update", "xpCancel", "urge", "cancelOrder", "dispatch", "run",
            "awaitTasks", "sleep", "expectOrders", "expectStatus", "expectTask", "expectSame", "expectOrg", "expectLast");

    @Test
    void theGeneratedCasesOnlyUseKnownStepsAndProjects() {
        List<XpengCaseRunner.Case> cs = runner.cases();
        assertEquals(43, cs.size(), "测试用例表里「自动」的用例都在");
        Set<String> ids = new java.util.HashSet<>();
        for (XpengCaseRunner.Case c : cs) {
            assertTrue(ids.add(c.id()), "编号重复 " + c.id());
            assertFalse(c.steps().isEmpty(), c.id());
            assertEquals("create", c.steps().get(0).get("op"), c.id() + " 要先下单");
            for (Map<String, Object> st : c.steps()) {
                String op = String.valueOf(st.get("op"));
                assertTrue(OPS.contains(op), c.id() + " 不认识的步骤 " + op);
                if (st.get("order") != null) assertNotNull(OrderMock.categoryOf(String.valueOf(st.get("order"))), c.id() + " " + st);
                if (st.get("tech") != null) {
                    String tech = String.valueOf(st.get("tech"));
                    // 别家公司的技师（账号@机构号）在 .env 的 EXTERNAL_RESCUE_APP_TECHS 里配，单测里没有
                    assertTrue(OrderSimulation.TECHS.contains(tech) || tech.matches("[a-z0-9]+@\\d+"), c.id() + " " + st);
                }
                if (st.get("stop") != null) assertNotNull(OrderSimulation.normalizeStop(String.valueOf(st.get("stop"))), c.id());
                if (st.get("cats") != null) {
                    for (Integer cat : XpengCaseRunner.ints(st.get("cats"))) assertTrue(OrderMock.CATEGORIES.containsKey(cat), c.id() + " " + cat);
                }
            }
        }
    }

    @Test
    void casesAreSelectedByIdPrefixOrClarity() {
        assertEquals(43, runner.select(null).size());
        assertEquals(31, runner.select("明确").size(), "43 条里 12 条预期待澄清");
        List<XpengCaseRunner.Case> five = runner.select("XP-05");
        assertTrue(five.stream().allMatch(c -> c.id().startsWith("XP-05-")) && five.size() > 1);
        assertEquals(List.of("XP-01-002", "XP-09-001"), runner.select("09-001, XP-01-002").stream().map(XpengCaseRunner.Case::id).toList(),
                "按用例表顺序");
        assertThrows(IllegalArgumentException.class, () -> runner.select("XP-06-001"), "回传用例是人工的，不能自动跑");
    }

    // ── 执行 ──

    private static Map<String, Object> row(String caseId, int cat, int status) {
        Map<String, Object> m = new HashMap<>();
        m.put("caseId", caseId);
        m.put("rescueCategory", cat);
        m.put("rescueCategoryName", XpengOrders.names(List.of(cat)));
        m.put("caseStatus", status);
        m.put("caseStatusName", String.valueOf(status));
        return m;
    }

    private static XpengCaseRunner.Case kase(String id, List<String> pending, List<Map<String, Object>> steps) {
        return new XpengCaseRunner.Case(id, "拆单（下单）", "标题", "预期", pending, steps);
    }

    private XpengCaseRunner.CaseResult exec(XpengCaseRunner.Case c) {
        XpengCaseRunner.CaseResult r = new XpengCaseRunner.CaseResult(c);
        runner.execute(c, r, null);
        return r;
    }

    private void created(String workId, String... caseIds) {
        when(xpeng.run(any())).thenReturn(new XpengOrders.Result(workId, List.of(caseIds), List.of("拆单核对：✓")));
    }

    @Test
    void aSplitThatMatchesPassesAndTheGroupIsCancelledAfterwards() {
        created("W1", "A", "B");
        when(link.groupOrders("W1")).thenReturn(List.of(row("A", 1, 0), row("B", 3, 0)));
        XpengCaseRunner.Case c = kase("XP-01-002", List.of(), List.of(
                Map.of("op", "create", "cats", List.of(1, 3)),
                Map.of("op", "expectOrders", "count", 2, "cats", List.of(1, 3))));

        XpengCaseRunner.CaseResult r = exec(c);

        assertEquals("通过", r.verdict, r.lines.toString());
        assertEquals(List.of("W1"), r.workIds);
        verify(xpeng).planCancel(eq("W1"), isNull());
        verify(xpeng).runCancel(any());
    }

    @Test
    void aSplitThatDoesNotMatchFails() {
        created("W2", "A");
        when(link.groupOrders("W2")).thenReturn(List.of(row("A", 1, 0)));
        XpengCaseRunner.CaseResult r = exec(kase("XP-01-002", List.of(), List.of(
                Map.of("op", "create", "cats", List.of(1, 3)),
                Map.of("op", "expectOrders", "count", 2, "cats", List.of(1, 3)))));

        assertEquals("不通过", r.verdict);
        assertTrue(r.lines.stream().anyMatch(l -> l.startsWith("✗ 订单数：预期 2 张（拖车 + 搭电），实际 1 张（拖车）")), r.lines.toString());
    }

    @Test
    void aBrokenStepBlocksTheCaseAndStillCleansUp() {
        created("W3", "A", "B");
        when(link.groupOrders("W3")).thenReturn(List.of(row("A", 1, 0), row("B", 3, 0)));
        when(xpeng.planUpdate(anyString(), any(), any())).thenThrow(new IllegalStateException("小鹏变更项目被拒：[99] xx"));
        XpengCaseRunner.CaseResult r = exec(kase("XP-02-001", List.of(), List.of(
                Map.of("op", "create", "cats", List.of(1, 3)),
                Map.of("op", "update", "append", List.of(3, 2)),
                Map.of("op", "expectOrders", "count", 3))));

        assertEquals("阻塞", r.verdict);
        assertTrue(r.lines.stream().anyMatch(l -> l.contains("被拒：[99]")), r.lines.toString());
        assertFalse(r.lines.stream().anyMatch(l -> l.contains("订单数")), "出错后不再跑断言");
        verify(xpeng).runCancel(any());
    }

    @Test
    void whenTheXpengCancelLeavesOrdersOpenEachIsCancelledByCustomerService() {
        created("W4", "A", "B");
        when(link.groupOrders("W4")).thenReturn(List.of(row("A", 1, 0), row("B", 3, 0)));
        when(xpeng.runCancel(any())).thenThrow(new IllegalStateException("小鹏取消被拒"));
        XpengCaseRunner.CaseResult r = exec(kase("XP-01-002", List.of(), List.of(Map.of("op", "create", "cats", List.of(1, 3)))));

        verify(closing).plan(eq(OrderClosing.Kind.CANCEL_ORDER), eq("A"), any(), any(), any());
        verify(closing).plan(eq(OrderClosing.Kind.CANCEL_ORDER), eq("B"), any(), any(), any());
        assertTrue(r.lines.stream().anyMatch(l -> l.contains("收尾：取消了 2 张")), r.lines.toString());
    }

    @Test
    void casesAwaitingProductAnswersAreMarkedPendingEvenWhenAssertionsPass() {
        created("W5", "A");
        when(link.groupOrders("W5")).thenReturn(List.of(row("A", 1, 0)));
        XpengCaseRunner.CaseResult r = exec(kase("XP-01-006", List.of("Q3"), List.of(
                Map.of("op", "create", "cats", List.of(1, 1)),
                Map.of("op", "expectOrders", "count", 1))));

        assertEquals("待判定", r.verdict);
        assertTrue(r.lines.get(0).startsWith("【待判定 Q3】"), r.lines.get(0));
    }

    @Test
    void aLinkageCaseDispatchesRunsAndChecksTheSiblingsTask() {
        created("W6", "A", "B");
        when(link.groupOrders("W6")).thenReturn(List.of(row("A", 1, 22), row("B", 3, 22)));
        OrderSimulation.Result dispatched = new OrderSimulation.Result(null, "WB", "胡伟", 0, 0, 0, false, true, true, List.of("已调度"));
        OrderSimulation.Result ran = new OrderSimulation.Result("TASK_1", "WA", "胡伟", 6, 2, 1, true, true, true, List.of("已启动"));
        List<OrderSimulation.Params> sent = new ArrayList<>();
        when(sim.run(any(OrderSimulation.Params.class))).thenAnswer(inv -> {
            OrderSimulation.Params p = inv.getArgument(0);
            sent.add(p);
            return p.dispatchOnly() ? dispatched : ran;
        });
        TaskService.TaskStatus st = new TaskService.TaskStatus();
        st.setState(TaskService.TaskState.completed);
        st.setStopAfter("arrived");
        st.setSigned(true);
        st.setArrived(true);
        when(tasks.getStatus("TASK_1")).thenReturn(st);
        when(link.currentTask("B")).thenReturn(Map.of("taskStatus", 32));

        XpengCaseRunner.CaseResult r = exec(kase("XP-05-002", List.of(), List.of(
                Map.of("op", "create", "cats", List.of(1, 3)),
                Map.of("op", "dispatch", "order", "搭电", "tech", "hu"),
                Map.of("op", "run", "order", "拖车", "tech", "hu", "stop", "arrived", "wait", true),
                Map.of("op", "expectTask", "order", "搭电", "level", "arrived"))));

        assertEquals("通过", r.verdict, r.lines.toString());
        assertEquals("B", sent.get(0).caseId());
        assertEquals("dispatched", sent.get(0).stopAfter());
        assertEquals("A", sent.get(1).caseId());
        assertEquals("arrived", sent.get(1).stopAfter());
        assertEquals(2.0, sent.get(1).maxRouteKm(), "压短路线");
        assertTrue(r.lines.stream().anyMatch(l -> l.contains("实际 已到达")), r.lines.toString());
    }

    @Test
    void aSiblingThatShouldStayStillIsCheckedAfterTheHold() {
        created("W7", "A", "B");
        when(link.groupOrders("W7")).thenReturn(List.of(row("A", 1, 22), row("B", 3, 22)));
        when(link.currentTask("B")).thenReturn(Map.of("taskStatus", 30));
        XpengCaseRunner.CaseResult r = exec(kase("XP-04-003", List.of(), List.of(
                Map.of("op", "create", "cats", List.of(1, 3)),
                Map.of("op", "expectTask", "order", "搭电", "level", "dispatched", "hold", 0))));

        assertEquals("不通过", r.verdict);
        assertTrue(r.lines.stream().anyMatch(l -> l.contains("应为已调度（未签收）") && l.endsWith("实际 已签收")), r.lines.toString());
    }

    @Test
    void aWholeRunCountsVerdictsAndReportsStatus() throws Exception {
        created("W8", "A");
        when(link.groupOrders("W8")).thenReturn(List.of(row("A", 1, 0)));
        runner.setCases(List.of(
                kase("XP-01-001", List.of(), List.of(Map.of("op", "create", "cats", List.of(1)), Map.of("op", "expectOrders", "count", 1))),
                kase("XP-01-007", List.of(), List.of(Map.of("op", "create", "cats", List.of(1, 3)), Map.of("op", "expectOrders", "count", 2)))));
        XpengCaseRunner.Plan plan = runner.plan(null);
        assertTrue(plan.summary().contains("2 条") || plan.summary().contains("XP-01-001"), plan.summary());

        runner.start(plan, "tester");
        Map<String, Object> s = runner.status(null);
        for (int i = 0; i < 100 && !Boolean.TRUE.equals(s.get("finished")); i++) {
            Thread.sleep(20);
            s = runner.status(null);
        }
        assertEquals(Boolean.TRUE, s.get("finished"));
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) s.get("counts");
        assertEquals(1, counts.get("通过"));
        assertEquals(1, counts.get("不通过"));
        verify(xpeng, atLeastOnce()).run(any());
    }

    @Test
    void sameFieldsAreComparedAcrossTheGroup() {
        created("W9", "A", "B");
        when(link.groupOrders("W9")).thenReturn(List.of(row("A", 1, 0), row("B", 3, 0)));
        when(orders.queryOrder("A")).thenReturn(ApiResponse.ok(new HashMap<>(Map.of("caseId", "A", "vehNo", "粤A1"))));
        when(orders.queryOrder("B")).thenReturn(ApiResponse.ok(new HashMap<>(Map.of("caseId", "B", "vehNo", "粤A2"))));
        XpengCaseRunner.CaseResult r = exec(kase("XP-01-002", List.of(), List.of(
                Map.of("op", "create", "cats", List.of(1, 3)),
                Map.of("op", "expectSame", "fields", List.of("vehNo")))));

        assertEquals("不通过", r.verdict);
        assertTrue(r.lines.stream().anyMatch(l -> l.contains("vehNo：A=粤A1，B=粤A2")), r.lines.toString());
    }

    @Test
    void theCompanyEachOrderWentToIsChecked() {
        created("W10", "A", "B");
        when(link.groupOrders("W10")).thenReturn(List.of(row("A", 1, 22), row("B", 3, 22)));
        when(orders.queryOrder("A")).thenReturn(ApiResponse.ok(new HashMap<>(Map.of("caseId", "A", "caseToOrgId", 1035, "caseToOrgName", "南京菜鸟救援"))));
        when(orders.queryOrder("B")).thenReturn(ApiResponse.ok(new HashMap<>(Map.of("caseId", "B", "caseToOrgId", 1057, "caseToOrgName", "本公司"))));
        XpengCaseRunner.CaseResult r = exec(kase("XP-05-013", List.of(), List.of(
                Map.of("op", "create", "cats", List.of(1, 3)),
                Map.of("op", "expectOrg", "order", "拖车", "org", 1035),
                Map.of("op", "expectOrg", "order", "搭电", "org", 1030, "within", 1))));

        assertEquals("不通过", r.verdict, r.lines.toString());
        assertTrue(r.lines.stream().anyMatch(l -> l.startsWith("✓") && l.contains("应派给救援公司 1035，实际 南京菜鸟救援（1035）")), r.lines.toString());
        assertTrue(r.lines.stream().anyMatch(l -> l.startsWith("✗") && l.contains("应派给救援公司 1030，实际 本公司（1057）")), r.lines.toString());
    }

    @Test
    void casesThatDidNotPassAreNotAFailedAction() {
        java.util.Map<String, Integer> c = new java.util.HashMap<>(java.util.Map.of("通过", 3, "不通过", 0, "阻塞", 0, "待判定", 2, "未执行", 0));
        assertEquals("done", XpengCaseRunner.finishStatus(c));
        c.put("不通过", 1);
        assertEquals("partial", XpengCaseRunner.finishStatus(c));
    }
}
