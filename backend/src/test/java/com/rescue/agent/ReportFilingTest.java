package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.ProblemReportRecordService;
import com.rescue.service.ProblemReportRecordService.SceneOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReportFilingTest {

    private static final String CASE = "2611302700004";

    private ExternalOrderController orders;
    private ProblemReportRecordService reports;
    private ReportFiling filing;

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        reports = mock(ProblemReportRecordService.class);
        filing = new ReportFiling(orders, reports, 1057, new Random(5));
        order(1057);
        Map<Integer, String> subs = new LinkedHashMap<>();
        subs.put(3, "路桥费承担");
        subs.put(21, "路况补贴");
        when(reports.catalog(1069, 1)).thenReturn(new ProblemReportRecordService.Catalog(List.of(
                new SceneOption("订单改派", "客户等不及", -1, "文本说明", true, "全部客户"),
                new SceneOption("订单取消", "车主等不及同意取消", -1, "文本说明", true, "全部客户"),
                new SceneOption("常规报备", "架小轮", -1, "文本说明", true, "全部客户"),
                new SceneOption("时效", "预约救援", 0, "预约时间", true, "全部客户"),
                new SceneOption("费用", "高速路桥费", 1, "补贴", true, "全部客户"),
                new SceneOption("常规报备", "空壳场景", -1, "文本说明", false, "")), subs));
    }

    private void order(Integer toOrg) {
        Map<String, Object> o = new HashMap<>();
        o.put("caseId", CASE);
        o.put("caseFromOrgId", 1069);
        o.put("caseFromOrgName", "一路保险");
        o.put("rescueType", 1);
        o.put("caseStatus", 25);
        o.put("caseStatusName", "救援中");
        o.put("rescueCategoryName", "搭电");
        if (toOrg != null) {
            o.put("caseToOrgId", toOrg);
            o.put("caseToOrgName", toOrg == 1057 ? "123" : "宁波鑫驰");
        }
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
    }

    private static ReportFiling.Params scene(String scene) {
        return new ReportFiling.Params(CASE, scene, null, null, null, null, null, null);
    }

    @Test
    void refusesOrdersNotOwnedByTheReportingCompany() {
        order(null);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> filing.plan(scene("架小轮")));
        assertTrue(e.getMessage().contains("还没派给救援公司"), e.getMessage());
        order(3317);
        e = assertThrows(IllegalStateException.class, () -> filing.plan(scene("架小轮")));
        assertTrue(e.getMessage().contains("宁波鑫驰"), e.getMessage());
        verify(reports, never()).catalog(1069, 1);
    }

    @Test
    void aFinishedOrderTakesNoMoreReports() {
        Map<String, Object> o = new HashMap<>(orders.queryOrder(CASE).getData());
        o.put("caseStatus", 36);
        o.put("caseStatusName", "已完成");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> filing.plan(scene("架小轮")));
        assertTrue(e.getMessage().contains("订单已结束"), e.getMessage());
        verify(reports, never()).catalog(1069, 1);
    }

    @Test
    void anOrderTheSimulationIsAboutToAssignToUsCanBeReportedOnAlongTheWay() {
        order(null);
        assertThrows(IllegalStateException.class, () -> filing.plan(scene("架小轮")), "单独报备：还没派单不行");
        assertEquals("架小轮", filing.plan(scene("架小轮"), 1057).scene().sceneName(), "模拟会先派给 1057，就可以");
        assertThrows(IllegalStateException.class, () -> filing.plan(scene("架小轮"), 3317), "派给别家照样报不了");
    }

    @Test
    void findsTheSceneByExactNameOrAUniqueKeyword() {
        assertEquals("架小轮", filing.plan(scene("架小轮")).scene().sceneName());
        assertEquals("高速路桥费", filing.plan(scene("路桥")).scene().sceneName(), "唯一的包含匹配");

        IllegalArgumentException many = assertThrows(IllegalArgumentException.class, () -> filing.plan(scene("等不及")));
        assertTrue(many.getMessage().contains("客户等不及") && many.getMessage().contains("车主等不及同意取消"), many.getMessage());

        IllegalArgumentException byType = assertThrows(IllegalArgumentException.class, () -> filing.plan(scene("预约时间")));
        assertTrue(byType.getMessage().contains("录入类型是「预约时间」") && byType.getMessage().contains("预约救援"), byType.getMessage());

        IllegalArgumentException none = assertThrows(IllegalArgumentException.class, () -> filing.plan(scene("飞行事故")));
        assertTrue(none.getMessage().contains("可选") && none.getMessage().contains("架小轮"));

        assertThrows(IllegalStateException.class, () -> filing.plan(scene("空壳场景")), "没有客户分支报不了");
    }

    @Test
    void bookingTimeIsTakenAsGivenOrRefusedWhenItCannotBe() {
        String later = LocalDateTime.now().plusDays(1).withHour(15).withMinute(0).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        ReportFiling.Plan plan = filing.plan(new ReportFiling.Params(CASE, "预约救援", null, null, later, null, null, null));
        assertEquals(later + ":00", plan.bookTime());
        assertTrue(plan.summary().contains("预约时间：" + later + ":00"));

        assertThrows(IllegalArgumentException.class,
                () -> filing.plan(new ReportFiling.Params(CASE, "预约救援", null, null, "明天下午三点", null, null, null)));
        assertThrows(IllegalArgumentException.class,
                () -> filing.plan(new ReportFiling.Params(CASE, "预约救援", null, null, "2020-01-01 10:00", null, null, null)));
        assertTrue(filing.plan(scene("预约救援")).bookTime().matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:[03]0:00"), "没给就随机整 / 半点");
    }

    @Test
    void subsidyValuesAreFixedOnTheCardAndSubmittedAsIs() {
        ReportFiling.Plan plan = filing.plan(new ReportFiling.Params(CASE, "高速路桥费", null, "过路费 85 元", null, 85.0, null, "路况"));
        assertEquals(21, plan.subType(), "子类型按名称找");
        assertTrue(plan.mile() > 0);
        assertTrue(plan.summary().contains("路况补贴") && plan.summary().contains("金额 85 元"), plan.summary());
        assertNull(plan.bookTime());

        when(reports.submitWithRecord(any())).thenReturn(new ProblemReportRecordService.SubmitResult(
                "已提交（补贴类 problemType=1，detailId=9）", Map.of("sendStatusDesc", "已发送", "sendMsg", "路桥费 85 元")));
        Map<String, Object> out = filing.run(plan);

        ArgumentCaptor<ProblemReportRecordService.Submission> sub = ArgumentCaptor.forClass(ProblemReportRecordService.Submission.class);
        verify(reports).submitWithRecord(sub.capture());
        assertEquals("费用", sub.getValue().getFirstName());
        assertEquals("高速路桥费", sub.getValue().getSceneName());
        assertEquals("85", sub.getValue().getInputValue());
        assertEquals(21, sub.getValue().getSubType());
        assertEquals(plan.mile(), sub.getValue().getMile());
        assertEquals(1069, sub.getValue().getCompanyId());
        assertTrue(String.valueOf(out.get("done")).contains("报备甲方：已发送"));
    }

    @Test
    void aPlatformRejectionSurfacesAsAFailure() {
        ReportFiling.Plan plan = filing.plan(scene("架小轮"));
        assertTrue(plan.remark().contains("架小轮"), "没给内容自动写一句");
        when(reports.submitWithRecord(any())).thenReturn(new ProblemReportRecordService.SubmitResult("失败 [-1] 订单已改派,无法问题报备", null));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> filing.run(plan));
        assertTrue(e.getMessage().contains("订单已改派"));
    }
}
