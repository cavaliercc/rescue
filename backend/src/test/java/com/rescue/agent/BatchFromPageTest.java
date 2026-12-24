package com.rescue.agent;

import tools.jackson.databind.json.JsonMapper;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 多订单发起页发起的批量模拟：立刻返回、坏单不拖累别的单、检查途中停止 / 重启都收得住 */
class BatchFromPageTest {

    private static final OrderSimulation.Tech HU = new OrderSimulation.Tech("hu", "101", "胡伟", "t1");
    private static final OrderSimulation.Tech CHEN = new OrderSimulation.Tech("chen", "102", "陈", "t2");

    private OrderSimulation sim;
    private TaskService tasks;
    /** 检查不过的单 → 原因 */
    private final Map<String, String> bad = new ConcurrentHashMap<>();
    /** 已调度给谁 */
    private final Map<String, OrderSimulation.Tech> boundTo = new ConcurrentHashMap<>();
    private final List<OrderSimulation.Params> started = new CopyOnWriteArrayList<>();
    private volatile TaskService.TaskState taskState = TaskService.TaskState.completed;
    private volatile int remainingSeconds;
    /** 检查订单时先等它放行；null = 不等 */
    private volatile CountDownLatch checking;

    @BeforeEach
    void setUp() {
        sim = mock(OrderSimulation.class);
        tasks = mock(TaskService.class);
        when(sim.techOf("hu")).thenReturn(HU);
        when(sim.techOf("chen")).thenReturn(CHEN);
        when(tasks.activeTaskIds(any(), any())).thenReturn(List.of());
        when(tasks.getStatus(anyString())).thenAnswer(inv -> {
            TaskService.TaskStatus st = new TaskService.TaskStatus();
            st.setTaskId(inv.getArgument(0));
            st.setState(taskState);
            st.setAutoTechnicianFlow(true);
            st.setRemainingTime(remainingSeconds);
            st.setCompleted(st.getState() == TaskService.TaskState.completed);
            return st;
        });
        when(sim.check(any(OrderSimulation.Params.class), eq(false))).thenAnswer(inv -> {
            CountDownLatch gate = checking;
            if (gate != null) gate.await();
            OrderSimulation.Params p = inv.getArgument(0);
            if (bad.containsKey(p.caseId())) throw new IllegalStateException(bad.get(p.caseId()));
            OrderSimulation.Tech bound = boundTo.get(p.caseId());
            return new OrderSimulation.Plan(p, Map.of("caseStatusName", "未派单", "rescueCategoryName", "搭电"), "",
                    bound == null ? "" : bound.jisId(), bound == null ? HU : bound, bound == null, 1057, bound == null, "", "不指定",
                    null, null, "", List.of(), null);
        });
        when(sim.run(any(OrderSimulation.Params.class))).thenAnswer(inv -> {
            OrderSimulation.Params p = inv.getArgument(0);
            started.add(p);
            return new OrderSimulation.Result("TASK_" + p.caseId(), "W", p.tech(), 10, 5.0, 5, true, true, true,
                    List.of("已调度", "随机终点：某路 1 号"));
        });
    }

    private BatchSimulation build(TechBusy busy, long timeoutMs) {
        return new BatchSimulation(sim, tasks, busy, 5, timeoutMs);
    }

    private static BatchSimulation.Params params(List<String> ids, List<String> techs, SimOptions options) {
        return new BatchSimulation.Params(ids, techs, null, 60, 30, 5, true, true, null, null, 0, options);
    }

    private static SimOptions options(Map<String, Object> m) {
        return SimOptions.of(m);
    }

    private static void awaitFinished(BatchSimulation batch, String id) throws InterruptedException {
        for (int i = 0; i < 600; i++) {
            if (batch.status(id).get("finishedAt") != null) return;
            Thread.sleep(10);
        }
        throw new AssertionError("批次没结束：" + batch.status(id));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Map<String, Object> status, String caseId) {
        return ((List<Map<String, Object>>) status.get("items")).stream()
                .filter(r -> caseId.equals(r.get("caseId"))).findFirst().orElseThrow();
    }

    @Test
    void aBadOrderFailsAloneAndTheRestRun() throws Exception {
        bad.put("B", "订单 B 当前是「已完成」");
        BatchSimulation batch = build(null, 10_000);

        String id = batch.startFromPage(params(List.of("A", "B", "C", "A"), List.of("hu", "chen"), null), "admin", "多订单发起");
        awaitFinished(batch, id);

        Map<String, Object> st = batch.status(id);
        assertEquals("done", row(st, "A").get("state"));
        assertEquals("done", row(st, "C").get("state"));
        assertEquals("failed", row(st, "B").get("state"));
        assertEquals("订单 B 当前是「已完成」", row(st, "B").get("message"));
        assertEquals(List.of("A", "C"), started.stream().map(OrderSimulation.Params::caseId).sorted().toList(), "重复的单号只跑一次，坏单不启动");
        assertEquals(List.of("chen", "hu"), started.stream().map(OrderSimulation.Params::tech).sorted().toList(), "两位技师各分一单");
        assertNull(st.get("preparing"));
    }

    @Test
    void aWholePageOfOrdersIsAcceptedAndOneBatchAtATime() throws Exception {
        BatchSimulation batch = build(null, 10_000);
        checking = new CountDownLatch(1);
        List<String> ids = IntStream.range(0, 45).mapToObj(i -> "C" + i).toList();
        long began = System.nanoTime();
        String id = batch.startFromPage(params(ids, List.of("hu", "chen"), null), "admin", "多订单发起");
        assertTrue(System.nanoTime() - began < 2_000_000_000L, "检查还没开始就该返回");

        assertEquals(true, batch.status(id).get("preparing"));
        assertEquals(45, batch.activeSummary().get("total"));
        assertThrows(IllegalStateException.class, () -> batch.startFromPage(params(List.of("X"), List.of("hu"), null), "admin", "多订单发起"));

        checking.countDown();
        awaitFinished(batch, id);
        assertEquals(45, started.size());
        assertNull(batch.activeSummary());
        assertThrows(IllegalArgumentException.class, () -> batch.startFromPage(
                params(IntStream.range(0, 201).mapToObj(i -> "C" + i).toList(), List.of("hu"), null), "admin", "多订单发起"));
    }

    @Test
    void whenEveryTechnicianIsHeldOnThePlatformEachOrderSaysWhy() throws Exception {
        TechBusy busy = mock(TechBusy.class);
        when(busy.blockingFor(anyString(), anyInt())).thenReturn(List.of(
                new TechBusy.Holding("X", "救援中", "拖车", "WX", 30, "已签收（出车）", true, "", List.of())));
        BatchSimulation batch = build(busy, 10_000);

        String id = batch.startFromPage(params(List.of("A", "B"), List.of("hu"), null), "admin", "多订单发起");
        awaitFinished(batch, id);

        for (String c : List.of("A", "B")) {
            assertEquals("failed", row(batch.status(id), c).get("state"));
            assertTrue(String.valueOf(row(batch.status(id), c).get("message")).contains("被 X（任务已签收（出车））占着"),
                    String.valueOf(row(batch.status(id), c).get("message")));
        }
        assertTrue(started.isEmpty());
        assertTrue(String.valueOf(batch.status(id).get("notes")).contains("这批不分给他"));
    }

    @Test
    void anOrderAlreadyDispatchedRunsWithItsOwnTechnicianEvenWhenNotChosen() throws Exception {
        boundTo.put("A", CHEN);
        BatchSimulation batch = build(null, 10_000);
        String id = batch.startFromPage(params(List.of("A", "B", "C"), List.of("hu"), null), "admin", "多订单发起");
        awaitFinished(batch, id);
        Map<String, String> who = new LinkedHashMap<>();
        for (OrderSimulation.Params p : started) who.put(p.caseId(), p.tech());
        assertEquals(Map.of("A", "chen", "B", "hu", "C", "hu"), who, "陈只跑已经调度给他的那单");
    }

    @Test
    void stoppingWhileOrdersAreBeingCheckedStartsNothing() throws Exception {
        checking = new CountDownLatch(1);
        BatchSimulation batch = build(null, 10_000);
        String id = batch.startFromPage(params(List.of("A", "B", "C"), List.of("hu"), null), "admin", "多订单发起");
        batch.stop(id);
        checking.countDown();
        awaitFinished(batch, id);
        assertEquals("stopped", batch.status(id).get("state"));
        for (String c : List.of("A", "B", "C")) assertEquals("skipped", row(batch.status(id), c).get("state"));
        assertTrue(started.isEmpty());
    }

    @Test
    void optionsReachEveryOrderAndSurviveARestartDuringChecking() throws Exception {
        Map<String, Object> report = new LinkedHashMap<>(Map.of("reportEnabled", true, "reportCategoryId", 1101, "reportTrigger", "arrived"));
        SimOptions opts = options(Map.of("dispatchCategory", 3, "vehId", "9", "estArrDur", 35, "takeBack", true, "report", report));

        // 检查到一半后端停了：库里是 preparing 的快照
        List<Map<String, Object>> saved = new CopyOnWriteArrayList<>();
        BatchStore store = mock(BatchStore.class);
        doAnswer(inv -> saved.add(inv.getArgument(3))).when(store).save(anyString(), any(), anyBoolean(), anyMap());
        checking = new CountDownLatch(1);
        BatchSimulation before = build(null, 10_000);
        before.setStore(store);
        String id = before.startFromPage(params(List.of("A", "B"), List.of("hu"), opts), "admin", "多任务预派单");
        Map<String, Object> snapshot = json(saved.get(0));
        assertEquals(true, snapshot.get("preparing"));
        assertEquals(snapshot, json(BatchSimulation.snapshot(BatchSimulation.fromSnapshot(snapshot))));

        // 新进程读回来，重新检查再跑
        checking = null;
        BatchStore again = mock(BatchStore.class);
        when(again.recent(anyInt())).thenReturn(List.of(snapshot));
        BatchSimulation after = build(null, 10_000);
        after.setStore(again);
        after.resumeSaved();
        awaitFinished(after, id);

        assertEquals(List.of("A", "B"), started.stream().map(OrderSimulation.Params::caseId).toList());
        for (OrderSimulation.Params p : started) {
            assertEquals(35, p.estArrDur());
            assertEquals(3, p.options().dispatchCategory());
            assertEquals("9", p.options().vehId());
            assertTrue(p.options().takeBack());
            assertEquals("arrived", p.options().report().get("reportTrigger"));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(Map<String, Object> m) throws Exception {
        tools.jackson.databind.ObjectMapper om = JsonMapper.builderWithJackson2Defaults().build();
        return om.readValue(om.writeValueAsString(m), Map.class);
    }

    @Test
    void aLongRouteIsNotGivenUpOnAtTheDefaultTimeout() throws Exception {
        taskState = TaskService.TaskState.running;
        remainingSeconds = 3600;
        BatchSimulation batch = build(null, 30);
        String id = batch.startFromPage(params(List.of("A"), List.of("hu"), null), "admin", "多订单发起");
        Thread.sleep(200);
        assertEquals("running", row(batch.status(id), "A").get("state"), "预计还要跑 1 小时，超过默认时限也不算超时");
        assertTrue(String.valueOf(row(batch.status(id), "A").get("message")).contains("随机终点：某路 1 号"));
        taskState = TaskService.TaskState.completed;
        awaitFinished(batch, id);
        assertEquals("done", row(batch.status(id), "A").get("state"));
    }

    @Test
    void theReminderSaysWhichPageStartedIt() throws Exception {
        List<String> titles = new ArrayList<>();
        BatchSimulation batch = build(null, 10_000);
        CountDownLatch logged = new CountDownLatch(1);
        batch.setActionLog(new ActionLog() {
            @Override
            public void proposed(PendingActions.Pending p) {
                titles.add(p.owner() + "|" + p.proposal().title());
            }

            @Override
            public void finished(String id, String status, Object result, String error, long durationMs) {
                logged.countDown();
            }

            @Override
            public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
                return Map.of();
            }
        });
        String id = batch.startFromPage(params(List.of("A"), List.of("hu"), null), "alice", "多任务预派单");
        awaitFinished(batch, id);
        assertTrue(logged.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(List.of("alice|多任务预派单 批量模拟 1 单（后台跑完）"), titles);
    }

    @Test
    void messagesShownOnThePageDoNotNameAssistantTools() {
        assertEquals("用续跑；想从头重来，先收回订单再模拟，这单在「三盟（1030）」手里",
                BatchSimulation.withoutToolNames("用续跑（resume_order）；想从头重来，先收回订单（retract_order）再模拟，这单在「三盟（1030）」手里"));
        assertEquals("", BatchSimulation.withoutToolNames(null));
    }

    @Test
    void techniciansAreListedWithWhoIsBusy() {
        OrderSimulation.Tech wang = new OrderSimulation.Tech("19021999000001", "19021999000001", "技师王", null);
        OrderSimulation.Tech da = new OrderSimulation.Tech("dd@1035", "501", "达达", "t5");
        when(sim.allTechs()).thenReturn(List.of(HU, CHEN, wang, da));
        when(sim.companyOf(any())).thenAnswer(inv -> inv.getArgument(0) == da ? 1035 : 1057);
        when(tasks.activeCaseIds("101")).thenReturn(List.of("2612230000001"));
        List<Map<String, Object>> got;
        OrderSimulation.TECHS.add("dd@1035"); // 线上由 _APP_TECHS 配置登记
        try {
            got = build(null, 1000).techOptions();
        } finally {
            OrderSimulation.TECHS.remove("dd@1035");
        }
        assertEquals(List.of("hu", "chen", "19021999000001", "dd@1035"), got.stream().map(m -> m.get("key")).toList());
        assertEquals(List.of(true, true, false, true), got.stream().map(m -> m.get("app")).toList());
        assertEquals(List.of(true, true, true, false), got.stream().map(m -> m.get("own")).toList());
        assertEquals(List.of("2612230000001"), got.get(0).get("busyWith"));
    }
}
