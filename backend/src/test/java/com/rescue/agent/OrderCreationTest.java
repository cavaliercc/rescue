package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.AmapService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderCreationTest {

    private ExternalOrderController orders;
    private ExternalAuthController auth;
    private AmapService amap;
    private OrderCreation creation;

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        auth = mock(ExternalAuthController.class);
        amap = mock(AmapService.class);
        creation = new OrderCreation(orders, auth, amap, 1069, new Random(7), 0);

        when(amap.configured()).thenReturn(true);
        when(amap.district("南京")).thenReturn(new AmapService.City("南京市", "320100",
                new AmapService.Point("118.796877", "32.060255"), "city"));
        when(amap.randomPoint(any(), anyDouble())).thenReturn(new AmapService.Point("118.700000", "32.000000"));
        when(amap.regeoDetail(any())).thenReturn(new AmapService.Geo("江苏省南京市建邺区某路", "320105", "江苏省", "南京市"));
        when(amap.pickDestination(any(), anyDouble())).thenReturn(new AmapService.Destination(
                new AmapService.Point("118.800000", "32.100000"), 14.6, "江苏省南京市玄武区修理厂", "320102"));
        when(auth.getCachedToken()).thenReturn("operator-token");
    }

    private static OrderCreation.Params params(int count, int category, Boolean withDest) {
        return new OrderCreation.Params("南京", count, 1, category, null, withDest, 15, 10, null);
    }

    @Test
    void planOnlyGeneratesRowsAndNeverTouchesThePlatform() {
        OrderCreation.Plan plan = creation.plan(params(3, 3, null));

        assertEquals(3, plan.rows().size());
        assertEquals(1069, plan.caseFromOrgId(), "没说来源机构用默认");
        OrderCreation.Row r = plan.rows().get(0);
        assertTrue(r.vehNo().startsWith("苏A"), "车牌前缀按地市：" + r.vehNo());
        assertTrue(r.userPhone().matches("1[3-9]\\d{9}"));
        assertFalse(r.hasDest(), "搭电不带目的地");
        verify(amap, never()).pickDestination(any(), anyDouble());
        verify(orders, never()).createOrder(anyMap(), any());
        assertTrue(plan.summary().contains("搭电"));
        assertTrue(plan.summary().contains("删除"));
    }

    @Test
    void accidentOrdersCarryAnAccidentNumber() {
        OrderCreation.Plan accident = creation.plan(new OrderCreation.Params("南京", 1, 0, 1, null, null, 15, 10, null));
        Object no = OrderCreation.body(accident, accident.rows().get(0)).get("accidentNo");
        assertTrue(String.valueOf(no).matches("C0211\\d{4}20\\d{2}\\d{6}"), String.valueOf(no));
        OrderCreation.Plan fault = creation.plan(params(1, 3, null));
        assertFalse(OrderCreation.body(fault, fault.rows().get(0)).containsKey("accidentNo"), "故障单不带");
        assertEquals(19, OrderMock.randomAccidentNo(new java.util.Random(1), 2026).length(), "C0211 + 4 + 年份 4 + 6");
    }

    @Test
    void towingOrdersGetADestinationAndTheBodyMatchesTheMultiOrderPage() {
        OrderCreation.Plan plan = creation.plan(params(1, 1, null));
        OrderCreation.Row r = plan.rows().get(0);
        assertTrue(r.hasDest());

        Map<String, Object> b = OrderCreation.body(plan, r);
        assertEquals(1069, b.get("caseFromOrgId"));
        assertEquals(1, b.get("rescueType"));
        assertEquals(1, b.get("rescueCategory"));
        assertEquals("320105", b.get("rescueCountyCode"));
        assertEquals("118.700000", b.get("rescueLon"));
        assertEquals("320102", b.get("expdestCountyCode"));
        assertEquals("江苏省南京市玄武区修理厂", b.get("expdestAddress"));
        assertEquals(Long.parseLong(r.userPhone()), b.get("userPhone"), "手机号按数字发，与页面一致");
        assertEquals(b.get("userPhone"), b.get("callInPhone"));
        assertEquals("0", b.get("userType"));
        assertEquals("车辆故障，无法行驶", b.get("malfunctionDesc"), "拖车的默认描述");
        assertEquals("轮胎爆了，需要换备胎", OrderCreation.defaultDesc(1, 2));
        assertEquals("发生事故，车辆无法行驶", OrderCreation.defaultDesc(0, 1));
        assertEquals("A", b.get("carKindCode"));
        assertEquals(5, b.get("seatCount"));
    }

    @Test
    void rejectsBadInputBeforeCallingAnything() {
        assertThrows(IllegalArgumentException.class, () -> creation.plan(params(11, 1, null)));
        assertThrows(IllegalArgumentException.class, () -> creation.plan(params(0, 1, null)));
        assertThrows(IllegalArgumentException.class, () -> creation.plan(params(1, 999, null)));
        when(amap.district("火星")).thenReturn(null);
        assertThrows(IllegalArgumentException.class,
                () -> creation.plan(new OrderCreation.Params("火星", 1, 1, 1, null, null, 15, 10, null)));
        verify(orders, never()).createOrder(anyMap(), any());
    }

    @Test
    void runSubmitsThePreviewedRowsAndCollectsCaseIds() {
        OrderCreation.Plan plan = creation.plan(params(2, 3, null));
        when(orders.createOrder(anyMap(), eq("operator-token")))
                .thenReturn(ApiResponse.ok(Map.of("caseId", "2611300000001", "workId", "W1")))
                .thenReturn(ApiResponse.ok(Map.of("caseId", "2611300000002")));

        OrderCreation.Result res = creation.run(plan);

        assertEquals(List.of("2611300000001", "2611300000002"), res.caseIds());
        assertEquals(2, res.ok());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(orders, times(2)).createOrder(body.capture(), eq("operator-token"));
        assertEquals(plan.rows().get(1).vehNo(), body.getAllValues().get(1).get("vehNo"), "提交的就是预览的那几行");
        assertTrue(res.done().get(res.done().size() - 1).contains("成功 2 单"));
    }

    @Test
    void stopsTheBatchWhenThePlatformSaysTheCityOrProjectIsNotEnabled() {
        OrderCreation.Plan plan = creation.plan(params(3, 3, null));
        when(orders.createOrder(anyMap(), any())).thenReturn(ApiResponse.fail("此城市尚未开通救援"));

        OrderCreation.Result res = creation.run(plan);

        verify(orders, times(1)).createOrder(anyMap(), any());
        assertEquals(1, res.fail());
        assertTrue(String.join("\n", res.done()).contains("后面 2 单没有提交"));
    }

    @Test
    void refreshesTheOperatorTokenOnceWhenItWasRejected() {
        OrderCreation.Plan plan = creation.plan(params(1, 3, null));
        when(auth.getCachedToken(true)).thenReturn("fresh-token");
        when(orders.createOrder(anyMap(), eq("operator-token"))).thenReturn(ApiResponse.fail("无效的token凭证"));
        when(orders.createOrder(anyMap(), eq("fresh-token"))).thenReturn(ApiResponse.ok(Map.of("caseId", "2611300000009")));

        OrderCreation.Result res = creation.run(plan);

        assertEquals(List.of("2611300000009"), res.caseIds());
        verify(auth, times(1)).getCachedToken(true);
    }

    @Test
    void categoriesCanBeGivenByCodeOrName() {
        assertEquals(3, OrderMock.categoryOf("搭电"));
        assertEquals(3, OrderMock.categoryOf(3));
        assertEquals(2, OrderMock.categoryOf("2"));
        assertNull(OrderMock.categoryOf("飞行"));
        assertNull(OrderMock.categoryOf(0));
        assertEquals("苏E", OrderMock.platePrefixOf("江苏省", "苏州市"));
        assertEquals("沪A", OrderMock.platePrefixOf("上海市", "上海市"));
        assertEquals("黑A", OrderMock.platePrefixOf("黑龙江省", "哈尔滨市"), "未收录地市回退省简称 + A");
        assertTrue(OrderMock.randomPlate("苏A", new Random(1)).matches("苏A[A-HJ-NP-Z]\\d{4}"));
        assertEquals("", OrderCreation.caseIdOf(Map.of("workId", "x")));
        assertEquals("123", OrderCreation.caseIdOf(123));
        verify(orders, never()).createOrder(anyMap(), anyString());
    }

    @Test
    void createOrdersCarriesBookRescueTimeAndRejectsPastTime() {
        String future = com.rescue.util.PlatformTime.now().plusHours(4)
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        OrderCreation.Params p = new OrderCreation.Params("南京", 1, 1, 3, null, null, 15, 10, null, future, 1);
        OrderCreation.Plan plan = creation.plan(p);
        assertEquals(future + ":00", plan.bookRescueTime());
        assertEquals(1, plan.additionalOrderFlag());
        assertTrue(plan.summary().contains("预约时间：" + future + ":00"));

        Map<String, Object> body = OrderCreation.body(plan, plan.rows().get(0));
        assertEquals(future + ":00", body.get("bookRescueTime"));
        assertEquals(1, body.get("additionalOrderFlag"));

        OrderCreation.Params past = new OrderCreation.Params("南京", 1, 1, 3, null, null, 15, 10, null, "2020-01-01 10:00", 0);
        assertThrows(IllegalArgumentException.class, () -> creation.plan(past));
    }

    @Test
    void planReorderCopiesOriginalOrderAndGeneratesDestinationWhenNeeded() {
        Map<String, Object> orig = new java.util.HashMap<>();
        orig.put("caseId", "2611300000099");
        orig.put("caseFromOrgId", 1069);
        orig.put("rescueType", 1);
        orig.put("rescueCategory", 3);
        orig.put("vehNo", "苏A88888");
        orig.put("userName", "张测试");
        orig.put("userPhone", "13800138000");
        orig.put("rescueCityName", "南京市");
        orig.put("rescueCountyCode", "320105");
        orig.put("rescueAddress", "江苏省南京市建邺区奥体大街");
        orig.put("rescueLon", "118.730000");
        orig.put("rescueLat", "32.010000");
        when(orders.queryOrder("2611300000099")).thenReturn(ApiResponse.ok(orig));

        OrderCreation.Plan plan = creation.planReorder("2611300000099", "拖车", null, null, true, null);
        assertEquals("2611300000099", plan.sourceCaseId());
        assertEquals(1, plan.rescueCategory());
        assertEquals(1, plan.additionalOrderFlag());
        assertEquals("苏A88888", plan.rows().get(0).vehNo());
        assertTrue(plan.rows().get(0).hasDest(), "原搭电单无目的地，重下拖车时自动生成目的地");
        assertTrue(plan.summary().contains("复制原单 2611300000099"));
        assertTrue(plan.summary().contains("补单/附加单"));

        Map<String, Object> body = OrderCreation.body(plan, plan.rows().get(0));
        assertEquals(1, body.get("additionalOrderFlag"));
        assertEquals(1, body.get("rescueCategory"));
        assertEquals("苏A88888", body.get("vehNo"));
        assertEquals("江苏省南京市玄武区修理厂", body.get("expdestAddress"));
    }
}
