package com.rescue.reportrun;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.agent.ActionLog;
import com.rescue.agent.OrderClosing;
import com.rescue.agent.PendingActions;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.entity.ReportCategory;
import com.rescue.entity.ReportRecord;
import com.rescue.entity.ReportScene;
import com.rescue.multiorder.OrderSubmitter;
import com.rescue.reportrun.ReportRun.Detail;
import com.rescue.reportrun.ReportRun.Pick;
import com.rescue.reportrun.ReportRun.Source;
import com.rescue.reportrun.TrialOrder.Attempt;
import com.rescue.service.ProblemReportRecordService;
import com.rescue.service.ProblemReportRecordService.Catalog;
import com.rescue.service.ProblemReportRecordService.SceneOption;
import com.rescue.service.ProblemReportRecordService.Submission;
import com.rescue.service.ReportSceneService;
import com.rescue.service.ReportSimulationService;
import com.rescue.service.ReportSimulationService.SimulateRequest;
import com.rescue.service.RescueCaseService;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 报备运行：后台建单 → 派单 → 逐条报备，停了能接着跑，重启后结果不明的不重复提交，取消只动自己建的测试单 */
class ReportRunServiceTest {

    private static final String ME = "admin";
    private static final ObjectMapper OM = JsonMapper.builderWithJackson2Defaults().build();

    /** 按 JSON 文本存，和真库一样：存进去之后再改内存里的对象不影响它；一条记录一次读完、一次写完 */
    private static final class MemoryStore extends ReportRunStore {
        private final Map<String, String> bodies = new LinkedHashMap<>();
        private final Map<String, String> attempts = new HashMap<>();
        private final Map<String, byte[]> files = new HashMap<>();
        volatile boolean broken;

        MemoryStore() {
            super(null, null);
        }

        @Override
        public synchronized void create(ReportRun r, byte[] file) {
            check();
            bodies.put(r.getId(), json(r));
            if (file != null) files.put(r.getId(), file);
        }

        @Override
        public synchronized void save(ReportRun r) {
            check();
            bodies.put(r.getId(), json(r));
            if (r.getAttempt() == null) attempts.remove(r.getId());
            else attempts.put(r.getId(), json(r.getAttempt()));
        }

        @Override
        public synchronized void saveAttempt(String id, Attempt a) {
            check();
            attempts.put(id, json(a));
        }

        @Override
        public synchronized ReportRun load(String id) {
            String t = bodies.get(id);
            if (t == null) return null;
            ReportRun r = parse(t, ReportRun.class);
            if (attempts.containsKey(id)) r.setAttempt(parse(attempts.get(id), Attempt.class));
            return r;
        }

        @Override
        public synchronized List<ReportRun> list(String owner, String kind) {
            List<ReportRun> out = new ArrayList<>(all().stream().filter(r -> owner.equals(r.getOwner()) && kind.equals(r.getKind())).toList());
            Collections.reverse(out);
            return out;
        }

        @Override
        public synchronized List<ReportRun> active() {
            return all().stream().filter(ReportRun::active).toList();
        }

        @Override
        public synchronized byte[] file(String id) {
            return files.get(id);
        }

        @Override
        public synchronized void delete(String id) {
            bodies.remove(id);
            files.remove(id);
        }

        private List<ReportRun> all() {
            return bodies.keySet().stream().map(this::load).toList();
        }

        private void check() {
            if (broken) throw new IllegalStateException("库连不上");
        }

        private static String json(Object v) {
            try {
                return OM.writeValueAsString(v);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private static <T> T parse(String t, Class<T> type) {
            try {
                return OM.readValue(t, type);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private final MemoryStore store = new MemoryStore();
    private ExternalOrderController orders;
    private ExternalAuthController auth;
    private RescueCaseService rescueCases;
    private ReportSimulationService simulations;
    private ProblemReportRecordService platform;
    private OrderClosing closing;
    private TaskService tasks;
    private ReportSceneService scenes;
    private ReportRunService service;

    /** 平台上发生的每件事，按先后 */
    private final List<String> did = new CopyOnWriteArrayList<>();
    /** 建单时平台怎么答；默认成功，单号 = 90000 + 来源编号 */
    private volatile Function<Map<String, Object>, ApiResponse<Object>> onCreate = b -> ApiResponse.ok(Map.of("caseId", "90000" + b.get("caseFromOrgId")));
    /** 派单失败原因；null = 成功 */
    private volatile Function<String, String> onAssign = caseId -> null;
    private volatile Function<SimulateRequest, String> onReport = q -> "已提交（文本说明，detailId=1），自动回复：好的";
    private final List<SimulateRequest> simulated = new CopyOnWriteArrayList<>();
    private final List<Submission> submitted = new CopyOnWriteArrayList<>();
    /** 平台订单列表（查有没有建成用） */
    private final List<Map<String, Object>> onPlatform = new CopyOnWriteArrayList<>();
    /** 单号 → 平台上的订单 */
    private final Map<String, Map<String, Object>> details = new ConcurrentHashMap<>();
    private final List<String> notices = new CopyOnWriteArrayList<>();
    private final List<String> statuses = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        auth = mock(ExternalAuthController.class);
        rescueCases = mock(RescueCaseService.class);
        simulations = mock(ReportSimulationService.class);
        platform = mock(ProblemReportRecordService.class);
        closing = mock(OrderClosing.class);
        tasks = mock(TaskService.class);
        scenes = mock(ReportSceneService.class);
        when(auth.getCachedToken()).thenReturn("tok");
        when(auth.getCachedToken(true)).thenReturn("tok2");
        when(orders.createOrder(anyMap(), anyString())).thenAnswer(inv -> {
            Map<String, Object> body = inv.getArgument(0);
            did.add("建单 " + body.get("caseFromOrgId"));
            return onCreate.apply(body);
        });
        when(orders.queryOrderManage(anyMap())).thenAnswer(inv -> {
            did.add("查单");
            return ApiResponse.ok(Map.of("list", onPlatform, "totalNum", onPlatform.size()));
        });
        when(orders.queryOrder(anyString())).thenAnswer(inv -> {
            Map<String, Object> d = details.get(inv.<String>getArgument(0));
            return d == null ? ApiResponse.fail("查无此单") : ApiResponse.ok(d);
        });
        doAnswer(inv -> {
            did.add("派单 " + inv.getArgument(0) + " → " + inv.getArgument(1));
            String why = onAssign.apply(inv.getArgument(0));
            if (why != null) throw new RuntimeException(why);
            return null;
        }).when(rescueCases).agentAssign(anyString(), anyInt(), anyString());
        when(simulations.simulate(any())).thenAnswer(inv -> {
            SimulateRequest q = inv.getArgument(0);
            simulated.add(q);
            did.add("报备 " + q.getCaseId() + " #" + q.getSceneId());
            ReportRecord rec = new ReportRecord();
            rec.setId((long) simulated.size());
            rec.setSystemReply("请稍等");
            if (Boolean.TRUE.equals(q.getSyncPlatform())) rec.setPlatformResult(onReport.apply(q));
            return rec;
        });
        when(scenes.listCategories()).thenReturn(List.of(category(1, null, "沟通客户"), category(2, 1L, "修改信息")));
        when(scenes.listScenes()).thenReturn(List.of(scene(11, 2, "改地址"), scene(12, 2, "改电话/号码"), scene(13, 2, "改时间")));
        when(closing.cancelNow(anyString(), anyMap(), anyString())).thenAnswer(inv -> {
            did.add("取消 " + inv.getArgument(0));
            return List.of("✓ 已提交取消", "平台现在是「已取消」（40）");
        });
        when(tasks.activeTaskIds(anyString(), isNull())).thenReturn(List.of());
        service = service();
    }

    /** 同一个库上的新实例 = 后端重启 */
    private ReportRunService service() {
        ReportSteps steps = new ReportSteps(rescueCases, auth, scenes, simulations, platform, orders, closing, tasks);
        ReportRunService s = new ReportRunService(store, new TrialOrder(new OrderSubmitter(orders, auth, 1, 1)), steps, OM);
        ActionLog log = mock(ActionLog.class);
        doAnswer(inv -> notices.add(inv.<PendingActions.Pending>getArgument(0).proposal().title())).when(log).proposed(any());
        doAnswer(inv -> {
            statuses.add(inv.getArgument(1));
            ((List<?>) inv.<Map<?, ?>>getArgument(2).get("done")).forEach(l -> notices.add(String.valueOf(l)));
            return null;
        }).when(log).finished(anyString(), anyString(), any(), any(), anyLong());
        s.setActionLog(log);
        return s;
    }

    private static ReportCategory category(long id, Long parentId, String name) {
        ReportCategory c = new ReportCategory();
        c.setId(id);
        c.setParentId(parentId);
        c.setName(name);
        return c;
    }

    private static ReportScene scene(long id, long categoryId, String name) {
        ReportScene s = new ReportScene();
        s.setId(id);
        s.setCategoryId(categoryId);
        s.setName(name);
        return s;
    }

    private static Source source(int orgId, String caseId, String... sceneNames) {
        Source s = new Source();
        s.setRowNo(orgId + 1);
        s.setOrgId(orgId);
        s.setOrgName("来源" + orgId);
        s.setCaseId(caseId);
        for (String n : sceneNames) {
            Detail d = new Detail();
            d.setRowNo(100 + s.getDetails().size());
            d.setFirst("沟通客户");
            d.setSecond("修改信息");
            d.setScene(n);
            s.getDetails().add(d);
        }
        return s;
    }

    private String upload(Source... sources) {
        return (String) service.upload(ME, "用例.xlsx", new byte[]{1, 2, 3}, List.of(sources)).get("id");
    }

    private void start(String id) {
        service.start(ME, id, 1057, true, false);
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 1000 && !done.getAsBoolean(); i++) Thread.sleep(5);
        assertTrue(done.getAsBoolean(), "等了 5 秒还没好");
    }

    private ReportRun finished(String id) throws InterruptedException {
        await(() -> !store.load(id).active() && notices.size() > 1);
        return store.load(id);
    }

    /** 开始并等它跑完 */
    private ReportRun run(String id) throws InterruptedException {
        notices.clear();
        statuses.clear();
        start(id);
        return finished(id);
    }

    private static List<String> states(ReportRun r) {
        return r.getSources().stream().map(Source::getState).toList();
    }

    private static List<String> detailStates(Source s) {
        return s.getDetails().stream().map(Detail::getState).toList();
    }

    private String last() {
        return notices.get(notices.size() - 1);
    }

    // ── 正常跑完 ────────────────────────────────────────────────

    @Test
    void createsDispatchesAndReportsEverySourceInOrder() throws Exception {
        String id = upload(source(1, "", "改地址", "改电话/号码"), source(2, "2611000000009", "改地址"), source(3, "", "没有的场景"));
        ReportRun r = run(id);

        assertEquals(List.of("建单 1", "派单 900001 → 1057", "报备 900001 #11", "报备 900001 #12", "建单 3", "派单 900003 → 1057"), did,
                "表里已有订单号的来源不动");
        assertEquals(List.of("ok", "skip", "ok"), states(r));
        Source a = r.getSources().get(0);
        assertTrue(a.getCreateResult().matches("已建单（南京·故障搭电），已派给 1057"), a.getCreateResult());
        assertEquals("已模拟 #1：请稍等", a.getDetails().get(0).getLocalResult());
        assertEquals("已提交（文本说明，detailId=1），自动回复：好的", a.getDetails().get(0).getPlatformResult());
        assertEquals("跳过：本地没有这个场景", r.getSources().get(2).getDetails().get(0).getLocalResult());
        assertEquals("skip", r.getSources().get(2).getDetails().get(0).getState());

        SimulateRequest q = simulated.get(0);
        assertEquals("manual", q.getTriggerStage());
        assertEquals(1, q.getCaseFromOrgId());
        assertEquals(1, q.getRescueType());
        assertEquals("搭电", q.getRescueCategoryName());
        assertEquals(a.getVehNo(), q.getVehNo());
        assertTrue(q.getSyncPlatform());

        assertEquals(2, r.getJob().getTotal());
        assertEquals(2, r.getJob().getDone());
        assertNull(r.getJob().getMessage());
        assertEquals("报备用例批量 2 个来源（后台报备）", notices.get(0));
        assertEquals(List.of("✓ 来源1（1） 订单号 900001 报备 2/2", "✗ 来源3（3） 订单号 900003 报备 0/1", "建单 2 个，报备成功 2 条、没成 1 条"),
                notices.subList(1, notices.size()));
    }

    @Test
    void withoutPlatformSyncItOnlySimulatesLocally() throws Exception {
        onAssign = c -> "救援公司不存在";
        String id = upload(source(1, "", "改地址"));
        service.start(ME, id, 1057, false, false);
        ReportRun r = finished(id);

        assertFalse(simulated.get(0).getSyncPlatform());
        assertEquals(List.of("ok"), detailStates(r.getSources().get(0)), "只在本系统模拟，派没派出去不影响");
        assertEquals("已建单（南京·故障搭电），派单失败：救援公司不存在", r.getSources().get(0).getCreateResult());
        assertEquals("ok", r.getSources().get(0).getState());
    }

    @Test
    void aRefusedReportDoesNotStopTheRest() throws Exception {
        onReport = q -> q.getSceneId() == 11 ? "失败 [10001] 当前状态不能报备" : "已提交（文本说明，detailId=2）";
        ReportRun r = run(upload(source(1, "", "改地址", "改时间")));

        assertEquals(List.of("fail", "ok"), detailStates(r.getSources().get(0)));
        assertEquals("ok", r.getSources().get(0).getState());
        assertEquals(List.of("partial"), statuses);
    }

    @Test
    void createFailuresKeepThePlatformsWordsAndCanBeRetried() throws Exception {
        onCreate = b -> b.get("caseFromOrgId").equals(1) ? ApiResponse.fail("订单创建失败：未开通的救援项目") : ApiResponse.ok(Map.of("caseId", "900002"));
        String id = upload(source(1, "", "改地址"), source(2, "", "改地址"));
        ReportRun r = run(id);

        assertEquals(List.of("fail", "ok"), states(r));
        assertEquals("建单失败：订单创建失败：未开通的救援项目（搭电、换胎、拖车都试过了）", r.getSources().get(0).getCreateResult());
        assertEquals(List.of("pending"), detailStates(r.getSources().get(0)));
        assertThrows(IllegalStateException.class, () -> start(id), "没有要跑的了");

        did.clear();
        notices.clear();
        onCreate = b -> ApiResponse.ok(Map.of("caseId", "900001"));
        service.start(ME, id, 1057, true, true);
        r = finished(id);
        assertEquals(List.of("建单 1", "派单 900001 → 1057", "报备 900001 #11"), did, "只重试建单失败的");
        assertEquals(List.of("ok", "ok"), states(r));
    }

    // ── 停 / 继续 ───────────────────────────────────────────────

    @Test
    void stopKeepsTheRestAndContinuesFromThatScene() throws Exception {
        CountDownLatch reporting = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        onReport = q -> {
            reporting.countDown();
            wait(go);
            return "已提交（文本说明，detailId=1）";
        };
        String id = upload(source(1, "", "改地址", "改电话/号码", "改时间"), source(2, "", "改地址"));
        start(id);
        assertTrue(reporting.await(5, TimeUnit.SECONDS));
        assertEquals("stopping", OM.valueToTree(service.stop(ME, id)).at("/job/state").asString());
        go.countDown();
        ReportRun r = finished(id);

        assertEquals(List.of("part", "pending"), states(r), "手上这条做完就停");
        assertEquals(List.of("ok", "pending", "pending"), detailStates(r.getSources().get(0)));
        assertEquals("建单 1 个，报备成功 1 条，还剩 2 个来源没跑完", last());

        did.clear();
        r = run(id);
        assertEquals(List.of("报备 900001 #12", "报备 900001 #13", "建单 2", "派单 900002 → 1057", "报备 900002 #11"), did,
                "接着停下的那条跑，不重新建单");
        assertEquals(List.of("ok", "ok"), states(r));
    }

    @Test
    void stopWhileLookingForAnOpenCityLeavesTheSourceUntouched() throws Exception {
        CountDownLatch third = new CountDownLatch(3);
        onCreate = b -> {
            third.countDown();
            sleep(5);
            return ApiResponse.fail("此城市尚未开通救援");
        };
        String id = upload(source(1, "", "改地址"));
        start(id);
        assertTrue(third.await(5, TimeUnit.SECONDS));
        service.stop(ME, id);
        ReportRun r = finished(id);

        assertTrue(did.size() < 36, "没有把剩下的城市都试一遍：" + did.size());
        assertEquals(List.of("pending"), states(r));
        assertEquals("", r.getSources().get(0).getCreateResult());
        assertNull(r.getAttempt());
    }

    // ── 平台出问题 ──────────────────────────────────────────────

    @Test
    void undispatchedOrdersAreNotReportedAndAreDispatchedAgainNextTime() throws Exception {
        onAssign = c -> "救援公司不存在";
        String id = upload(source(1, "", "改地址"), source(2, "", "改地址"), source(3, "", "改地址"), source(4, "", "改地址"));
        ReportRun r = run(id);

        assertEquals(List.of("part", "part", "part", "pending"), states(r), "连着三单派不出去就停，别再建");
        assertTrue(simulated.isEmpty(), "没派出去的单平台不收报备");
        assertTrue(r.getJob().getMessage().startsWith("连续 3 单都派不出去（救援公司不存在）"), r.getJob().getMessage());
        assertEquals("✗ 来源1（1） 订单号 900001 报备 0/1，已建单（南京·故障搭电），派单失败：救援公司不存在", notices.get(1));

        did.clear();
        onAssign = c -> null;
        r = run(id);
        assertEquals("派单 900001 → 1057", did.get(0));
        assertEquals(1, did.stream().filter(x -> x.startsWith("建单")).count(), "前三单不再建");
        assertEquals(List.of("ok", "ok", "ok", "ok"), states(r));
        assertEquals("已建单（南京·故障搭电），已派给 1057", r.getSources().get(0).getCreateResult());
    }

    @Test
    void dispatchRefreshesAnExpiredTokenOnce() throws Exception {
        doAnswer(inv -> {
            did.add("派单 " + inv.getArgument(2));
            if ("tok".equals(inv.getArgument(2))) throw new RuntimeException("401 UNAUTHORIZED");
            return null;
        }).when(rescueCases).agentAssign(anyString(), anyInt(), anyString());
        ReportRun r = run(upload(source(1, "")));

        assertEquals(List.of("建单 1", "派单 tok", "派单 tok2"), did);
        assertEquals(1057, r.getSources().get(0).getAssignedTo());
    }

    @Test
    void stopsWhenThePlatformCannotBeReachedAndLeavesTheSourceForLater() throws Exception {
        onCreate = b -> ApiResponse.fail(ExternalOrderController.NOT_SENT, "拒绝连接");
        String id = upload(source(1, "", "改地址"), source(2, "", "改地址"));
        ReportRun r = run(id);

        assertEquals(1, did.size(), "后面的也不发了");
        assertEquals(List.of("pending", "pending"), states(r), "没发出去，重发没有风险");
        assertTrue(r.getJob().getMessage().contains("平台连不上"), r.getJob().getMessage());
        assertEquals(0, r.getJob().getDone());
    }

    @Test
    void anUnansweredCreateIsLookedUpInsteadOfSentAgain() throws Exception {
        onCreate = b -> {
            onPlatform.add(new LinkedHashMap<>(Map.of("caseId", "777", "vehNo", b.get("vehNo"), "userPhone", String.valueOf(b.get("userPhone")), "rescueAddress", b.get("rescueAddress"))));
            return ApiResponse.fail(ExternalOrderController.NO_ANSWER, "读超时");
        };
        ReportRun r = run(upload(source(1, "", "改地址")));

        assertEquals(List.of("建单 1", "查单", "派单 777 → 1057", "报备 777 #11"), did);
        assertEquals("777", r.getSources().get(0).getCaseId());
    }

    /** 「建单失败」里有一种其实是没收到结果：平台慢，过后才建成。重试不能再建一单 */
    @Test
    void retryingAnUnansweredCreateLooksForItFirst() throws Exception {
        Map<String, Object> late = new LinkedHashMap<>();
        onCreate = b -> {
            late.putAll(Map.of("caseId", "777", "vehNo", b.get("vehNo"), "rescueAddress", b.get("rescueAddress")));
            return ApiResponse.fail(ExternalOrderController.NO_ANSWER, "读超时");
        };
        String id = upload(source(1, "", "改地址"));
        ReportRun r = run(id);
        assertEquals(List.of("fail"), states(r));
        assertTrue(r.getSources().get(0).getCreateResult().contains("按车牌没查到新单"), r.getSources().get(0).getCreateResult());

        onPlatform.add(late);
        did.clear();
        notices.clear();
        service = service(); // 隔了一次重启也要记得
        service.start(ME, id, 1057, true, true);
        r = finished(id);
        assertEquals(List.of("查单", "派单 777 → 1057", "报备 777 #11"), did, "找到了就认回来，不再建");
        assertNull(r.getSources().get(0).getUnsure());
    }

    @Test
    void retryingAnUnansweredCreateStartsOverWhenThePlatformNeverHadIt() throws Exception {
        onCreate = b -> ApiResponse.fail(ExternalOrderController.NO_ANSWER, "读超时");
        String id = upload(source(1, "", "改地址"));
        run(id);

        onCreate = b -> ApiResponse.ok(Map.of("caseId", "900001"));
        did.clear();
        notices.clear();
        service.start(ME, id, 1057, true, true);
        assertEquals(List.of("ok"), states(finished(id)));
        assertEquals(List.of("查单", "查单", "建单 1", "派单 900001 → 1057", "报备 900001 #11"), did);
    }

    @Test
    void anUnansweredDispatchCountsWhenTheOrderIsAlreadyThere() throws Exception {
        onAssign = c -> "外部服务连接超时";
        details.put("900001", Map.of("caseStatus", 20, "caseToOrgId", 1057));
        details.put("900002", Map.of("caseStatus", 0));
        details.put("900003", Map.of("caseStatus", 10, "caseToOrgId", 1030));
        ReportRun r = run(upload(source(1, "", "改地址"), source(2, "", "改地址"), source(3, "", "改地址")));

        assertEquals(List.of("ok", "part", "part"), states(r), "平台上已经归 1057 的算派好了；没派、派给别家的不算");
        assertEquals("已建单（南京·故障搭电），已派给 1057", r.getSources().get(0).getCreateResult());
    }

    @Test
    void stopsAfterThreeUnansweredCreates() throws Exception {
        onCreate = b -> ApiResponse.fail(ExternalOrderController.NO_ANSWER, "读超时");
        ReportRun r = run(upload(source(1, ""), source(2, ""), source(3, ""), source(4, "")));

        assertEquals(List.of("fail", "fail", "fail", "pending"), states(r));
        assertEquals("连续 3 个来源都没收到平台的结果，先停下", r.getJob().getMessage());
        assertEquals(List.of("failed"), statuses);
    }

    @Test
    void stopsWhenReportsCannotReachThePlatform() throws Exception {
        onReport = q -> "失败：外部服务连接超时，请检查服务器出站网络";
        ReportRun r = run(upload(source(1, "", "改地址", "改时间"), source(2, "", "改地址", "改时间"), source(3, "", "改地址")));

        assertEquals(List.of("ok", "part", "pending"), states(r));
        assertEquals(List.of("fail", "pending"), detailStates(r.getSources().get(1)));
        assertTrue(r.getJob().getMessage().startsWith("连续 3 条报备都没交上去"), r.getJob().getMessage());
    }

    @Test
    void nothingIsSentWhenTheRunCannotBeSaved() {
        String id = upload(source(1, "", "改地址"));
        store.broken = true;
        assertThrows(IllegalStateException.class, () -> start(id));
        store.broken = false;
        assertTrue(did.isEmpty());
        assertFalse(store.load(id).active());
        assertNull(service.view(ME, id, null).get("job"), "页面上也不能显示成在跑");
    }

    // ── 重启 ────────────────────────────────────────────────────

    @Test
    void restartWhileCreatingAdoptsTheOrderIfItWasCreated() throws Exception {
        CountDownLatch creating = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        onCreate = b -> {
            onPlatform.add(new LinkedHashMap<>(Map.of("caseId", "888", "vehNo", b.get("vehNo"))));
            creating.countDown();
            wait(go);
            return ApiResponse.fail("连接断了");
        };
        String id = upload(source(1, "", "改地址"), source(2, "", "改地址"));
        ReportRun crashed = crash(id, creating, go);
        assertEquals("南京", crashed.getAttempt().getCity(), "发出去之前就存下了");

        onCreate = b -> ApiResponse.ok(Map.of("caseId", "900002"));
        service = service();
        service.resume();
        ReportRun r = finished(id);

        assertEquals(List.of("查单", "派单 888 → 1057", "报备 888 #11", "建单 2", "派单 900002 → 1057", "报备 900002 #11"), did,
                "先到平台上找，找到就接着用，不再建一单");
        assertEquals(List.of("ok", "ok"), states(r));
        assertEquals("已建单（南京·故障搭电），已派给 1057", r.getSources().get(0).getCreateResult());
        assertEquals(2, r.getJob().getDone());
        assertNull(r.getAttempt());
    }

    /** 试城市的进度只在内存里，页面手上的版本会比库里的新很多；重启后照样要收得到变化 */
    @Test
    void anOpenPageStillGetsChangesAfterARestart() throws Exception {
        CountDownLatch creating = new CountDownLatch(20);
        CountDownLatch go = new CountDownLatch(1);
        onCreate = b -> {
            creating.countDown();
            if (creating.getCount() == 0) wait(go);
            return ApiResponse.fail("该来源城市尚未开通");
        };
        String id = upload(source(1, "", "改地址"));
        crash(id, creating, go);
        long seen = ((Number) service.view(ME, id, null).get("rev")).longValue();
        // 版本号按时间走。这里一毫秒能改几十次，真的重启要几十秒，得让时间先走过去
        await(() -> System.currentTimeMillis() > seen);

        onCreate = b -> ApiResponse.ok(Map.of("caseId", "900001"));
        service = service();
        service.resume();
        assertEquals(List.of("ok"), states(finished(id)));
        assertEquals(1, ((List<?>) service.view(ME, id, seen).get("sources")).size());
    }

    @Test
    void restartWhileCreatingTriesAgainWhenThePlatformNeverGotIt() throws Exception {
        CountDownLatch creating = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        onCreate = b -> {
            creating.countDown();
            wait(go);
            return ApiResponse.fail("连接断了");
        };
        String id = upload(source(1, "", "改地址"));
        crash(id, creating, go);

        onCreate = b -> ApiResponse.ok(Map.of("caseId", "900001"));
        service = service();
        service.resume();
        ReportRun r = finished(id);
        assertEquals(List.of("查单", "查单", "建单 1", "派单 900001 → 1057", "报备 900001 #11"), did);
        assertEquals(List.of("ok"), states(r));
    }

    @Test
    void restartNeverResubmitsAReportThatMayHaveArrived() throws Exception {
        CountDownLatch reporting = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        onReport = q -> {
            reporting.countDown();
            wait(go);
            return "已提交（文本说明，detailId=1）";
        };
        String id = upload(source(1, "", "改地址", "改时间"));
        crash(id, reporting, go);

        service = service();
        service.resume();
        ReportRun r = finished(id);
        assertEquals(List.of("报备 900001 #13"), did, "重启前正在交的那条不重交");
        assertEquals(List.of("fail", "ok"), detailStates(r.getSources().get(0)));
        assertEquals("结果不明：提交时后端重启了，请到平台上核对这一条", r.getSources().get(0).getDetails().get(0).getPlatformResult());
    }

    @Test
    void aCleanShutdownFinishesTheCurrentStepAndResumesWithoutLosingAnything() throws Exception {
        CountDownLatch reporting = new CountDownLatch(1);
        onReport = q -> {
            reporting.countDown();
            sleep(100);
            return "已提交（文本说明，detailId=1）";
        };
        String id = upload(source(1, "", "改地址", "改时间"));
        start(id);
        assertTrue(reporting.await(5, TimeUnit.SECONDS));
        service.leave();

        ReportRun left = store.load(id);
        assertTrue(left.active(), "库里还是在跑，启动后接着跑");
        assertEquals(List.of("ok", "pending"), detailStates(left.getSources().get(0)), "手上那条的结果记下来了");
        assertTrue(notices.isEmpty(), "还没跑完，不弹提醒");

        service = service();
        service.resume();
        ReportRun r = finished(id);
        assertEquals(List.of("ok", "ok"), detailStates(r.getSources().get(0)));
        assertEquals(2, simulated.size());
        assertEquals(List.of("ok"), states(r));
    }

    /** 跑到 {@code where} 时进程没了：库停在那一刻，手上那次请求的结果谁也没收到 */
    private ReportRun crash(String id, CountDownLatch where, CountDownLatch go) throws Exception {
        start(id);
        assertTrue(where.await(5, TimeUnit.SECONDS));
        store.broken = true; // 之后什么都写不进去，等于进程没了
        go.countDown();
        service.leave();
        store.broken = false;
        did.clear();
        notices.clear();
        statuses.clear();
        return store.load(id);
    }

    // ── 取消测试单 ──────────────────────────────────────────────

    private void onPlatform(String caseId, String status, String statusName, String remark) {
        details.put(caseId, Map.of("caseId", caseId, "caseStatus", status, "caseStatusName", statusName, "remark", remark));
    }

    @Test
    void cancelsOnlyItsOwnOpenTestOrders() throws Exception {
        String id = upload(source(1, "", "改地址"), source(2, "2611000000002"), source(3, "2611000000003"), source(4, "2611000000004"),
                source(5, "2611000000005"), source(6, "2611000000006"), source(7, ""));
        onCreate = b -> b.get("caseFromOrgId").equals(1) ? ApiResponse.ok(Map.of("caseId", "2612000000001")) : ApiResponse.fail("不让建");
        run(id);
        onPlatform("2612000000001", "10", "已派单", "报备用例批量自动建单");
        onPlatform("2611000000002", "40", "已取消", "报备用例批量自动建单");
        onPlatform("2611000000003", "36", "已完成", "报备用例批量自动建单");
        onPlatform("2611000000004", "25", "救援中", "客户着急");
        onPlatform("2611000000005", "20", "供应商已签收", "自费救援，未付款；新增报备自动建单");
        when(tasks.activeTaskIds(eq("2611000000005"), isNull())).thenReturn(List.of("t1"));

        did.clear();
        notices.clear();
        assertEquals(6, OM.valueToTree(service.cancelOrders(ME, id)).at("/job/total").asInt());
        ReportRun r = finished(id);

        assertEquals(List.of("取消 2612000000001"), did, "真正动手的只有这一单");
        assertEquals(List.of("ok 已取消", "ok 之前已经取消了", "skip 已经是「已完成」，不用取消", "skip 备注看不出是这里建的测试单，没有取消",
                        "skip 本系统正在模拟这一单，先停掉模拟再取消", "fail 查不到这一单：查无此单", " "),
                r.getSources().stream().map(s -> s.getCancelState() + " " + s.getCancelResult()).toList());
        assertEquals("报备用例批量 6 单（后台取消测试单）", notices.get(0));
        assertEquals("取消 2 单，跳过 3 单，失败 1 单", last());

        // 取消过的不再取消，也不再报备
        assertEquals(4, OM.valueToTree(service.cancelOrders(ME, id)).at("/job/total").asInt());
        await(() -> !store.load(id).active());
        assertThrows(IllegalStateException.class, () -> start(id));
    }

    @Test
    void aCancelThatDidNotTakeEffectIsReportedAsFailed() throws Exception {
        String id = upload(source(1, "2611000000001"));
        onPlatform("2611000000001", "10", "已派单", "报备用例批量自动建单");
        when(closing.cancelNow(anyString(), anyMap(), anyString())).thenAnswer(inv -> List.of("✓ 已提交取消", "平台现在是「已派单」（10）"));
        notices.clear();
        service.cancelOrders(ME, id);

        Source s = finished(id).getSources().get(0);
        assertEquals("fail", s.getCancelState());
        assertEquals("平台回了成功，但平台现在是「已派单」（10）", s.getCancelResult());
    }

    @Test
    void cancelledSourcesAreLeftOutWhenContinuing() throws Exception {
        onAssign = c -> c.equals("900001") ? "救援公司不存在" : null;
        String id = upload(source(1, "", "改地址"), source(2, "", "改地址"));
        assertEquals(List.of("part", "ok"), states(run(id)));
        details.put("900001", Map.of("caseStatus", "0", "remark", "报备用例批量自动建单"));
        details.put("900002", Map.of("caseStatus", "10", "remark", "报备用例批量自动建单"));
        notices.clear();
        service.cancelOrders(ME, id);
        finished(id);

        assertThrows(IllegalStateException.class, () -> start(id), "单都取消了，没什么可跑的");
    }

    @Test
    void cancellingCanBeStoppedAndResumedAfterARestart() throws Exception {
        List<Source> many = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            many.add(source(i, "26110000000" + (10 + i)));
            onPlatform("26110000000" + (10 + i), "10", "已派单", "报备用例批量自动建单");
        }
        String id = upload(many.toArray(new Source[0]));
        CountDownLatch four = new CountDownLatch(4);
        CountDownLatch go = new CountDownLatch(1);
        Set<String> cancelled = ConcurrentHashMap.newKeySet();
        when(closing.cancelNow(anyString(), anyMap(), anyString())).thenAnswer(inv -> {
            four.countDown();
            wait(go);
            assertTrue(cancelled.add(inv.getArgument(0)), "同一单不取消两次");
            return List.of("平台现在是「已取消」（40）");
        });
        service.cancelOrders(ME, id);
        assertTrue(four.await(5, TimeUnit.SECONDS), "四单一起取消");
        assertThrows(IllegalStateException.class, () -> start(id), "取消的时候不能跑");
        Thread closer = new Thread(() -> service.leave());
        closer.start();
        Thread.sleep(50);
        go.countDown();
        closer.join(5000);
        assertEquals(4, cancelled.size(), "关闭时手上的做完，剩下的留着");
        assertTrue(store.load(id).active());

        service = service();
        service.resume();
        ReportRun r = finished(id);
        assertEquals(12, cancelled.size());
        assertEquals(12, r.getJob().getDone());
        assertEquals("取消 12 单", last());
    }

    // ── 新增报备 ────────────────────────────────────────────────

    @Test
    void stoppingACancelLeavesTheRestAsTheyWere() throws Exception {
        List<Source> six = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            six.add(source(i, "2611000000" + (10 + i)));
            onPlatform("2611000000" + (10 + i), "10", "已派单", "报备用例批量自动建单");
        }
        String id = upload(six.toArray(new Source[0]));
        CountDownLatch four = new CountDownLatch(4);
        CountDownLatch go = new CountDownLatch(1);
        when(closing.cancelNow(anyString(), anyMap(), anyString())).thenAnswer(inv -> {
            four.countDown();
            wait(go);
            return List.of("平台现在是「已取消」（40）");
        });
        service.cancelOrders(ME, id);
        assertTrue(four.await(5, TimeUnit.SECONDS));
        service.stop(ME, id);
        go.countDown();
        assertEquals(List.of("ok", "ok", "ok", "ok", "", ""), finished(id).getSources().stream().map(Source::getCancelState).toList(),
                "没轮到的恢复原样，不能一直显示在取消");
        assertEquals("取消 4 单", last());

        notices.clear();
        service.cancelOrders(ME, id);
        assertEquals(2, finished(id).getJob().getTotal(), "再点一次只做剩下的");
        assertEquals("取消 2 单", last());
    }

    private static ReportRunService.AddRequest add(int count, Pick... picks) {
        return new ReportRunService.AddRequest(1000123, "人保", 1057, count, "测试说明", List.of(picks));
    }

    private void catalog(String... names) {
        when(platform.catalog(1000123, 1)).thenReturn(new Catalog(java.util.Arrays.stream(names)
                .map(n -> new SceneOption("沟通客户", n, -1, "文本说明", true, "通用")).toList(), Map.of()));
        when(platform.submit(any())).thenAnswer(inv -> {
            submitted.add(inv.getArgument(0));
            return "已提交（文本说明，detailId=1）";
        });
    }

    private ReportRun add(ReportRunService.AddRequest q) throws InterruptedException {
        notices.clear();
        return finished((String) service.add(ME, q).get("id"));
    }

    @Test
    void addReportsRandomApplicableScenesRoundByRound() throws Exception {
        catalog("改地址", "改电话/号码");
        ReportRun r = add(add(5));

        assertEquals(5, submitted.size());
        assertEquals(Set.of("改地址", "改电话/号码"), new HashSet<>(submitted.stream().limit(2).map(Submission::getSceneName).toList()), "每轮每个场景各一次");
        Submission s = submitted.get(0);
        assertEquals("900001000123", s.getCaseId());
        assertEquals(1000123, s.getCompanyId());
        assertEquals("沟通客户", s.getFirstName());
        assertEquals("沟通客户 / " + s.getSceneName(), s.getScenePath());
        assertEquals("测试说明", s.getRemark());
        assertEquals(List.of("ok"), states(r));
        assertEquals("新增报备 人保（1000123）（后台报备）", notices.get(0));
        assertTrue(simulated.isEmpty(), "不经本地场景");
    }

    @Test
    void addWithChosenScenesReportsEachAtLeastOnce() throws Exception {
        catalog("别的场景");
        add(add(1, new Pick("沟通客户", "甲", "文本说明"), new Pick("沟通客户", "乙", "预约时间")));
        assertEquals(Set.of("甲", "乙"), new HashSet<>(submitted.stream().map(Submission::getSceneName).toList()), "选了两个，条数填 1 也要各报一次");

        submitted.clear();
        add(add(3, new Pick("沟通客户", "甲", "文本说明"), new Pick("沟通客户", "乙", "预约时间")));
        assertEquals(3, submitted.size());
    }

    @Test
    void addUsesItsOwnRemarkOnTheOrder() throws Exception {
        catalog("改地址");
        List<Object> remarks = new CopyOnWriteArrayList<>();
        onCreate = b -> {
            remarks.add(b.get("remark"));
            return ApiResponse.ok(Map.of("caseId", "1"));
        };
        add(add(1));
        assertEquals(List.of("新增报备自动建单"), remarks);
    }

    @Test
    void addWithNothingToReportSaysSo() throws Exception {
        catalog();
        Source s = add(add(2)).getSources().get(0);
        assertEquals("fail", s.getState());
        assertEquals("已建单（南京·故障搭电），已派给 1057；平台上没有适用于该订单的报备场景，没报", s.getCreateResult());
    }

    @Test
    void addContinuesAfterTheSceneListCouldNotBeRead() throws Exception {
        when(platform.catalog(1000123, 1)).thenThrow(new IllegalStateException("查平台报备场景失败：外部服务连接超时"));
        ReportRun r = add(add(2));
        assertEquals(List.of("part"), states(r));
        assertTrue(r.getSources().get(0).getCreateResult().endsWith("；查平台报备场景失败：外部服务连接超时"));

        org.mockito.Mockito.reset(platform);
        catalog("改地址");
        did.clear();
        r = run(r.getId());
        assertTrue(did.isEmpty(), "不重新建单、派单：" + did);
        assertEquals(2, submitted.size());
        assertEquals("已建单（南京·故障搭电），已派给 1057", r.getSources().get(0).getCreateResult(), "上次的失败原因不留着");
    }

    @Test
    void addChecksItsInput() {
        for (ReportRunService.AddRequest q : List.of(
                new ReportRunService.AddRequest(null, "", 1057, 1, "", List.of()),
                new ReportRunService.AddRequest(1, "", 0, 1, "", List.of()),
                new ReportRunService.AddRequest(1, "", 1057, 0, "", List.of()),
                new ReportRunService.AddRequest(1, "", 1057, 201, "", List.of()))) {
            assertThrows(IllegalArgumentException.class, () -> service.add(ME, q));
        }
        assertTrue(did.isEmpty());
        assertTrue(store.bodies.isEmpty());
    }

    // ── 列表 / 权限 ─────────────────────────────────────────────

    @Test
    void onlyOneRunAtATimePerPage() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        catalog("改地址");
        onReport = q -> {
            wait(go);
            return "已提交";
        };
        String first = upload(source(1, "", "改地址"));
        start(first);
        String second = upload(source(2, "", "改地址"));
        assertEquals("「用例.xlsx」还在跑，等它跑完或停掉再开始", assertThrows(IllegalStateException.class, () -> start(second)).getMessage());
        assertThrows(IllegalStateException.class, () -> start(first), "同一次不能开始两遍");
        assertThrows(IllegalStateException.class, () -> service.cancelOrders(ME, first), "跑着的时候不能取消");
        assertNotNull(service.add(ME, add(1)), "另一个页面不受影响");
        go.countDown();
        finished(first);
        start(second);
    }

    @Test
    void othersCannotSeeOrTouchMyRuns() {
        String id = upload(source(1, "", "改地址"));
        assertTrue(service.list("ui", "cases").isEmpty());
        for (Runnable x : List.<Runnable>of(() -> service.view("ui", id, null), () -> service.file("ui", id), () -> service.stop("ui", id),
                () -> service.start("ui", id, 1057, true, false), () -> service.cancelOrders("ui", id))) {
            assertThrows(IllegalArgumentException.class, x::run);
        }
        assertArrayEquals(new byte[]{1, 2, 3}, service.file(ME, id));
    }

    @Test
    void keepsTheLastTenRunsAndDropsTablesThatWereNeverStarted() throws Exception {
        String unused = upload(source(1, "", "改地址"));
        String first = upload(source(1, "", "改地址"));
        assertThrows(IllegalArgumentException.class, () -> service.view(ME, unused, null), "换了一张表，没跑过的那张不要了");
        run(first);
        for (int i = 0; i < 9; i++) run(upload(source(1, "", "改地址")));
        assertEquals(10, service.list(ME, "cases").size());
        assertNotNull(service.view(ME, first, null));

        String latest = upload(source(1, "", "改地址"));
        assertEquals(10, service.list(ME, "cases").size());
        assertEquals(latest, service.list(ME, "cases").get(0).get("id"));
        assertThrows(IllegalArgumentException.class, () -> service.view(ME, first, null), "最早的一次清掉");
    }

    @Test
    void theViewOnlySendsWhatChanged() throws Exception {
        String id = upload(source(1, "", "改地址"), source(2, "2611000000009", "改地址"));
        long rev = ((Number) service.view(ME, id, null).get("rev")).longValue();
        assertEquals(0, ((List<?>) service.view(ME, id, rev).get("sources")).size());
        run(id);
        var changed = OM.valueToTree(service.view(ME, id, rev)).at("/sources");
        assertEquals(1, changed.size(), "跳过的来源没变过");
        assertEquals(1, changed.get(0).get("orgId").asInt());
        assertEquals("ok", changed.at("/0/details/0/state").asString());
    }

    @Test
    void theUploadKeepsOnlyWhatTheSheetSays() {
        Source s = source(1, " 2611000000009 ", "改地址");
        s.setState("ok");
        s.setCancelState("ok");
        s.setAssignedTo(5);
        s.setCreateResult("已建单");
        s.getDetails().get(0).setState("ok");
        s.getDetails().get(0).setPlatformResult("已提交（旧）");
        Source got = store.load(upload(s)).getSources().get(0);

        assertEquals("2611000000009", got.getCaseId());
        assertEquals("skip", got.getState());
        assertEquals("", got.getCancelState());
        assertNull(got.getAssignedTo());
        assertEquals("已建单", got.getCreateResult());
        assertEquals("已提交（旧）", got.getDetails().get(0).getPlatformResult(), "表里原来的结果照样显示");
        assertEquals("pending", got.getDetails().get(0).getState());

        s.setCaseId("");
        s.setCreateResult("建单失败：上次的原因");
        got = store.load(upload(s)).getSources().get(0);
        assertEquals("pending", got.getState());
        assertEquals("建单失败：上次的原因", got.getCreateResult(), "上次为什么没建成，跑之前还看得到");
        assertEquals("", got.getDetails().get(0).getPlatformResult(), "要重新跑的，旧的报备结果不能算进这一次");
    }

    @Test
    void theUploadIsChecked() {
        assertThrows(IllegalArgumentException.class, () -> service.upload(ME, "x", new byte[0], List.of(source(1, ""))));
        assertThrows(IllegalArgumentException.class, () -> service.upload(ME, "x", new byte[]{1}, List.of()));
        assertThrows(IllegalArgumentException.class, () -> service.upload(ME, "x", new byte[6 * 1024 * 1024], List.of(source(1, ""))));
        assertThrows(IllegalArgumentException.class, () -> service.upload(ME, "x", new byte[]{1}, List.of(source(0, ""))));
        assertThrows(IllegalArgumentException.class, () -> service.upload(ME, "x", new byte[]{1}, Collections.nCopies(501, source(1, ""))));
        assertTrue(store.bodies.isEmpty());
    }

    private static void wait(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
