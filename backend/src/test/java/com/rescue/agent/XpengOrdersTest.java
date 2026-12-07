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
}
