package com.rescue.multiorder;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.agent.ActionLog;
import com.rescue.agent.PendingActions;
import com.rescue.dto.ApiResponse;
import com.rescue.multiorder.PreAcceptService.Entry;
import com.rescue.multiorder.PreAcceptService.Run;
import com.rescue.service.PreDispatchService;
import com.rescue.service.PreDispatchService.Accepted;
import com.rescue.service.PreDispatchService.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 预派单接单：在后台一条一条报、先落库再动平台、重启接着报、连不上就停 */
class PreAcceptServiceTest {

    private static final String ME = "admin";
    private static final Set<String> LIST = Set.of("260001", "260002", "260003", "260004", "260005");

    /** 按 JSON 文本存，和真库一样 */
    private static final class MemoryStore extends PreAcceptStore {
        final ObjectMapper om = JsonMapper.builderWithJackson2Defaults().build();
        final Map<String, String> json = new ConcurrentHashMap<>();
        volatile boolean broken;

        MemoryStore() {
            super(null, null);
        }

        @Override
        public synchronized void save(Run r) {
            if (broken) throw new IllegalStateException("库连不上");
            try {
                json.put(r.getOwner(), om.writeValueAsString(r));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public synchronized Run load(String owner) {
            try {
                return json.containsKey(owner) ? om.readValue(json.get(owner), Run.class) : null;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public synchronized List<Run> active() {
            return json.keySet().stream().map(this::load).filter(Run::active).toList();
        }

        Map<String, String> states() {
            Map<String, String> out = new LinkedHashMap<>();
            for (Entry e : load(ME).getEntries()) out.put(e.getCaseId() + "/" + e.getOrgId(), e.getState());
            return out;
        }
    }

    private final MemoryStore store = new MemoryStore();
    private PreDispatchService platform;
    private final List<String> sent = new CopyOnWriteArrayList<>();
    /** 平台怎么答；默认都接上 */
    private volatile Function<String, Accepted> answer = id -> new Accepted(Result.ACCEPTED, "已接单");
    private final List<String> notices = new CopyOnWriteArrayList<>();
    private volatile Object lastResult;

    @BeforeEach
    void setUp() {
        platform = mock(PreDispatchService.class);
        when(platform.accept(anyString(), anyLong(), anyString(), anyLong(), anyInt())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            sent.add(id);
            return answer.apply(id);
        });
        when(platform.arriveOptions()).thenReturn(ApiResponse.ok(List.of(Map.of("key", "30", "label", "30分钟内"))));
        when(platform.accounts()).thenReturn(List.of());
    }

    private PreAcceptService service() {
        PreAcceptService s = new PreAcceptService(store, platform, JsonMapper.builderWithJackson2Defaults().build());
        ActionLog log = mock(ActionLog.class);
        doAnswer(inv -> {
            PendingActions.Pending p = inv.getArgument(0);
            return notices.add(p.owner() + "|" + p.tool() + "|" + p.proposal().title());
        }).when(log).proposed(any());
        doAnswer(inv -> {
            lastResult = inv.getArgument(2);
            return notices.add(inv.getArgument(1));
        }).when(log).finished(anyString(), anyString(), any(), any(), anyLong());
        s.setActionLog(log);
        return s;
    }

    private static Entry entry(String caseId, long orgId) {
        Entry e = new Entry();
        e.setCaseId(caseId);
        e.setOrgId(orgId);
        e.setOrgName("公司" + orgId);
        e.setJisId("101");
        e.setJisName("胡伟");
        e.setVehId(9L);
        e.setVehNo("苏A1");
        e.setMinutes(30);
        return e;
    }

    private static List<Entry> entries(String... caseIds) {
        return new ArrayList<>(Arrays.stream(caseIds).map(id -> entry(id, 1057)).toList());
    }

    private static void await(java.util.function.BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 500 && !done.getAsBoolean(); i++) Thread.sleep(10);
        assertTrue(done.getAsBoolean(), "5 秒还没等到");
    }

    private void awaitFinished() throws InterruptedException {
        await(() -> store.load(ME).getJob().getFinishedAt() != null && notices.size() >= 2);
    }

    private static Map<String, Object> preRow(long orgId, boolean hasAccount, String jisId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("caseToOrgId", orgId);
        m.put("caseToOrgName", "公司" + orgId);
        m.put("acceptOrderStopTime", "2026-12-23 12:00:00");
        m.put("hasAccount", hasAccount);
        if (jisId != null) m.putAll(Map.of("jisId", jisId, "jisName", "技师" + jisId, "vehNo", "苏B1", "vehId", 7, "maybeArriveMinutes", 45,
                "reportAcctName", "张三", "reportTime", "2026-12-23 11:00:00"));
        return m;
    }

    @Test
    void acceptsOneByOneAndReportsWhenDone() throws Exception {
        List<String> savedAs = new CopyOnWriteArrayList<>();
        answer = id -> {
            savedAs.add(store.states().get(id + "/1057")); // 报给平台的时候库里已经是「正在报」
            return id.equals("260002") ? new Accepted(Result.REFUSED, "[10001] 您无权操作此订单") : new Accepted(Result.ACCEPTED, "已接单：胡伟");
        };
        service().start(ME, entries("260001", "260002", "260003"), 0, LIST);
        awaitFinished();
        assertEquals(List.of("260001", "260002", "260003"), sent);
        assertEquals(List.of("sending", "sending", "sending"), savedAs);
        Run r = store.load(ME);
        assertEquals(List.of("ok", "fail", "ok"), r.getEntries().stream().map(Entry::getState).toList());
        assertEquals("[10001] 您无权操作此订单", r.getEntries().get(1).getMessage());
        assertEquals(List.of(3, 3, 2, 1), List.of(r.getJob().getTotal(), r.getJob().getDone(), r.getJob().getOk(), r.getJob().getFail()));
        assertEquals("finished", r.getJob().getState());
        assertEquals(List.of("admin|pre_accept|多任务预派单 3 条（后台接单）", "partial"), notices);
        assertEquals(Map.of("done", List.of("✓ 260001 · 1057 公司1057：已接单：胡伟", "✗ 260002 · 1057 公司1057：[10001] 您无权操作此订单",
                "✓ 260003 · 1057 公司1057：已接单：胡伟", "接单成功 2 条，失败 1 条")), lastResult);
    }

    @Test
    void threeInARowWithoutAnAnswerStopsTheRest() throws Exception {
        answer = id -> new Accepted(Result.NO_ANSWER, "Read timed out");
        service().start(ME, entries("260001", "260002", "260003", "260004", "260005"), 0, LIST);
        awaitFinished();
        assertEquals(3, sent.size());
        Run r = store.load(ME);
        assertEquals(List.of("fail", "fail", "fail", "left", "left"), r.getEntries().stream().map(Entry::getState).toList());
        assertEquals("连续 3 条都没报上去（Read timed out），剩下的先不接", r.getJob().getMessage());
        assertEquals("failed", notices.get(1));
    }

    @Test
    void anAnswerInBetweenStartsTheCountAgain() throws Exception {
        answer = id -> id.equals("260003") ? new Accepted(Result.REFUSED, "不行") : new Accepted(Result.NO_ANSWER, "超时");
        service().start(ME, entries("260001", "260002", "260003", "260004", "260005"), 0, LIST);
        awaitFinished();
        assertEquals(5, sent.size());
        assertNull(store.load(ME).getJob().getMessage());
    }

    @Test
    void anUnexpectedErrorOnlyFailsThatOne() throws Exception {
        answer = id -> {
            if (id.equals("260001")) throw new IllegalStateException("坏了");
            return new Accepted(Result.ACCEPTED, "已接单");
        };
        service().start(ME, entries("260001", "260002"), 0, LIST);
        awaitFinished();
        assertEquals(Map.of("260001/1057", "fail", "260002/1057", "ok"), store.states());
        assertEquals("接单出错：坏了", store.load(ME).getEntries().get(0).getMessage());
    }

    @Test
    void stopFinishesTheOneInHandOnly() throws Exception {
        CountDownLatch inHand = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        answer = id -> {
            inHand.countDown();
            try {
                go.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return new Accepted(Result.ACCEPTED, "已接单");
        };
        PreAcceptService s = service();
        s.start(ME, entries("260001", "260002"), 0, LIST);
        assertTrue(inHand.await(5, TimeUnit.SECONDS));
        assertEquals("上一次接单还没做完", assertThrows(IllegalStateException.class, () -> s.start(ME, entries("260003"), 0, LIST)).getMessage());
        s.stop(ME);
        assertEquals("stopping", store.load(ME).getJob().getState());
        go.countDown();
        awaitFinished();
        assertEquals(List.of("260001"), sent);
        assertEquals(Map.of("260001/1057", "ok", "260002/1057", "left"), store.states());
        assertEquals("接单成功 1 条，失败 0 条，没有提交 1 条", ((List<?>) ((Map<?, ?>) lastResult).get("done")).get(1));
        s.stop(ME); // 没在接的时候点停止不出错
        s.start(ME, entries("260002"), 0, LIST);
        await(() -> sent.size() == 2);
    }

    @Test
    void stopDoesNotWaitOutTheInterval() throws Exception {
        PreAcceptService s = service();
        s.start(ME, entries("260001", "260002"), 10_000, LIST);
        await(() -> store.load(ME).getJob().getDone() == 1);
        s.stop(ME);
        awaitFinished();
        assertEquals(List.of("260001"), sent);
    }

    @Test
    void aKilledBackendGoesOnWithTheOneInHand() throws Exception {
        // 第一条有结果、第二条正在报、第三条排队时断电
        Run r = new Run();
        r.setOwner(ME);
        r.setEntries(entries("260001", "260002", "260003"));
        r.getEntries().get(0).setState("ok");
        r.getEntries().get(1).setState("sending");
        r.getEntries().get(2).setState("queued");
        r.getEntries().forEach(e -> e.setCurrent(true));
        PreAcceptService.Job job = new PreAcceptService.Job();
        job.setTotal(3);
        job.setDone(1);
        job.setOk(1);
        job.setStartedAt("2026-12-23 10:00:00");
        r.setJob(job);
        store.save(r);

        service().resume();
        awaitFinished();
        assertEquals(List.of("260002", "260003"), sent, "已经有结果的不再报");
        assertEquals(List.of("done", 3, 3), List.of(notices.get(1), store.load(ME).getJob().getDone(), store.load(ME).getJob().getOk()));
    }

    @Test
    void aNormalShutdownKeepsTheRestForTheNextStart() throws Exception {
        PreAcceptService s = service();
        s.start(ME, entries("260001", "260002", "260003"), 10_000, LIST);
        await(() -> store.load(ME).getJob().getDone() == 1);
        s.leave();
        assertEquals("running", store.load(ME).getJob().getState());
        assertEquals(Map.of("260001/1057", "ok", "260002/1057", "queued", "260003/1057", "queued"), store.states());
        assertEquals(List.of(), notices, "还没做完，不提醒");
        Run left = store.load(ME);
        left.getJob().setIntervalMs(0);
        store.save(left);
        service().resume();
        awaitFinished();
        assertEquals(List.of("260001", "260002", "260003"), sent);
        assertEquals("done", notices.get(1));
    }

    @Test
    void nothingIsSentWhenItCannotBeSaved() throws Exception {
        PreAcceptService s = service();
        s.start(ME, entries("260001"), 0, LIST);
        awaitFinished();
        store.broken = true;
        assertTrue(assertThrows(IllegalStateException.class, () -> s.start(ME, entries("260002"), 0, LIST)).getMessage().contains("没有开始接单"));
        assertEquals(List.of("260001"), sent);
        store.broken = false;
        assertEquals(Set.of("260001"), pre(s).keySet(), "之前的结果还在");
        s.start(ME, entries("260002"), 0, LIST); // 库好了就能再来
        await(() -> sent.size() == 2);
    }

    @Test
    void refusesWhatItCannotSend() {
        PreAcceptService s = service();
        assertEquals("没有要接的单", refused(s, List.of()));
        assertEquals("订单 269999 不在列表里，刷新页面再试", refused(s, entries("269999")));
        assertEquals("订单 260001 / 公司 1057 重复了", refused(s, entries("260001", "260001")));
        List<Entry> noTech = entries("260001");
        noTech.get(0).setJisId(" ");
        assertEquals("订单 260001 / 公司 1057 还没选技师或预计到达", refused(s, noTech));
        List<Entry> noTime = entries("260001");
        noTime.get(0).setMinutes(null);
        assertEquals("订单 260001 / 公司 1057 还没选技师或预计到达", refused(s, noTime));
        assertEquals(List.of(), sent);
        assertNull(store.load(ME));
    }

    private static String refused(PreAcceptService s, List<Entry> list) {
        return assertThrows(IllegalArgumentException.class, () -> s.start(ME, list, 0, LIST)).getMessage();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> pre(PreAcceptService s) {
        return (Map<String, List<Object>>) s.view(ME).get("pre");
    }

    @Test
    void keepsOtherResultsButDropsOrdersThatLeftTheList() throws Exception {
        PreAcceptService s = service();
        assertNull(s.view(ME).get("accept"));
        List<Entry> first = entries("260001", "260002");
        first.add(entry("260001", 1030));
        s.start(ME, first, 0, LIST);
        awaitFinished();
        notices.clear();
        s.start(ME, entries("260003"), 0, Set.of("260001", "260003"));
        awaitFinished();
        assertEquals(Map.of("260001/1057", "ok", "260001/1030", "ok", "260003/1057", "ok"), store.states());
        assertEquals(Map.of("done", List.of("✓ 260003 · 1057 公司1057：已接单", "接单成功 1 条，失败 0 条")), lastResult, "只说这一次的");
        assertEquals(2, pre(s).get("260001").size());
        assertTrue(String.valueOf(s.view("别人").get("pre")).equals("{}"), "各看各的");
    }

    @Test
    @SuppressWarnings("unchecked")
    void planShowsWhoCanTakeEachOrder() throws Exception {
        answer = id -> new Accepted(Result.REFUSED, "技师不在线");
        PreAcceptService s = service();
        s.start(ME, entries("260001"), 0, LIST);
        awaitFinished();

        when(platform.info("260001")).thenReturn(ApiResponse.ok(List.of(preRow(1057, true, null), preRow(1099, false, null))));
        when(platform.info("260002")).thenReturn(ApiResponse.ok(List.of(preRow(1057, true, "7"), preRow(1099, false, "8"))));
        when(platform.info("260003")).thenReturn(ApiResponse.ok(List.of()));
        when(platform.info("260004")).thenReturn(ApiResponse.fail("系统忙"));
        when(platform.info("260005")).thenThrow(new IllegalStateException("炸了"));
        when(platform.vehicles(eq(1057L), eq("260001"))).thenReturn(ApiResponse.ok(List.of(Map.of("vehId", 9))));
        Map<String, Object> plan = s.plan(ME, List.of("260001", "260002", "260003", "260004", "260005", "260001"));

        List<Entry> got = (List<Entry>) plan.get("entries");
        assertEquals(List.of("260001/1057/fail/技师不在线", "260001/1099/todo/没有这家的调度账号",
                        "260002/1057/ok/平台上已接单（张三 2026-12-23 11:00:00）", "260002/1099/ok/平台上已接单（张三 2026-12-23 11:00:00）"),
                got.stream().map(e -> e.getCaseId() + "/" + e.getOrgId() + "/" + e.getState() + "/" + e.getMessage()).toList());
        assertEquals("2026-12-23 12:00:00", got.get(0).getDeadline());
        assertEquals(List.of("技师7", "苏B1", 7L, 45), List.of(got.get(2).getJisName(), got.get(2).getVehNo(), got.get(2).getVehId(), got.get(2).getMinutes()));
        assertEquals(Map.of(1057L, List.of(Map.of("vehId", 9))), plan.get("vehicles"), "没有账号的公司不查");
        assertEquals(List.of("平台上还没有预派单记录：260003", "系统忙：260004", "炸了：260005"), plan.get("notes"));
        assertEquals(Set.of("260001", "260002"), pre(s).keySet(), "平台上已经接过的记到列表上");
        assertEquals(2, pre(s).get("260002").size());
    }

    @Test
    void planSaysWhatItCouldNotRead() {
        when(platform.info("260001")).thenReturn(ApiResponse.ok(List.of(preRow(1057, true, null))));
        when(platform.vehicles(anyLong(), anyString())).thenReturn(ApiResponse.fail("登录失败"));
        when(platform.arriveOptions()).thenReturn(ApiResponse.fail("字典没了"));
        assertEquals(List.of("公司 1057 能派的技师没查到：登录失败", "预计到达的选项没查到：字典没了"), service().plan(ME, List.of("260001")).get("notes"));
    }

    @Test
    void sameProblemIsSaidOnce() {
        when(platform.info(anyString())).thenReturn(ApiResponse.ok(List.of()));
        assertEquals(List.of("平台上还没有预派单记录：1、2、3、4、5 等 7 单"), service().plan(ME, List.of("1", "2", "3", "4", "5", "6", "7")).get("notes"));
    }

    @Test
    void aSilentPlatformDoesNotKeepThePageWaiting() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        when(platform.info(anyString())).thenAnswer(inv -> {
            if (inv.getArgument(0).equals("260001")) return ApiResponse.ok(List.of(preRow(1057, false, null)));
            go.await(20, TimeUnit.SECONDS);
            return ApiResponse.ok(List.of());
        });
        List<String> ids = new ArrayList<>(List.of("260001"));
        for (int i = 0; i < 12; i++) ids.add("27000" + i);
        long at = System.nanoTime();
        Map<String, Object> plan = new PreAcceptService(store, platform, JsonMapper.builderWithJackson2Defaults().build(), 300).plan(ME, ids);
        long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - at);
        go.countDown();
        assertTrue(took < 3000, took + " ms");
        assertEquals(1, ((List<?>) plan.get("entries")).size(), "查到的照样给");
        assertEquals(List.of("平台太慢，没等到结果：270000、270001、270002、270003、270004 等 12 单"), plan.get("notes"));
    }

    @Test
    void lookingAtThePlatformDoesNotDisturbARunInProgress() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        answer = id -> {
            try {
                go.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return new Accepted(Result.ACCEPTED, "已接单");
        };
        when(platform.info("260002")).thenReturn(ApiResponse.ok(List.of(preRow(1057, true, "7"))));
        when(platform.vehicles(anyLong(), anyString())).thenReturn(ApiResponse.ok(List.of()));
        PreAcceptService s = service();
        s.start(ME, entries("260001", "260002"), 0, LIST);
        s.plan(ME, List.of("260002"));
        go.countDown();
        awaitFinished();
        assertEquals(List.of("260001", "260002"), sent);
        assertEquals(List.of("已接单", "已接单"), store.load(ME).getEntries().stream().map(Entry::getMessage).toList(), "记的是这次报的结果，没有被换掉");
    }
}
