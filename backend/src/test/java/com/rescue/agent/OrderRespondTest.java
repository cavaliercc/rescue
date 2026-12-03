package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.dto.ApiResponse;
import com.rescue.service.AmapService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrderRespondTest {

    private static final String CASE = "2612012700021";

    private AmapService amap;
    private OrderRespond respond;
    private List<Map<String, Object>> abnormalList;
    private final List<Object[]> calls = new ArrayList<>();

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        ExternalCaller caller = mock(ExternalCaller.class);
        ExternalAuthController auth = mock(ExternalAuthController.class);
        OrderDuty duty = mock(OrderDuty.class);
        amap = mock(AmapService.class);
        RestTemplate http = mock(RestTemplate.class);

        when(auth.csLoginName()).thenReturn("kefugm@1000");
        when(auth.getCsAcctId()).thenReturn("18102999000006");
        when(caller.callAsCustomerService(anyString(), any()))
                .thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("cs-token"));

        when(duty.queryRemarkTypes(CASE)).thenReturn(List.of(
                new OrderDuty.RemarkTypeOption(8, "沟通"),
                new OrderDuty.RemarkTypeOption(1, "跟进"),
                new OrderDuty.RemarkTypeOption(3, "补贴")
        ));

        abnormalList = new ArrayList<>(List.of(
                Map.of(
                        "recordId", "R100",
                        "abnormalType", 20,
                        "abnormalDesc", "跟单组未派单",
                        "currentTime", "2026-12-01 17:10:00",
                        "dispatchUserName", "坐席小李",
                        "handleResult", 0
                )
        ));

        when(http.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            HttpEntity<?> entity = inv.getArgument(2);
            if (url.endsWith("/api/cdms/customerService/queryAbnormalTaskList")) {
                return ResponseEntity.ok((Map) Map.of(
                        "retCode", 1,
                        "caseBaseInfo", Map.of("vehNo", "粤AD25204", "rescueCityName", "广州市"),
                        "list", abnormalList
                ));
            }
            if (url.contains("/api/cdms/customerService/getReminderNo")) {
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "reminderNo", "REM20261201"));
            }
            if (url.endsWith("/api/cdms/customerService/addResponse")
                    || url.endsWith("/api/cdms/commonAbnormal/updateCommonAbnormalInfo")
                    || url.endsWith("/api/oms/caseDuty/addCaseDutyInfo")) {
                calls.add(new Object[]{url, entity.getBody()});
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "retMsg", "success"));
            }
            throw new AssertionError("Unexpected URL: " + url);
        });

        respond = new OrderRespond(caller, auth, duty, amap, http, "https://sos.example");
    }

    @Test
    @SuppressWarnings("unchecked")
    void normalAbnormalCallsAddResponseThenAddCaseDutyInfo() {
        OrderRespond.Plan plan = respond.plan(new OrderRespond.Params(
                CASE, null, null, "已催促派单", null, null, null, 30, null, null, false));
        assertEquals(1, plan.targets().size());
        assertEquals(20, plan.targets().get(0).abnormalType());
        assertEquals(8, plan.remarkType());
        assertTrue(plan.summary().contains("跟单组未派单"));
        assertTrue(plan.summary().contains("关闭异常提醒：30 分钟"));

        Map<String, Object> out = respond.run(plan);
        assertEquals(1, out.get("respondedCount"));
        assertEquals(2, calls.size());
        assertTrue(String.valueOf(calls.get(0)[0]).endsWith("/api/cdms/customerService/addResponse"));
        Map<String, Object> pa = (Map<String, Object>) calls.get(0)[1];
        assertEquals("18102999000006", pa.get("acctId"));
        assertEquals(20, pa.get("abnormalType"));
        assertEquals(30, pa.get("closeAbnormalMinutes"));

        assertTrue(String.valueOf(calls.get(1)[0]).endsWith("/api/oms/caseDuty/addCaseDutyInfo"));
        MultiValueMap<String, Object> fd = (MultiValueMap<String, Object>) calls.get(1)[1];
        assertEquals("8", fd.getFirst("remarkType"));
        assertEquals("0", fd.getFirst("roleType"));
        assertEquals("已催促派单", fd.getFirst("remark"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void phoneAbnormalCallsCommonAbnormalInfoWithResponseResults() {
        abnormalList = List.of(Map.of(
                "recordId", "R55",
                "abnormalType", 55,
                "abnormalDesc", "电话异常",
                "handleResult", 0
        ));

        OrderRespond.Plan plan = respond.plan(new OrderRespond.Params(
                CASE, "电话", null, "已安抚车主", null, null, "已回电确认", null, "已接通", null, false));
        respond.run(plan);

        assertEquals(1, calls.size());
        assertTrue(String.valueOf(calls.get(0)[0]).endsWith("/api/cdms/commonAbnormal/updateCommonAbnormalInfo"));
        Map<String, Object> body = (Map<String, Object>) calls.get(0)[1];
        assertEquals("R55", body.get("recordId"));
        assertEquals("已接通已安抚车主", body.get("handleRemark"));
        assertEquals("已回电确认", body.get("processDesc"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiplePendingRequiresSelectionOrRespondAllAndHandlesUrgeAndNoDest() {
        abnormalList = List.of(
                Map.of("recordId", "R14", "abnormalType", 14, "abnormalDesc", "客户催单", "handleResult", 0),
                Map.of("recordId", "R29", "abnormalType", 29, "abnormalDesc", "事故无目的地", "handleResult", 0),
                Map.of("recordId", "R17", "abnormalType", 17, "abnormalDesc", "不可响应项", "handleResult", 0),
                Map.of("recordId", "R99", "abnormalType", 20, "abnormalDesc", "已处理项", "handleResult", 1)
        );

        Map<String, Object> listed = respond.listAbnormals(CASE);
        assertEquals(4, listed.get("total"));
        assertEquals(2L, listed.get("pendingCount"));

        // 未指定且 respondAll=false 时报错列出候选
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> respond.plan(new OrderRespond.Params(CASE, null, null, null, null, null, null, null, null, null, false)));
        assertTrue(ex.getMessage().contains("客户催单"));
        assertTrue(ex.getMessage().contains("事故无目的地"));

        // respondAll=true 含 29 时自动高德解析目的地，且 14 自动补 reminderNo
        when(amap.geocode("白云区修理厂", "广州市")).thenReturn(new AmapService.Located(
                new AmapService.Point("113.27", "23.16"), "广东省广州市白云区修理厂", "440111", "广东省", "广州市"));

        OrderRespond.Plan allPlan = respond.plan(new OrderRespond.Params(
                CASE, null, null, "已核实处理", null, null, null, null, null, "白云区修理厂", true));
        assertEquals(2, allPlan.targets().size());

        respond.run(allPlan);
        assertEquals(4, calls.size()); // 2 × (addResponse + addCaseDutyInfo)
        Map<String, Object> urgeBody = (Map<String, Object>) calls.get(0)[1];
        assertEquals("REM20261201", urgeBody.get("reminderNo"));
        Map<String, Object> destBody = (Map<String, Object>) calls.get(2)[1];
        assertEquals("广东省广州市白云区修理厂", destBody.get("destAddress"));
        assertEquals("440111", destBody.get("destCountyCode"));
    }

    @Test
    void rejectsWhenNoPendingAbnormals() {
        abnormalList = List.of(Map.of(
                "recordId", "R1", "abnormalType", 20, "abnormalDesc", "跟单组未派单", "handleResult", 1));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> respond.plan(new OrderRespond.Params(CASE, null, null, "处理", null, null, null, null, null, null, false)));
        assertTrue(ex.getMessage().contains("没有待响应"));
    }
}
