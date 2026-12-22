package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.AmapService;
import com.rescue.service.TaskService;
import com.rescue.service.XpengLink;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XpengOrdersTest {

    private RestTemplate rest;
    private ExternalOrderController orders;
    private XpengLink link;
    private TaskService tasks;
    private AmapService amap;
    private XpengOrders xp;

    @BeforeEach
    void setUp() {
        rest = mock(RestTemplate.class);
        orders = mock(ExternalOrderController.class);
        link = mock(XpengLink.class);
        tasks = mock(TaskService.class);
        amap = mock(AmapService.class);
        xp = new XpengOrders(rest, orders, link, tasks, amap, "https://sos/api/order/appApi/insurer/xiaopeng",
                new XpengOrders.Head("xp-didi", "SEQ", "20221017140744", "TOKEN"), new Random(7));
        xp.waitMs = 0;
        xp.pollMs = 0;
        when(amap.configured()).thenReturn(true);
        AmapService.Point center = new AmapService.Point("113.264385", "23.129112");
        when(amap.district(anyString())).thenAnswer(inv -> {
            String n = inv.getArgument(0);
            return n.contains("深圳") ? new AmapService.City("深圳市", "440300", center, "city")
                    : new AmapService.City("广州市", "440100", center, "city");
        });
        when(amap.randomPoint(any(), anyDouble())).thenReturn(new AmapService.Point("113.381647", "23.163689"));
        when(amap.regeoDetail(any())).thenReturn(new AmapService.Geo("广东省广州市天河区岑村", "440106", "广东省", "广州市"));
    }

    @Test
    void aGuangzhouOrderWithTwoProjectsExpectsTwoOrders() {
        XpengOrders.Plan plan = xp.plan(new XpengOrders.Params(null, List.of(1, 3), null, true, 10));

        assertEquals(2, plan.expectedOrders());
        assertTrue(plan.workId().matches("test_\\d{8}_\\d{6}"), plan.workId());
        Map<String, Object> b = plan.body();
        assertEquals(List.of(1, 3), b.get("rescueTypeList"));
        assertEquals("小鹏", b.get("vehBrand"));
        assertEquals(1, b.get("isCarCover"));
        assertEquals("113.381647", b.get("rescueAddrLon"));
        assertEquals(17, String.valueOf(b.get("vehIdentiNum")).length());
        assertTrue(String.valueOf(b.get("vehNo")).startsWith("粤"), String.valueOf(b.get("vehNo")));
        assertTrue(plan.summary().contains("拆成 2 张单"), plan.summary());
        assertTrue(plan.summary().contains("没有目的地字段"), "拖车单要提示没目的地");
    }

    @Test
    void outsideGuangzhouOneOrderIsExpected() {
        when(amap.regeoDetail(any())).thenReturn(new AmapService.Geo("广东省深圳市南山区", "440305", "广东省", "深圳市"));
        XpengOrders.Plan plan = xp.plan(new XpengOrders.Params("深圳", List.of(1, 3), "W8", false, 10));
        assertEquals(1, plan.expectedOrders());
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("不是广州")));
    }

    @Test
    void pointsThatFallInANeighbouringCityAreThrownAway() {
        when(amap.regeoDetail(any())).thenReturn(
                new AmapService.Geo("广东省佛山市南海区桂城街道", "440605", "广东省", "佛山市"),
                new AmapService.Geo("广东省广州市荔湾区逢源街道", "440103", "广东省", "广州市"));
        XpengOrders.Plan plan = xp.plan(new XpengOrders.Params("广州", List.of(1, 3), "W9", false, 10));
        assertEquals("广东省广州市荔湾区逢源街道", plan.body().get("rescueAddress"));
        assertEquals(2, plan.expectedOrders(), "落在广州才拆单");
    }

    @Test
    void anAddressIsRefusedWhenEveryPointLandsOutsideTheCity() {
        when(amap.regeoDetail(any())).thenReturn(new AmapService.Geo("广东省佛山市南海区", "440605", "广东省", "佛山市"));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> xp.plan(new XpengOrders.Params("广州", List.of(1, 3), "W10", false, 10)));
        assertTrue(e.getMessage().contains("佛山市"), e.getMessage());
    }

    @Test
    void duplicatesAreKeptButFlaggedAndCountedOnce() {
        XpengOrders.Plan plan = xp.plan(new XpengOrders.Params("广州", List.of(1, 1), "W7", false, 10));
        assertEquals(List.of(1, 1), plan.body().get("rescueTypeList"), "原样下发，测平台去重");
        assertEquals(1, plan.expectedOrders());
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("重复")));
    }

    @Test
    void refusesWithoutTheRequestHead() {
        XpengOrders bare = new XpengOrders(rest, orders, link, tasks, amap, "u",
                new XpengOrders.Head("xp-didi", "", "", ""), new Random());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> bare.plan(new XpengOrders.Params(null, List.of(1), null, false, 10)));
        assertTrue(e.getMessage().contains("XPENG_TOKEN"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void submitsWithTheConfiguredHeadAndLooksTheOrdersUpByWorkId() {
        when(rest.postForObject(anyString(), any(), eq(Object.class)))
                .thenReturn(Map.of("head", Map.of("retCode", "0", "retMsg", "成功"), "body", Map.of()));
        when(link.groupOrders("W1")).thenReturn(List.of(
                Map.of("caseId", "2612060000001", "rescueCategory", 1, "rescueCategoryName", "拖车", "caseStatusName", "未派单"),
                Map.of("caseId", "2612060000002", "rescueCategory", 3, "rescueCategoryName", "搭电", "caseStatusName", "未派单")));
        XpengOrders.Plan plan = xp.plan(new XpengOrders.Params("广州", List.of(1, 3), "W1", false, 10));

        XpengOrders.Result r = xp.run(plan);

        assertEquals(List.of("2612060000001", "2612060000002"), r.caseIds());
        assertTrue(r.done().get(r.done().size() - 1).contains("✓ 按项目拆成 2 张单"), r.done().toString());
        ArgumentCaptor<HttpEntity<Map<String, Object>>> sent = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest).postForObject(eq("https://sos/api/order/appApi/insurer/xiaopeng"), sent.capture(), eq(Object.class));
        Map<String, Object> head = (Map<String, Object>) sent.getValue().getBody().get("head");
        assertEquals("addRescue", head.get("cmd"));
        assertEquals("TOKEN", head.get("token"));
        assertEquals("SEQ", head.get("seqno"));
        assertEquals("W1", ((Map<String, Object>) sent.getValue().getBody().get("body")).get("workId"));
    }

    @Test
    void noOrdersMeansFailureWithThePlatformsOwnWords() {
        when(rest.postForObject(anyString(), any(), eq(Object.class)))
                .thenReturn(Map.of("head", Map.of("retCode", "1", "retMsg", "无效的key！")));
        when(link.groupOrders("W2")).thenReturn(List.of());
        XpengOrders.Plan plan = xp.plan(new XpengOrders.Params("广州", List.of(1), "W2", false, 10));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> xp.run(plan));
        assertTrue(e.getMessage().contains("[1] 无效的key！"), e.getMessage());
    }

    @Test
    void notSplittingIsReportedAsAMismatch() {
        String v = XpengOrders.splitVerdict(List.of(1, 3), 2,
                List.of(Map.of("caseId", "X", "rescueCategory", 1)));
        assertTrue(v.contains("✗"), v);
        assertTrue(v.contains("拖车 + 搭电"), v);
    }

    private static Map<String, Object> task(String jisId, String name, int status) {
        return Map.of("dispatchJisId", jisId, "dispatchJisName", name, "taskStatus", status);
    }

    private void detail(String caseId, String org) {
        Map<String, Object> d = new HashMap<>();
        d.put("caseId", caseId);
        d.put("rescueCityName", "广州市");
        d.put("caseToOrgId", 1057);
        d.put("caseToOrgName", org);
        when(orders.queryOrder(caseId)).thenReturn(ApiResponse.ok(d));
    }

    @Test
    void checkFlagsAnArrivalThatDidNotFollowForTheSameTechnician() {
        when(link.groupOrders("W3")).thenReturn(List.of(
                Map.of("caseId", "A", "rescueCategory", 1, "rescueCategoryName", "拖车", "caseStatusName", "救援中"),
                Map.of("caseId", "B", "rescueCategory", 3, "rescueCategoryName", "搭电", "caseStatusName", "供应商已调度")));
        detail("A", "测试救援");
        detail("B", "测试救援");
        when(link.currentTask("A")).thenReturn(task("101", "胡伟", 32));
        when(link.currentTask("B")).thenReturn(task("101", "胡伟", 30));

        Map<String, Object> out = xp.check("W3", List.of(1, 3));

        assertEquals("有问题", out.get("verdict"));
        List<String> problems = (List<String>) out.get("problems");
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("到达没联动"), problems.get(0));
        List<String> checks = (List<String>) out.get("checks");
        assertTrue(checks.get(0).contains("✓ 按项目拆成"), checks.toString());
        assertTrue(checks.get(1).contains("派给了同一家"), checks.get(1));
    }

    @Test
    void checkIsHappyWhenBothOrdersMoveTogetherOrGoToDifferentTechnicians() {
        when(link.groupOrders("W4")).thenReturn(List.of(
                Map.of("caseId", "A", "rescueCategory", 1, "rescueCategoryName", "拖车", "caseStatusName", "救援中"),
                Map.of("caseId", "B", "rescueCategory", 3, "rescueCategoryName", "搭电", "caseStatusName", "救援中")));
        detail("A", "拖车公司");
        detail("B", "小修公司");
        when(link.currentTask("A")).thenReturn(task("101", "胡伟", 33)); // 开始了：开始不联动
        when(link.currentTask("B")).thenReturn(task("101", "胡伟", 32));

        Map<String, Object> out = xp.check("W4", List.of(1, 3));
        assertEquals("正常", out.get("verdict"), out.toString());

        when(link.currentTask("B")).thenReturn(task("102", "陈", 22));
        Map<String, Object> apart = xp.check("W4", List.of(1, 3));
        assertEquals("正常", apart.get("verdict"));
        assertTrue(((List<String>) apart.get("checks")).stream().anyMatch(c -> c.contains("没有同一技师名下的两张单")));
    }

    @Test
    void aCaseIdIsResolvedToItsXpengGroup() {
        Map<String, Object> d = new HashMap<>(Map.of("caseFromOrgId", 4098, "workId", "W5"));
        when(orders.queryOrder("2612060000009")).thenReturn(ApiResponse.ok(d));
        when(link.groupOf(d)).thenReturn("W5");
        when(link.groupOrders("W5")).thenReturn(List.of(Map.of("caseId", "2612060000009", "rescueCategory", 1)));

        Map<String, Object> out = xp.check("2612060000009", null);
        assertEquals("W5", out.get("workId"));
        assertFalse(((List<String>) out.get("checks")).isEmpty());
    }

    // ── 变更项目 / 取消 / 催单 ──

    private static Map<String, Object> order(String caseId, int cat, String catName, int status, String statusName) {
        return Map.of("caseId", caseId, "rescueCategory", cat, "rescueCategoryName", catName,
                "caseStatus", status, "caseStatusName", statusName);
    }

    private void groupDetail(String caseId, String city) {
        Map<String, Object> d = new HashMap<>();
        d.put("caseId", caseId);
        d.put("vehNo", "粤AD25204");
        d.put("vehIdentiNo", "L1NSPGHB2LA005204");
        d.put("vehBrand", "小鹏");
        d.put("carKindCode", "1");
        d.put("userName", "郑小帅");
        d.put("userPhone", "13913024341");
        d.put("rescueLon", "113.381647");
        d.put("rescueLat", "23.163689");
        d.put("rescueAddress", "广东省广州市天河区岑村");
        d.put("rescueCityName", city);
        when(orders.queryOrder(caseId)).thenReturn(ApiResponse.ok(d));
    }

    private void reply(String code, String msg) {
        when(rest.postForObject(anyString(), any(), eq(Object.class)))
                .thenReturn(Map.of("head", Map.of("retCode", code, "retMsg", msg)));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sent() {
        ArgumentCaptor<HttpEntity<Map<String, Object>>> c = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest).postForObject(anyString(), c.capture(), eq(Object.class));
        return c.getValue().getBody();
    }

    @Test
    @SuppressWarnings("unchecked")
    void anUpdateReusesTheGroupsCarAndExpectsOnlyTheNewProjectsAsNewOrders() {
        when(link.groupOrders("WU")).thenReturn(List.of(
                order("2612070000002", 3, "搭电", 0, "未派单"),
                order("2612070000001", 1, "拖车", 10, "已派单")));
        groupDetail("2612070000001", "广州市");

        XpengOrders.UpdatePlan plan = xp.planUpdate("WU", null, List.of(6));

        assertEquals(1, plan.body().get("rescueType"), "没说报案项目就沿用最早那张单（拖车）");
        assertEquals(List.of(6), plan.body().get("appendRescueType"));
        assertEquals(List.of(1, 6), plan.body().get("rescueTypeList"), "小鹏要全部项目，报案项目在前");
        assertEquals("L1NSPGHB2LA005204", plan.body().get("vehIdentiNum"));
        assertEquals("A", plan.body().get("carKindCode"), "小鹏车型码，不回填平台的 1");
        assertFalse(plan.body().containsKey("caseId"));
        assertEquals(List.of(6), plan.added());
        assertEquals(List.of(3), plan.removed(), "搭电没再报：按需求不自动取消");
        assertTrue(plan.summary().contains("新增 1 张（车库牵引）"), plan.summary());
        assertTrue(plan.summary().contains("客服人工取消"), plan.summary());

        reply("0", "成功");
        when(link.groupOrders("WU")).thenReturn(List.of(
                order("2612070000001", 1, "拖车", 10, "已派单"),
                order("2612070000002", 3, "搭电", 0, "未派单"),
                order("2612070000003", 6, "地库", 0, "未派单")));
        XpengOrders.Result r = xp.runUpdate(plan);

        assertEquals("updateRescue", ((Map<String, Object>) sent().get("head")).get("cmd"));
        assertTrue(r.done().stream().anyMatch(l -> l.contains("新订单 2612070000003")), r.done().toString());
        assertTrue(r.done().stream().anyMatch(l -> l.contains("变更核对：✓")), r.done().toString());
    }

    private void addressOf(String caseId, String address) {
        Map<String, Object> d = new HashMap<>(Map.of("caseId", caseId, "rescueAddress", address, "rescueCityName", "广州市"));
        when(orders.queryOrder(caseId)).thenReturn(ApiResponse.ok(d));
    }

    @Test
    @SuppressWarnings("unchecked")
    void onlyTheAddressChangesWhenNoProjectsAreGiven() {
        when(link.groupOrders("WA")).thenReturn(List.of(
                order("2612070000001", 1, "拖车", 0, "未派单"),
                order("2612070000002", 3, "搭电", 0, "未派单")));
        groupDetail("2612070000001", "广州市");
        addressOf("2612070000002", "广东省广州市白云区景泰街道蓝天花园");
        when(amap.geocode("广州市天河区天河路385号", "广州市")).thenReturn(new AmapService.Located(
                new AmapService.Point("113.330000", "23.130000"), "广东省广州市天河区天河路385号", "440106", "广东省", "广州市"));

        XpengOrders.UpdatePlan plan = xp.planUpdate("WA", null, null, "广州市天河区天河路385号");

        assertEquals(1, plan.body().get("rescueType"));
        assertEquals(List.of(3), plan.body().get("appendRescueType"), "项目没说就照这组现有的报");
        assertEquals(List.of(1, 3), plan.body().get("rescueTypeList"));
        assertEquals("广州市天河区天河路385号", plan.body().get("rescueAddress"));
        assertEquals("113.330000", plan.body().get("rescueAddrLon"));
        assertTrue(plan.added().isEmpty() && plan.removed().isEmpty());
        assertEquals("小鹏变更救援地址 WA", plan.title());
        assertTrue(plan.summary().contains("（项目不变）"), plan.summary());
        assertTrue(plan.summary().contains("广东省广州市天河区岑村\n    → 广州市天河区天河路385号"), plan.summary());
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("地址不一致")), plan.warnings().toString());

        reply("0", "成功");
        addressOf("2612070000001", "广州市天河区天河路385号");
        XpengOrders.Result r = xp.runUpdate(plan);

        assertTrue(r.done().get(0).startsWith("小鹏变更救援地址已提交"), r.done().toString());
        assertTrue(r.done().stream().anyMatch(l -> l.startsWith("地址核对：✗") && l.contains("2612070000002 搭电：广东省广州市白云区景泰街道蓝天花园")),
                r.done().toString());
    }

    @Test
    void anAddressOnlyChangeOnACancelledGroupKeepsEveryProjectAndExpectsNoNewOrders() {
        when(link.groupOrders("WK")).thenReturn(List.of(
                order("2612070000001", 1, "拖车", 40, "已取消"),
                order("2612070000002", 3, "搭电", 40, "已取消")));
        groupDetail("2612070000001", "广州市");
        when(amap.geocode(anyString(), anyString())).thenReturn(new AmapService.Located(
                new AmapService.Point("113.33", "23.13"), "广东省广州市天河区天河路385号", "440106", "广东省", "广州市"));

        XpengOrders.UpdatePlan plan = xp.planUpdate("WK", null, null, "广州市天河区天河路385号");

        assertEquals(List.of(1, 3), plan.body().get("rescueTypeList"), "整组都取消了也照原项目报");
        assertTrue(plan.added().isEmpty(), "只改地址不算新项目");
        assertTrue(plan.summary().contains("不新增订单") && plan.summary().contains("（项目不变）"), plan.summary());
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("都已结束")), plan.warnings().toString());
        assertFalse(plan.warnings().stream().anyMatch(w -> w.contains("Q5")), plan.warnings().toString());
    }

    @Test
    void anAddressAmapCannotFindIsRefused() {
        when(link.groupOrders("WB")).thenReturn(List.of(order("2612070000001", 1, "拖车", 0, "未派单")));
        groupDetail("2612070000001", "广州市");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> xp.planUpdate("WB", null, null, "不存在的地方"));
        assertTrue(e.getMessage().contains("高德找不到"), e.getMessage());
    }

    @Test
    void nothingToChangeIsRefused() {
        when(link.groupOrders("WN")).thenReturn(List.of(order("2612070000001", 1, "拖车", 0, "未派单")));
        groupDetail("2612070000001", "广州市");
        assertThrows(IllegalArgumentException.class, () -> xp.planUpdate("WN", null, null, null));
    }

    @Test
    void anUpdateThatAutoCancelsARemovedProjectIsFlagged() {
        when(link.groupOrders("WV")).thenReturn(List.of(
                order("2612070000001", 1, "拖车", 10, "已派单"),
                order("2612070000002", 3, "搭电", 10, "已派单")));
        groupDetail("2612070000001", "广州市");
        XpengOrders.UpdatePlan plan = xp.planUpdate("WV", 1, List.of());

        reply("0", "成功");
        when(link.groupOrders("WV")).thenReturn(List.of(
                order("2612070000001", 1, "拖车", 10, "已派单"),
                order("2612070000002", 3, "搭电", 40, "已取消")));
        XpengOrders.Result r = xp.runUpdate(plan);

        assertTrue(r.done().stream().anyMatch(l -> l.contains("✗") && l.contains("被自动取消")), r.done().toString());
    }

    @Test
    void aRejectedUpdateFailsWithThePlatformsWords() {
        when(link.groupOrders("WX")).thenReturn(List.of(order("2612070000001", 1, "拖车", 10, "已派单")));
        groupDetail("2612070000001", "广州市");
        XpengOrders.UpdatePlan plan = xp.planUpdate("WX", null, List.of(3));
        reply("3", "WX, 订单不存在！");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> xp.runUpdate(plan));
        assertTrue(e.getMessage().contains("[3] WX, 订单不存在！"), e.getMessage());
    }

    @Test
    @SuppressWarnings("unchecked")
    void cancelSendsTheReasonAndChecksEveryOrderEnded() {
        when(link.groupOrders("WC")).thenReturn(List.of(
                order("2612070000001", 1, "拖车", 10, "已派单"),
                order("2612070000002", 3, "搭电", 0, "未派单")));
        XpengOrders.CancelPlan plan = xp.planCancel("WC", null);
        assertEquals("1", plan.reason());
        assertTrue(plan.summary().contains("2 张未结束的单"), plan.summary());

        reply("0", "成功");
        when(link.groupOrders("WC")).thenReturn(List.of(
                order("2612070000001", 1, "拖车", 40, "已取消"),
                order("2612070000002", 3, "搭电", 0, "未派单")));
        XpengOrders.Result r = xp.runCancel(plan);

        Map<String, Object> req = sent();
        assertEquals("cancelRescue", ((Map<String, Object>) req.get("head")).get("cmd"));
        assertEquals(Map.of("workId", "WC", "cancelReason", "1"), req.get("body"));
        assertTrue(r.done().get(r.done().size() - 1).contains("✗") && r.done().get(r.done().size() - 1).contains("2612070000002"),
                r.done().toString());
    }

    @Test
    void cancellingAFinishedGroupIsRefusedUpFront() {
        when(link.groupOrders("WD")).thenReturn(List.of(order("2612070000001", 1, "拖车", 40, "已取消")));
        assertThrows(IllegalStateException.class, () -> xp.planCancel("WD", null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void urgeSendsTheContentWithoutACaseId() {
        when(link.groupOrders("WG")).thenReturn(List.of(order("2612070000001", 1, "拖车", 10, "已派单")));
        XpengOrders.UrgePlan plan = xp.planUrge("WG", null);
        assertEquals("请尽快安排救援", plan.content());
        reply("0", "成功");

        xp.runUrge(plan);

        Map<String, Object> req = sent();
        assertEquals("insurerUrge", ((Map<String, Object>) req.get("head")).get("cmd"));
        assertEquals(Map.of("workId", "WG", "liaisonContent", "请尽快安排救援"), req.get("body"));
    }

    @Test
    void severalWorkOrdersGetTheirOwnWorkIdsOnOneCard() {
        XpengOrders.Batch b = xp.planMany(new XpengOrders.Params(null, List.of(1, 3), null, false, 10), 3);

        assertEquals(3, b.plans().stream().map(XpengOrders.Plan::workId).distinct().count());
        assertTrue(b.title().endsWith("× 3 单"), b.title());
        assertTrue(b.summary().contains("合计预期 6 张订单"), b.summary());
        assertThrows(IllegalArgumentException.class,
                () -> xp.planMany(new XpengOrders.Params(null, List.of(1), null, false, 10), XpengOrders.MAX_COUNT + 1));
        assertThrows(IllegalArgumentException.class,
                () -> xp.planMany(new XpengOrders.Params(null, List.of(1), "same", false, 10), 2));
    }

    @Test
    void theFirstFailureStopsTheRestButKeepsWhatWasPlaced() {
        XpengOrders spy = org.mockito.Mockito.spy(xp);
        XpengOrders.Batch b = spy.planMany(new XpengOrders.Params(null, List.of(1), null, false, 10), 3);
        org.mockito.Mockito.doReturn(new XpengOrders.Result("w1", List.of("2612222700001"), List.of("ok")))
                .when(spy).run(b.plans().get(0));
        org.mockito.Mockito.doThrow(new IllegalStateException("token 失效")).when(spy).run(b.plans().get(1));

        Map<String, Object> out = spy.runMany(b);

        assertEquals(List.of("2612222700001"), out.get("caseIds"));
        assertTrue(String.valueOf(out.get("done")).contains("后面 1 单没有提交"), String.valueOf(out));
        verify(spy, org.mockito.Mockito.never()).run(b.plans().get(2));
    }
}
