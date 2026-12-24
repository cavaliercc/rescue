package com.rescue.agent;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrderDutyTest {

    private static final String CASE = "2612012700023";

    private ExternalOrderController orders;
    private OrderDuty duty;
    private final List<MultiValueMap<String, Object>> submittedForms = new ArrayList<>();

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        orders = mock(ExternalOrderController.class);
        ExternalCaller caller = mock(ExternalCaller.class);
        ExternalAuthController auth = mock(ExternalAuthController.class);
        RestTemplate http = mock(RestTemplate.class);

        when(auth.csLoginName()).thenReturn("kefugm@1000");
        when(caller.callAsCustomerService(anyString(), any()))
                .thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("cs-token"));

        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(Map.of(
                "caseId", CASE,
                "caseStatus", 20,
                "caseStatusName", "供应商已签收",
                "vehNo", "川AET760",
                "rescueCategory", 1,
                "rescueProvinceCode", "510000",
                "rescueCityCode", "510100",
                "rescueCountyCode", "510107"
        )));

        when(http.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            HttpEntity<?> entity = inv.getArgument(2);
            if (url.endsWith("/api/oms/caseDuty/getRemarkType")) {
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "list", List.of(
                        Map.of("remarkType", 1, "remarkName", "跟进"),
                        Map.of("remarkType", 3, "remarkName", "补贴"),
                        Map.of("remarkType", 8, "remarkName", "沟通"),
                        Map.of("remarkType", 12, "remarkName", "人工审核")
                )));
            }
            if (url.endsWith("/api/oms/getDictItemList")) {
                Map<?, ?> body = (Map<?, ?>) entity.getBody();
                String dt = String.valueOf(body.get("dictType"));
                if ("SECOND_REMARK_TYPE".equals(dt)) {
                    return ResponseEntity.ok((Map) Map.of("retCode", 1, "list", List.of(
                            Map.of("key", "101", "label", "联系车主"),
                            Map.of("key", "102", "label", "联系供应商")
                    )));
                }
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "list", List.of()));
            }
            if (url.endsWith("/api/oms/allowanceSubTypeList")) {
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "list", List.of(
                        Map.of("key", 2, "value", "增加全程一半公里数"),
                        Map.of("key", 5, "value", "路桥费承担"),
                        Map.of("key", 21, "value", "路况补贴")
                )));
            }
            if (url.endsWith("/api/oms/regionalPriceLimit/queryRegionalPriceLimit")) {
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "detail", Map.of(
                        "createAcctId", "1001",
                        "km20Price", 100,
                        "km30Price", 150,
                        "km40Price", 200,
                        "km50Price", 250,
                        "km51Price", -1
                )));
            }
            if (url.endsWith("/api/oms/flow/orderFlow")) {
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "list", List.of(
                        Map.of("time", "2026-12-01 17:10:00", "createUserName", "坐席张三",
                                "flowTypeDesc", "值班记录", "secondTypeDesc", "沟通", "desc", "已致电车主确认位置")
                )));
            }
            if (url.endsWith("/api/oms/caseDuty/addCaseDutyInfo")) {
                submittedForms.add((MultiValueMap<String, Object>) entity.getBody());
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "retMsg", "success"));
            }
            throw new AssertionError("Unexpected URL: " + url);
        });

        duty = new OrderDuty(orders, caller, auth, http, JsonMapper.builderWithJackson2Defaults().build(), "https://sos.example");
    }

    @Test
    void defaultTypePicksCommunicateAndAppendsRoleTypeZero() {
        OrderDuty.Plan plan = duty.plan(new OrderDuty.Params(CASE, null, "已联系车主，同意等待", null, null, null));
        assertEquals(8, plan.remarkType());
        assertEquals("沟通", plan.remarkTypeName());
        assertTrue(plan.summary().contains("kefugm@1000"));
        assertTrue(plan.summary().contains("沟通（8）"));
        assertTrue(plan.summary().contains("roleType=0"));

        Map<String, Object> res = duty.run(plan);
        assertEquals(1, submittedForms.size());
        MultiValueMap<String, Object> form = submittedForms.get(0);
        assertEquals(CASE, form.getFirst("caseId"));
        assertEquals("8", form.getFirst("remarkType"));
        assertEquals("0", form.getFirst("roleType"));
        assertEquals("已联系车主，同意等待", form.getFirst("remark"));
        assertTrue(String.valueOf(res.get("done")).contains("已新增"));
    }

    @Test
    void matchesTypeByNameAndResolvesSecondRemarkType() {
        OrderDuty.Plan plan = duty.plan(new OrderDuty.Params(CASE, "跟进", "已通知供应商加速出发", "联系供应商", null, null));
        assertEquals(1, plan.remarkType());
        assertEquals("102", plan.secondRemarkType());
        assertEquals("联系供应商", plan.secondRemarkTypeName());

        duty.run(plan);
        MultiValueMap<String, Object> form = submittedForms.get(0);
        assertEquals("1", form.getFirst("remarkType"));
        assertEquals("102", form.getFirst("secondRemarkType"));
        assertFalse(form.containsKey("roleType"));
    }

    @Test
    void subsidyBuildsAllowanceDetailAndChecksPriceLimit() throws Exception {
        OrderDuty.Plan plan = duty.plan(new OrderDuty.Params(
                CASE,
                "补贴",
                null,
                null,
                25.0,
                List.of(
                        new OrderDuty.AllowanceInput("路桥费", 120.0, null),
                        new OrderDuty.AllowanceInput("路况补贴", null, 30.0)
                )));

        assertEquals(3, plan.remarkType());
        // 120 + 30 * 2 (拖车=2元/km) = 180 > 150 (20~30km限价)
        assertEquals(180.0, plan.allowanceTotalCost());
        assertEquals("补贴180元", plan.remark());
        assertTrue(plan.exceedsPriceLimit());
        assertTrue(plan.summary().contains("超出议价限价"));

        duty.run(plan);
        MultiValueMap<String, Object> form = submittedForms.get(0);
        assertEquals("3", form.getFirst("remarkType"));
        assertEquals("补贴180元", form.getFirst("remark"));
        String json = String.valueOf(form.getFirst("allowanceDetail"));
        Map<?, ?> detail = JsonMapper.builderWithJackson2Defaults().build().readValue(json, Map.class);
        assertEquals(CASE, detail.get("caseId"));
        assertEquals(180, detail.get("totalCost"));
        assertEquals(2, ((List<?>) detail.get("list")).size());
    }

    @Test
    void rejectsUnknownTypeAndBlankRemark() {
        IllegalArgumentException badType = assertThrows(IllegalArgumentException.class,
                () -> duty.plan(new OrderDuty.Params(CASE, "不存在类型", "测试", null, null, null)));
        assertTrue(badType.getMessage().contains("沟通(8)"));

        IllegalArgumentException blankRemark = assertThrows(IllegalArgumentException.class,
                () -> duty.plan(new OrderDuty.Params(CASE, "沟通", "  ", null, null, null)));
        assertTrue(blankRemark.getMessage().contains("描述"));
    }

    @Test
    void listDutyInfoReturnsTypesAndExistingRecords() {
        Map<String, Object> info = duty.listDutyInfo(CASE);
        assertEquals(CASE, info.get("caseId"));
        assertEquals(1, info.get("count"));
        assertEquals(4, ((List<?>) info.get("availableTypes")).size());
        assertEquals(1, ((List<?>) info.get("records")).size());
    }
}
