package com.rescue.agent;

import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BatchSimulationTest {

    private OrderSimulation sim;
    private TaskService tasks;
    private BatchSimulation batch;
    /** taskId → 当前状态，测试里手动推进 */
    private final Map<String, TaskService.TaskState> taskStates = new ConcurrentHashMap<>();
    /** run 被调用时记录 caseId，以及当时同一技师上一单是否已结束 */
    private final List<String> started = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        sim = mock(OrderSimulation.class);
        tasks = mock(TaskService.class);
        batch = new BatchSimulation(sim, tasks, 5, 10_000);
        when(sim.techOf("hu")).thenReturn(new OrderSimulation.Tech("hu", "101", "胡伟", "t1"));
        when(sim.techOf("chen")).thenReturn(new OrderSimulation.Tech("chen", "102", "陈", "t2"));
        when(sim.candidates()).thenReturn(List.of(new OrderSimulation.Tech("hu", "101", "胡伟", "t1"),
                new OrderSimulation.Tech("chen", "102", "陈", "t2")));
        when(tasks.activeTaskIds(isNull(), anyString())).thenReturn(List.of());
        when(tasks.getStatus(anyString())).thenAnswer(inv -> {
            TaskService.TaskStatus st = new TaskService.TaskStatus();
            String id = inv.getArgument(0);
            st.setTaskId(id);
            st.setState(taskStates.getOrDefault(id, TaskService.TaskState.running));
            st.setAutoTechnicianFlow(true);
            st.setCompleted(st.getState() == TaskService.TaskState.completed);
            return st;
        });
    }

    private static OrderSimulation.Plan check(String caseId, String boundTech) {
        OrderSimulation.Params p = new OrderSimulation.Params(caseId, null, null, 60, 30, 5, true, true, 20);
        OrderSimulation.Tech tech = "chen".equals(boundTech)
                ? new OrderSimulation.Tech("chen", "102", "陈", "t2") : new OrderSimulation.Tech("hu", "101", "胡伟", "t1");
        return new OrderSimulation.Plan(p, Map.of("caseStatusName", boundTech != null ? "供应商已调度" : "未派单",
                "rescueCategoryName", "搭电"), "", boundTech != null ? tech.jisId() : "", tech,
                boundTech == null, 1057, boundTech == null, "", "不指定", null, null, "", List.of(), null);
    }

    private void orders(Object... caseAndBound) {
        when(sim.check(any(OrderSimulation.Params.class), eq(false))).thenAnswer(inv -> {
            OrderSimulation.Params p = inv.getArgument(0);
            return check(p.caseId(), boundOf(p.caseId(), caseAndBound));
        });
        when(sim.run(any(OrderSimulation.Params.class))).thenAnswer(inv -> {
            OrderSimulation.Params p = inv.getArgument(0);
            started.add(p.caseId() + "@" + p.tech());
            String taskId = "TASK_" + p.caseId();
            taskStates.put(taskId, TaskService.TaskState.running);
            return new OrderSimulation.Result(taskId, "W", p.tech(), 10, 5.0, 5, true, true, true, List.of());
        });
    }

    private static String boundOf(String caseId, Object[] caseAndBound) {
        for (int i = 0; i < caseAndBound.length; i += 2) if (caseAndBound[i].equals(caseId)) return (String) caseAndBound[i + 1];
        return null;
    }

    private static BatchSimulation.Params params(String... ids) {
        return new BatchSimulation.Params(List.of(ids), List.of(), null, 60, 30, 5, true, true);
    }

    private void awaitFinished(String id) throws InterruptedException {
        for (int i = 0; i < 400; i++) {
            String state = String.valueOf(batch.status(id).get("state"));
            if (state.equals("finished") || state.equals("stopped")) return;
            Thread.sleep(10);
        }
        throw new AssertionError("批次没结束：" + batch.status(id));
    }

    private void awaitStarted(int n) throws InterruptedException {
        for (int i = 0; i < 400 && started.size() < n; i++) Thread.sleep(10);
        assertEquals(n, started.size(), "已启动：" + started);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Map<String, Object> status, String caseId) {
        return ((List<Map<String, Object>>) status.get("items")).stream()
                .filter(r -> caseId.equals(r.get("caseId"))).findFirst().orElseThrow();
    }

    @Test
    void boundOrdersGoToTheirTechnicianAndTheRestAreSpreadEvenly() {
        orders("A", "chen", "B", null, "C", null, "D", null);

        BatchSimulation.Plan plan = batch.plan(params("A", "B", "C", "D"));

        Map<String, String> techOf = new java.util.HashMap<>();
        for (BatchSimulation.PlannedItem it : plan.items()) techOf.put(it.caseId(), it.techKey());
        assertEquals("chen", techOf.get("A"), "已调度给陈的单只能给陈");
        assertEquals(2, techOf.values().stream().filter("hu"::equals).count());
        assertEquals(2, techOf.values().stream().filter("chen"::equals).count());
        assertEquals(List.of("A", "B", "C", "D"), plan.items().stream().map(BatchSimulation.PlannedItem::caseId).toList());
        assertTrue(plan.summary().contains("已调度给他"));
    }

    @Test
    void stoppingMidwayAllowsOnlyOneOrderPerTechnician() {
        orders("A", null, "B", null, "C", null);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> batch.plan(
                new BatchSimulation.Params(List.of("A", "B", "C"), List.of(), null, 60, 30, 5, true, true, "arrived")));
        assertTrue(e.getMessage().contains("每位技师只能分一单"), e.getMessage());

        BatchSimulation.Plan two = batch.plan(
                new BatchSimulation.Params(List.of("A", "B"), List.of(), null, 60, 30, 5, true, true, "arrived"));
        assertTrue(two.summary().contains("只走到「技师已到达」"));
        // 只派单不占技师，多少单都行
        batch.plan(new BatchSimulation.Params(List.of("A", "B", "C"), List.of(), null, 60, 30, 5, true, true, "dispatched"));
    }

    @Test
    void aTechnicianHeldByAnotherOrderOnThePlatformGetsNothingFromTheBatch() {
        TechBusy busy = mock(TechBusy.class);
        TechBusy.Holding held = new TechBusy.Holding("X", "救援中", "拖车", "WX", 30, "已签收（出车）", true, "", List.of());
        when(busy.blockingFor(eq("102"), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(held));
        when(busy.blockingFor(eq("101"), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of());
        BatchSimulation withCheck = new BatchSimulation(sim, tasks, busy, 5, 10_000);

        orders("A", null, "B", null, "C", null);
        BatchSimulation.Plan plan = withCheck.plan(params("A", "B", "C"));
        assertTrue(plan.items().stream().allMatch(i -> i.techKey().equals("hu")), "陈被 X 占着，全给胡伟");
        assertTrue(plan.summary().contains("陈 在平台上被 X（") && plan.summary().contains("这批不分给他"), plan.summary());

        orders("A", "chen", "B", null);
        IllegalStateException bound = assertThrows(IllegalStateException.class, () -> withCheck.plan(params("A", "B")));
        assertTrue(bound.getMessage().contains("已调度给 陈"), bound.getMessage());

        when(busy.blockingFor(eq("101"), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(held));
        orders("A", null, "B", null);
        IllegalStateException all = assertThrows(IllegalStateException.class, () -> withCheck.plan(params("A", "B")));
        assertTrue(all.getMessage().contains("都被别的单占着"), all.getMessage());
        // 只派单不占技师，照样能出卡
        withCheck.plan(new BatchSimulation.Params(List.of("A", "B"), List.of(), null, 60, 30, 5, true, true, "dispatched"));
    }

    @Test
    void oneBadOrderRefusesTheWholeBatchUpFront() {
        orders("A", null, "B", null);
        when(sim.check(eq(new OrderSimulation.Params("B", null, null, 60, 30, 5, true, true, 20)), eq(false)))
                .thenThrow(new IllegalStateException("订单 B 当前是「已完成」"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> batch.plan(params("A", "B")));
        assertTrue(e.getMessage().contains("B：订单 B 当前是「已完成」"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> batch.plan(params("A")), "一单不算批量");
    }

    @Test
    void aTechnicianStartsTheNextOrderOnlyAfterTheFirstHasFinished() throws Exception {
        orders("A", null, "B", null, "C", null);
        BatchSimulation.Plan plan = batch.plan(new BatchSimulation.Params(List.of("A", "B", "C"), List.of("hu"), null, 60, 30, 5, true, true));

        String id = (String) batch.start(plan, "admin").get("batchId");
        awaitStarted(1);
        Thread.sleep(60);
        assertEquals(List.of("A@hu"), started, "A 还在跑，B 不能启动");
        assertThrows(IllegalStateException.class, () -> batch.plan(params("X", "Y")), "同一时间只跑一批");

        taskStates.put("TASK_A", TaskService.TaskState.completed);
        awaitStarted(2);
        taskStates.put("TASK_B", TaskService.TaskState.completed);
        awaitStarted(3);
        taskStates.put("TASK_C", TaskService.TaskState.completed);
        awaitFinished(id);

        assertEquals(List.of("A@hu", "B@hu", "C@hu"), started);
        assertEquals("done", row(batch.status(id), "C").get("state"));
    }

    @Test
    void aFailedOrderDoesNotBlockTheRestOfTheQueue() throws Exception {
        orders("A", null, "B", null);
        when(sim.run(eq(new OrderSimulation.Params("A", "hu", null, 60, 30, 5, true, true, 20))))
                .thenThrow(new IllegalStateException("调度失败"));
        BatchSimulation.Plan plan = batch.plan(new BatchSimulation.Params(List.of("A", "B"), List.of("hu"), null, 60, 30, 5, true, true));

        String id = (String) batch.start(plan, "admin").get("batchId");
        awaitStarted(1);
        taskStates.put("TASK_B", TaskService.TaskState.completed);
        awaitFinished(id);

        Map<String, Object> st = batch.status(id);
        assertEquals("failed", row(st, "A").get("state"));
        assertTrue(String.valueOf(row(st, "A").get("message")).contains("调度失败"));
        assertEquals("done", row(st, "B").get("state"));
    }

    @Test
    void aFinishedBatchLeavesABackgroundRecordForTheOwner() throws Exception {
        List<Object[]> logged = new CopyOnWriteArrayList<>();
        batch.setActionLog(new ActionLog() {
            @Override
            public void proposed(PendingActions.Pending p) {
                logged.add(new Object[]{"proposed", p.owner(), p.tool(), p.proposal().title()});
            }

            @Override
            public void finished(String id, String status, Object result, String error, long durationMs) {
                logged.add(new Object[]{"finished", status, result, error});
            }

            @Override
            public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
                return Map.of();
            }
        });
        orders("A", null, "B", null);
        when(sim.run(eq(new OrderSimulation.Params("A", "hu", null, 60, 30, 5, true, true, 20))))
                .thenThrow(new IllegalStateException("调度失败"));
        String id = (String) batch.start(batch.plan(new BatchSimulation.Params(List.of("A", "B"), List.of("hu"), null, 60, 30, 5, true, true)),
                "alice").get("batchId");
        awaitStarted(1);
        taskStates.put("TASK_B", TaskService.TaskState.completed);
        awaitFinished(id);
        for (int i = 0; i < 200 && logged.size() < 2; i++) Thread.sleep(10);

        assertEquals("alice", logged.get(0)[1]);
        assertEquals("simulate_orders", logged.get(0)[2]);
        assertTrue(String.valueOf(logged.get(0)[3]).contains(ActionLog.BACKGROUND_MARK), String.valueOf(logged.get(0)[3]));
        assertEquals("done", logged.get(1)[1], "有成功的就记 done");
        String text = String.valueOf(logged.get(1)[2]);
        assertTrue(text.contains("成功 1 单，失败 1 单") && text.contains("调度失败"), text);
    }

    @Test
    void stoppingSkipsOrdersNotYetStartedButLetsTheRunningOneFinish() throws Exception {
        orders("A", null, "B", null);
        BatchSimulation.Plan plan = batch.plan(new BatchSimulation.Params(List.of("A", "B"), List.of("hu"), null, 60, 30, 5, true, true));
        String id = (String) batch.start(plan, "admin").get("batchId");
        awaitStarted(1);

        assertEquals("stopping", batch.stop(id).get("state"));
        taskStates.put("TASK_A", TaskService.TaskState.completed);
        awaitFinished(id);

        Map<String, Object> st = batch.status(id);
        assertEquals("stopped", st.get("state"));
        assertEquals("done", row(st, "A").get("state"), "在跑的那单照常跑完");
        assertEquals("skipped", row(st, "B").get("state"));
        assertEquals(List.of("A@hu"), started);
    }

    @Test
    void waitsForATechnicianWhoIsStillBusyWithAnotherTask() throws Exception {
        orders("A", null, "B", null);
        AtomicBoolean busy = new AtomicBoolean(true);
        when(tasks.activeTaskIds(isNull(), eq("101"))).thenAnswer(inv -> busy.get() ? List.of("TASK_other") : List.of());
        BatchSimulation.Plan plan = batch.plan(new BatchSimulation.Params(List.of("A", "B"), List.of("hu"), null, 60, 30, 5, true, true));
        assertTrue(plan.summary().contains("手上还有任务在跑"));

        String id = (String) batch.start(plan, "admin").get("batchId");
        Thread.sleep(60);
        assertTrue(started.isEmpty(), "胡伟没空，A 要等");
        assertTrue(String.valueOf(row(batch.status(id), "A").get("message")).contains("等 胡伟"));

        busy.set(false);
        awaitStarted(1);
        taskStates.put("TASK_A", TaskService.TaskState.completed);
        awaitStarted(2);
        taskStates.put("TASK_B", TaskService.TaskState.completed);
        awaitFinished(id);
    }

    @Test
    void withoutNamedTechniciansEveryIdleTechnicianOfTheCompanyGetsAShare() {
        OrderSimulation.Tech wang = new OrderSimulation.Tech("19021999000001", "19021999000001", "技师王", null);
        OrderSimulation.Tech yue = new OrderSimulation.Tech("19021999000002", "19021999000002", "岳京礼", null);
        when(sim.candidates()).thenReturn(List.of(new OrderSimulation.Tech("hu", "101", "胡伟", "t1"),
                new OrderSimulation.Tech("chen", "102", "陈", "t2"), wang, yue));
        when(sim.techOf("19021999000001")).thenReturn(wang);
        when(sim.techOf("19021999000002")).thenReturn(yue);
        // 岳京礼在本系统手上有任务：不点名时先不排他
        when(tasks.activeTaskIds(isNull(), eq("19021999000002"))).thenReturn(List.of("TASK_busy"));
        orders();

        BatchSimulation.Plan plan = batch.plan(params("A", "B", "C", "D"));

        assertEquals(List.of("hu", "chen", "19021999000001", "hu"), plan.items().stream().map(BatchSimulation.PlannedItem::techKey).toList());
        assertEquals(List.of("hu", "chen", "19021999000001"), plan.params().techs());
        assertTrue(plan.summary().contains("技师王 没有 App 账号"), plan.summary());
        assertTrue(plan.summary().contains("3 位技师并行"), plan.summary());
    }

    @Test
    void whenEveryoneIsBusyLocallyTheyAllQueue() {
        when(tasks.activeTaskIds(isNull(), anyString())).thenReturn(List.of("TASK_busy"));
        orders();
        BatchSimulation.Plan plan = batch.plan(params("A", "B"));
        assertEquals(List.of("hu", "chen"), plan.items().stream().map(BatchSimulation.PlannedItem::techKey).toList());
    }

    @Test
    void settleAfterSimulationQueuesEachFinishedOrder() throws Exception {
        orders("A", null, "B", null);
        OrderSettlement settle = mock(OrderSettlement.class);
        when(settle.enqueueAfterSimulation(anyString(), eq("settled"), any(), anyString())).thenReturn("已排上后台结算（到「两边都结算」）");
        batch.setSettlement(settle);

        BatchSimulation.Plan plan = batch.plan(new BatchSimulation.Params(List.of("A", "B"), List.of("hu"), null, 60, 30, 5,
                true, true, null, "settled"));
        assertTrue(plan.summary().contains("自动走核算"), plan.summary());
        String id = (String) batch.start(plan, "admin").get("batchId");
        awaitStarted(1);
        taskStates.put("TASK_A", TaskService.TaskState.completed);
        awaitStarted(2);
        taskStates.put("TASK_B", TaskService.TaskState.completed);
        awaitFinished(id);
        org.mockito.Mockito.verify(settle).enqueueAfterSimulation(eq("A"), eq("settled"), eq("admin"), anyString());
        org.mockito.Mockito.verify(settle).enqueueAfterSimulation(eq("B"), eq("settled"), eq("admin"), anyString());
        assertTrue(String.valueOf(row(batch.status(id), "A").get("message")).contains("已排上后台结算"), batch.status(id).toString());
        when(settle.settleStatus("A")).thenReturn("完成：客户核算员结算收入 → 支出 已结算（3），收入 已结算（3）");
        assertTrue(String.valueOf(row(batch.status(id), "A").get("settle")).startsWith("完成"), batch.status(id).toString());
        assertNull(row(batch.status(id), "B").get("settle"));

        IllegalStateException mid = assertThrows(IllegalStateException.class, () -> batch.plan(new BatchSimulation.Params(
                List.of("A", "B"), List.of("hu", "chen"), null, 60, 30, 5, true, true, "arrived", "settled")));
        assertTrue(mid.getMessage().contains("走完全程"), mid.getMessage());

        org.mockito.Mockito.doThrow(new IllegalStateException("没有来源客户 1016 的客户核算员账号"))
                .when(settle).requireAccounts(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong(), anyString());
        IllegalStateException acc = assertThrows(IllegalStateException.class, () -> batch.plan(new BatchSimulation.Params(
                List.of("A", "B"), List.of("hu"), null, 60, 30, 5, true, true, null, "settled")));
        assertTrue(acc.getMessage().contains("跑完没法自动结算"), acc.getMessage());
    }

    @Test
    void anOldSnapshotWithoutSettleStillLoads() {
        Map<String, Object> pm = new java.util.LinkedHashMap<>(Map.of("caseIds", List.of("A"), "techs", List.of("hu"),
                "speedKmh", 60.0, "intervalSeconds", 30, "randomDestKm", 5.0, "autoTechnicianFlow", true, "uploadPhotos", true));
        Map<String, Object> m = new java.util.LinkedHashMap<>(Map.of("id", "BATCH_old", "owner", "admin",
                "createdAt", "2026-12-01 10:00:00", "stopRequested", false, "params", pm, "items", List.of()));
        assertEquals(null, BatchSimulation.fromSnapshot(m).params.settleStopAt());
        assertEquals(0, BatchSimulation.fromSnapshot(m).params.maxRouteKm(), "老快照没有 maxRouteKm = 全程");
    }

    /** 胡伟被平台禁止接单：调度到他就抛 */
    private void huIsBanned() {
        OrderSimulation.Tech hu = sim.techOf("hu");
        // 批次线程跑起来后不能再对 mock 打桩（会和别的线程的调用串在一起），这里先设好，之后只改标志
        AtomicBoolean banned = new AtomicBoolean();
        when(sim.isBanned("101")).thenAnswer(inv -> banned.get());
        when(sim.run(any(OrderSimulation.Params.class))).thenAnswer(inv -> {
            OrderSimulation.Params p = inv.getArgument(0);
            started.add(p.caseId() + "@" + p.tech());
            if ("hu".equals(p.tech())) {
                banned.set(true);
                throw new OrderSimulation.TechBannedException("胡伟 调度不了，禁止接单", hu, List.of(), null);
            }
            String taskId = "TASK_" + p.caseId();
            taskStates.put(taskId, TaskService.TaskState.running);
            return new OrderSimulation.Result(taskId, "W", p.tech(), 10, 5.0, 5, true, true, true, List.of());
        });
    }

    @Test
    void ordersOfABannedTechnicianMoveToTheOtherOneAndStillRunOneAtATime() throws Exception {
        orders("A", null, "B", null, "C", null, "D", null);
        huIsBanned();
        BatchSimulation.Plan plan = batch.plan(params("A", "B", "C", "D"));
        assertTrue(plan.summary().contains("自动换给这批里同公司的其他技师"), plan.summary());

        String id = (String) batch.start(plan, "admin").get("batchId");
        java.util.Set<String> doneTasks = new java.util.HashSet<>();
        for (int i = 0; i < 1000 && doneTasks.size() < 4; i++) {
            List<String> running = taskStates.entrySet().stream().filter(e -> e.getValue() == TaskService.TaskState.running)
                    .map(Map.Entry::getKey).toList();
            assertTrue(running.size() <= 1, "只剩陈一位，同时只能跑一单：" + running);
            for (String t : running) {
                doneTasks.add(t);
                taskStates.put(t, TaskService.TaskState.completed);
            }
            Thread.sleep(10);
        }
        awaitFinished(id);

        Map<String, Object> st = batch.status(id);
        for (String c : List.of("A", "B", "C", "D")) {
            assertEquals("陈", row(st, c).get("tech"), row(st, c).toString());
        }
        assertEquals(1, started.stream().filter(s -> s.endsWith("@hu")).count(), "被拒过一次就不再试他：" + started);
        assertTrue(String.valueOf(row(st, "A")).contains("换成 陈") || String.valueOf(row(st, "B")).contains("换成 陈"), st.toString());
    }

    @Test
    void withOnlyTheBannedTechnicianNamedTheOrdersFail() throws Exception {
        orders("A", null, "B", null);
        huIsBanned();
        BatchSimulation.Plan plan = batch.plan(new BatchSimulation.Params(List.of("A", "B"), List.of("hu"), null, 60, 30, 5, true, true));
        String id = (String) batch.start(plan, "admin").get("batchId");
        awaitFinished(id);
        assertTrue(String.valueOf(row(batch.status(id), "A")).contains("没有同公司的其他技师可换"), batch.status(id).toString());
    }

    @Test
    void stoppingMidwayNeverStacksASecondOrderOnTheReplacement() throws Exception {
        orders("A", null, "B", null);
        huIsBanned();
        BatchSimulation.Plan plan = batch.plan(new BatchSimulation.Params(List.of("A", "B"), List.of(), null, 60, 30, 5, true, true, "arrived"));
        String id = (String) batch.start(plan, "admin").get("batchId");
        for (int i = 0; i < 200 && taskStates.isEmpty(); i++) Thread.sleep(10);
        taskStates.replaceAll((k, v) -> TaskService.TaskState.completed);
        awaitFinished(id);
        assertEquals(1, started.stream().filter(s -> s.endsWith("@chen")).count(), started.toString());
    }
}
