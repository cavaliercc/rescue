package com.rescue.multiorder;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.agent.ActionLog;
import com.rescue.agent.BatchSimulation;
import com.rescue.agent.PendingActions;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 待发列表：发单在后台做完、结果不明时先查再说、重启后接着发、版本不对不覆盖 */
class MultiOrderServiceTest {

    private static final String ME = "admin";
    private static final int NO_ANSWER = ExternalOrderController.NO_ANSWER;

    /** 按 JSON 文本存，和真库一样：存进去之后再改内存里的对象不影响它 */
    private static final class MemoryStore extends MultiOrderStore {
        final ObjectMapper om = JsonMapper.builderWithJackson2Defaults().build();
        final Map<String, String> json = new ConcurrentHashMap<>();
        final Map<String, Boolean> sending = new ConcurrentHashMap<>();
        volatile boolean broken;

        MemoryStore() {
            super(null, null);
        }

        @Override
        public void save(Saved s, boolean isSending) {
            put(s, isSending);
        }

        @Override
        public void progress(Saved s, boolean isSending) {
            Saved old = load(s.owner(), s.page());
            put(new Saved(s.owner(), s.page(), s.rev(), s.rows(), s.job(), old.bodies(), old.simBatchIds()), isSending);
        }

        private void put(Saved s, boolean isSending) {
            if (broken) throw new IllegalStateException("库连不上");
            try {
                json.put(s.owner() + s.page(), om.writeValueAsString(s));
                sending.put(s.owner() + s.page(), isSending);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public Saved load(String owner, String page) {
            String t = json.get(owner + page);
            try {
                return t == null ? null : om.readValue(t, Saved.class);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public List<Saved> sending() {
            List<Saved> out = new ArrayList<>();
            json.forEach((k, v) -> {
                if (!sending.get(k)) return;
                try {
                    out.add(om.readValue(v, Saved.class));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            return out;
        }
    }

    private final MemoryStore store = new MemoryStore();
    private ExternalOrderController orders;
    private ExternalAuthController auth;
    private BatchSimulation batches;
    private final PreAcceptService accepts = mock(PreAcceptService.class);
    /** 车牌 → 平台怎么答；没写的一律成功，单号按顺序给 */
    private final Map<String, ApiResponse<Object>> answers = new ConcurrentHashMap<>();
    private final List<String> sent = new CopyOnWriteArrayList<>();
    /** 平台订单列表 */
    private final List<Map<String, Object>> onPlatform = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        auth = mock(ExternalAuthController.class);
        batches = mock(BatchSimulation.class);
        when(auth.getCachedToken()).thenReturn("tok");
        when(auth.getCachedToken(true)).thenReturn("tok2");
        when(orders.createOrder(anyMap(), anyString())).thenAnswer(inv -> {
            Map<String, Object> body = inv.getArgument(0);
            String plate = String.valueOf(body.get("vehNo"));
            sent.add(plate);
            ApiResponse<Object> r = answers.get(plate);
            return r != null ? r : ApiResponse.ok(Map.of("caseId", "90000" + sent.size(), "retCode", 1));
        });
        when(orders.queryOrderManage(anyMap())).thenAnswer(inv -> ApiResponse.ok(Map.of("list", onPlatform, "totalNum", onPlatform.size())));
    }

    private MultiOrderService service() {
        return new MultiOrderService(store, new OrderSubmitter(orders, auth, 1, 1), batches, accepts);
    }

    @Test
    void onlyThePreDispatchPageCarriesTheAcceptProgress() {
        when(accepts.view(ME)).thenReturn(Map.of("accept", "进度", "pre", Map.of("900001", "结果")));
        MultiOrderService s = service();
        assertEquals("进度", s.view(ME, "predispatch", null).get("accept"));
        assertFalse(s.view(ME, "order", null).containsKey("accept"));
    }

    @Test
    void acceptsOnlyForOrdersOnTheList() {
        MultiOrderService s = service();
        Map<String, Object> created = new LinkedHashMap<>(rows("A").get(0));
        created.put("caseId", "900001");
        s.save(ME, "predispatch", 0, List.of(created, rows("B").get(0)));
        List<PreAcceptService.Entry> entries = List.of(new PreAcceptService.Entry());
        s.accept(ME, entries, 500);
        verify(accepts).start(ME, entries, 500, java.util.Set.of("900001"));
    }

    private static List<Map<String, Object>> rows(String... plates) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String p : plates) {
            out.add(new LinkedHashMap<>(Map.of("key", "k" + p, "vehNo", p, "userPhone", "138" + p, "status", "pending", "caseId", "")));
        }
        return out;
    }

    private static Map<String, Map<String, Object>> bodies(String... plates) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (String p : plates) {
            out.put("k" + p, Map.of("vehNo", p, "userPhone", "138" + p, "caseFromOrgId", 1069, "rescueAddress", "南京某路"));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Map<String, Object> view, String plate) {
        return ((List<Map<String, Object>>) view.get("rows")).stream().filter(r -> plate.equals(r.get("vehNo"))).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> job(Map<String, Object> view) {
        return (Map<String, Object>) view.get("job");
    }

    private static Map<String, Object> awaitSent(MultiOrderService s) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            Map<String, Object> v = s.view(ME, "order", null);
            if ("finished".equals(job(v).get("state"))) return v;
            Thread.sleep(10);
        }
        throw new AssertionError("发单没结束：" + s.view(ME, "order", null));
    }

    @Test
    void sendsEveryChosenRowInTheBackgroundAndKeepsTheOrderNumbers() throws Exception {
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A", "B", "C"), bodies("A", "C"), 0);
        Map<String, Object> v = awaitSent(s);

        assertEquals(List.of("A", "C"), sent, "只发选中的，按列表顺序");
        assertEquals("900001", row(v, "A").get("caseId"));
        assertEquals("ok", row(v, "A").get("status"));
        assertEquals("pending", row(v, "B").get("status"));
        assertEquals(2, job(v).get("ok"));
        // 换个进程读：单号还在
        assertEquals("900002", row(service().view(ME, "order", null), "C").get("caseId"));
        // 建过的不能再发
        List<Map<String, Object>> again = rows("A");
        again.get(0).put("caseId", "900001");
        long rev = ((Number) v.get("rev")).longValue();
        assertThrows(IllegalArgumentException.class, () -> s.send(ME, "order", rev, again, bodies("A"), 0));
    }

    @Test
    void theRowIsMarkedInTheDatabaseBeforeThePlatformIsCalled() throws Exception {
        List<Object> stateInDb = new CopyOnWriteArrayList<>();
        when(orders.createOrder(anyMap(), anyString())).thenAnswer(inv -> {
            stateInDb.add(store.load(ME, "order").rows().get(0).get("status"));
            return ApiResponse.ok(Map.of("caseId", "1"));
        });
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A"), bodies("A"), 0);
        awaitSent(s);
        assertEquals(List.of("sending"), stateInDb);
    }

    @Test
    void anExpiredTokenIsRefreshedOnce() throws Exception {
        when(orders.createOrder(anyMap(), eq("tok"))).thenReturn(ApiResponse.fail("创建失败: 401 Unauthorized"));
        when(orders.createOrder(anyMap(), eq("tok2"))).thenReturn(ApiResponse.ok(Map.of("caseId", "77")));
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A"), bodies("A"), 0);
        assertEquals("77", row(awaitSent(s), "A").get("caseId"));
    }

    @Test
    void anUnansweredOrderIsLookedUpInsteadOfBeingSentAgain() throws Exception {
        answers.put("A", ApiResponse.fail(NO_ANSWER, "超时"));
        answers.put("B", ApiResponse.fail(NO_ANSWER, "超时"));
        // A 其实建成了；平台把手机号打了码也要认得出
        onPlatform.add(Map.of("caseId", "555", "vehNo", "A", "userPhone", "138****", "rescueAddress", "南京某路"));
        onPlatform.add(Map.of("caseId", "444", "vehNo", "B", "userPhone", "别人的电话"));
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A", "B", "C"), bodies("A", "B", "C"), 0);
        Map<String, Object> v = awaitSent(s);

        assertEquals(List.of("A", "B", "C"), sent, "每单只发一次");
        assertEquals("555", row(v, "A").get("caseId"));
        assertTrue(String.valueOf(row(v, "A").get("message")).contains("已经建成"));
        assertEquals("fail", row(v, "B").get("status"), "同车牌但手机号对不上的不是这一单");
        assertTrue(String.valueOf(row(v, "B").get("message")).contains("可以重新提交"));
        assertEquals("ok", row(v, "C").get("status"));
    }

    /** 平台把地址改写过：认不准就让人核对，不能说「没查到，可以重新提交」（平台订单删不掉） */
    @Test
    void anUnansweredOrderWithARewrittenAddressIsNeverCalledMissing() throws Exception {
        answers.put("A", ApiResponse.fail(NO_ANSWER, "超时"));
        onPlatform.add(Map.of("caseId", "555", "vehNo", "A", "userPhone", "138A", "rescueAddress", "江苏省南京某路"));
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A"), bodies("A"), 0);
        Map<String, Object> a = row(awaitSent(s), "A");
        assertEquals("fail", a.get("status"));
        String msg = String.valueOf(a.get("message"));
        assertTrue(msg.contains("555") && msg.contains("核对") && !msg.contains("可以重新提交"), msg);
    }

    @Test
    void anErrorAfterSendingDoesNotTurnTheRowBackIntoNotSent() throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> broken = mock(Map.class);
        when(broken.get(any())).thenThrow(new IllegalStateException("解析不了"));
        answers.put("A", ApiResponse.ok(broken));
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A", "B"), bodies("A", "B"), 0);
        Map<String, Object> v = awaitSent(s);
        assertEquals("fail", row(v, "A").get("status"));
        assertTrue(String.valueOf(row(v, "A").get("message")).contains("可能已经建成"), String.valueOf(row(v, "A").get("message")));
        assertEquals(List.of("A"), sent, "后面的先不发");
        assertEquals("pending", row(v, "B").get("status"));
    }

    @Test
    void anOrderAlreadyInTheListIsNotAdoptedTwice() throws Exception {
        answers.put("A", ApiResponse.fail(NO_ANSWER, "超时"));
        onPlatform.add(Map.of("caseId", "555", "vehNo", "A"));
        List<Map<String, Object>> list = rows("A");
        Map<String, Object> earlier = new LinkedHashMap<>(Map.of("key", "old", "vehNo", "A", "status", "ok", "caseId", "555"));
        list.add(earlier);
        MultiOrderService s = service();
        s.send(ME, "order", 0, list, bodies("A"), 0);
        assertEquals("fail", row(awaitSent(s), "A").get("status"));
    }

    @Test
    void whenThePlatformIsSilentTheRestIsNotSent() throws Exception {
        answers.put("A", ApiResponse.fail(NO_ANSWER, "超时"));
        when(orders.queryOrderManage(anyMap())).thenReturn(ApiResponse.fail("外部服务不可达"));
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A", "B", "C"), bodies("A", "B", "C"), 0);
        Map<String, Object> v = awaitSent(s);
        assertEquals(List.of("A"), sent);
        assertTrue(String.valueOf(row(v, "A").get("message")).contains("可能已经建成"));
        assertEquals("pending", row(v, "B").get("status"));
        assertEquals("没拿到平台的结果，剩下 2 单先不提交", job(v).get("message"));
    }

    @Test
    void threeIdenticalFailuresInARowStopTheRest() throws Exception {
        for (String p : List.of("B", "C", "D", "E", "F")) answers.put(p, ApiResponse.fail("来源未开通"));
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A", "B", "C", "D", "E", "F"), bodies("A", "B", "C", "D", "E", "F"), 0);
        Map<String, Object> v = awaitSent(s);
        assertEquals(List.of("A", "B", "C", "D"), sent);
        assertEquals("pending", row(v, "E").get("status"));
        assertEquals("连续 3 单都因为「来源未开通」失败，剩下 2 单没有提交", job(v).get("message"));
    }

    @Test
    void stoppingLetsTheCurrentOrderFinish() throws Exception {
        CountDownLatch sending = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        when(orders.createOrder(anyMap(), anyString())).thenAnswer(inv -> {
            sending.countDown();
            assertTrue(go.await(5, TimeUnit.SECONDS));
            return ApiResponse.ok(Map.of("caseId", "1"));
        });
        MultiOrderService s = service();
        s.send(ME, "order", 0, rows("A", "B"), bodies("A", "B"), 5000);
        assertTrue(sending.await(5, TimeUnit.SECONDS));
        assertEquals("stopping", job(s.stop(ME, "order")).get("state"));
        assertThrows(IllegalStateException.class, () -> s.send(ME, "order", 0, rows("A"), bodies("A"), 0), "没停下来之前不能再发");
        go.countDown();
        Map<String, Object> v = awaitSent(s);
        assertEquals("1", row(v, "A").get("caseId"));
        assertEquals("pending", row(v, "B").get("status"));
    }

    @Test
    void sendingCarriesOnAfterARestart() throws Exception {
        // 重启前：A 发完，B 正在提交，C 还没轮到
        List<Map<String, Object>> list = rows("A", "B", "C");
        list.get(0).putAll(Map.of("status", "ok", "caseId", "111"));
        list.get(1).put("status", "sending");
        Map<String, Object> job = new LinkedHashMap<>(Map.of("total", 3, "done", 1, "ok", 1, "fail", 0, "intervalMs", 0,
                "startedAt", "2026-12-23 10:00:00", "stopped", false));
        store.save(new MultiOrderStore.Saved(ME, "order", 7, list, job, bodies("A", "B", "C"), List.of("BATCH_1")), true);
        onPlatform.add(Map.of("caseId", "222", "vehNo", "B"));
        when(batches.status("BATCH_1")).thenThrow(new IllegalStateException("没有批次 BATCH_1"));

        MultiOrderService s = service();
        s.resumeSending();
        Map<String, Object> v = awaitSent(s);

        assertEquals(List.of("C"), sent, "正在提交的那单先查，查到就不重发");
        assertEquals("111", row(v, "A").get("caseId"));
        assertEquals("222", row(v, "B").get("caseId"));
        assertEquals("ok", row(v, "C").get("status"));
        assertEquals(3, job(v).get("ok"));
        assertFalse(store.sending.get(ME + "order"));
    }

    @Test
    void stoppedJustBeforeARestartStillSettlesTheOrderInFlight() throws Exception {
        List<Map<String, Object>> list = rows("A", "B");
        list.get(0).put("status", "sending");
        Map<String, Object> job = new LinkedHashMap<>(Map.of("total", 2, "done", 0, "ok", 0, "fail", 0, "intervalMs", 0,
                "startedAt", "2026-12-23 10:00:00", "stopped", true));
        store.save(new MultiOrderStore.Saved(ME, "order", 7, list, job, bodies("A", "B"), List.of()), true);
        onPlatform.add(Map.of("caseId", "222", "vehNo", "A"));
        MultiOrderService s = service();
        s.resumeSending();
        Map<String, Object> v = awaitSent(s);
        assertEquals("222", row(v, "A").get("caseId"));
        assertEquals("pending", row(v, "B").get("status"));
        assertTrue(sent.isEmpty());
    }

    @Test
    void nothingIsSentWhenTheListCannotBeSaved() {
        MultiOrderService s = service();
        s.save(ME, "order", 0, rows("A"));
        store.broken = true;
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> s.send(ME, "order", 1, rows("A"), bodies("A"), 0));
        assertTrue(e.getMessage().contains("没有开始发单"), e.getMessage());
        verify(orders, never()).createOrder(anyMap(), anyString());
        assertNull(s.view(ME, "order", null).get("job"));
        assertEquals(1L, s.view(ME, "order", null).get("rev"));
    }

    @Test
    void anOutdatedPageDoesNotOverwriteNewerChanges() {
        MultiOrderService s = service();
        assertEquals(1L, s.save(ME, "order", 0, rows("A")).get("rev"));
        Map<String, Object> refused = s.save(ME, "order", 0, rows("B"));
        assertEquals(true, refused.get("conflict"));
        assertEquals("A", row(refused, "A").get("vehNo"));
        assertEquals(true, s.send(ME, "order", 0, rows("B"), bodies("B"), 0).get("conflict"));
        assertTrue(sent.isEmpty());

        assertNull(s.view(ME, "order", 1L).get("rows"), "没变就不重传");
        assertTrue(((List<?>) s.view("别人", "order", null).get("rows")).isEmpty(), "每人一份");
        assertTrue(((List<?>) s.view(ME, "predispatch", null).get("rows")).isEmpty(), "两个页面各一份");
        assertThrows(IllegalArgumentException.class, () -> s.view(ME, "别的页面", null));
        assertThrows(IllegalArgumentException.class, () -> s.save(ME, "order", 1, rows("A", "A")), "编号不能重复");
    }

    @Test
    void simulationResultsAreMergedAndTheLatestRunWins() {
        MultiOrderService s = service();
        List<Map<String, Object>> list = rows("A", "B");
        list.get(0).put("caseId", "111");
        list.get(1).put("caseId", "222");
        s.save(ME, "order", 0, list);
        BatchSimulation.Params p = new BatchSimulation.Params(List.of("111", "222"), List.of("hu"), null, 60, 30, 5, true, true);
        when(batches.startFromPage(any(), eq(ME), eq("多订单发起"))).thenReturn("BATCH_1", "BATCH_2");
        when(batches.status("BATCH_1")).thenReturn(Map.of("batchId", "BATCH_1", "state", "finished", "items", List.of(
                Map.of("caseId", "111", "state", "failed"), Map.of("caseId", "222", "state", "done"))));
        when(batches.status("BATCH_2")).thenReturn(Map.of("batchId", "BATCH_2", "state", "running", "items", List.of(
                Map.of("caseId", "111", "state", "running"))));
        when(batches.activeSummary()).thenReturn(Map.of("batchId", "BATCH_2"));
        s.simulate(ME, "order", p);
        Map<String, Object> v = s.simulate(ME, "order", p);

        assertEquals("running", ((Map<?, ?>) ((Map<?, ?>) v.get("sim")).get("111")).get("state"));
        assertEquals("done", ((Map<?, ?>) ((Map<?, ?>) v.get("sim")).get("222")).get("state"));
        assertEquals("BATCH_2", ((Map<?, ?>) v.get("simBatch")).get("batchId"));
        assertNull(v.get("otherBatch"), "自己这批不算别人的");
        when(batches.activeSummary()).thenReturn(Map.of("batchId", "BATCH_9", "owner", "admin"));
        assertEquals("BATCH_9", ((Map<?, ?>) service().view(ME, "order", null).get("otherBatch")).get("batchId"));
    }

    @Test
    void theReminderListsWhatHappened() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        MultiOrderService s = service();
        s.setActionLog(new ActionLog() {
            @Override
            public void proposed(PendingActions.Pending p) {
                log.add(p.owner() + "|" + p.tool() + "|" + p.proposal().title());
            }

            @Override
            public void finished(String id, String status, Object result, String error, long durationMs) {
                log.add(status + "|" + result);
            }

            @Override
            public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
                return Map.of();
            }
        });
        answers.put("B", ApiResponse.fail("来源未开通"));
        List<Map<String, Object>> list = rows("A", "B");
        list.add(new LinkedHashMap<>(Map.of("key", "old", "vehNo", "早先的", "status", "ok", "caseId", "800001", "sentAt", "2026-12-01 08:00:00")));
        s.send(ME, "order", 0, list, bodies("A", "B"), 0);
        awaitSent(s);
        for (int i = 0; i < 200 && log.size() < 2; i++) Thread.sleep(10);
        assertFalse(log.get(1).contains("早先的"), "只列这次发的：" + log.get(1));
        assertEquals("admin|multi_order_send|多订单发起 2 单（后台发单）", log.get(0));
        assertTrue(log.get(1).startsWith("partial|") && log.get(1).contains("A 订单号 900001") && log.get(1).contains("B：来源未开通")
                && log.get(1).contains("成功 1 单，失败 1 单"), log.get(1));
    }
}
