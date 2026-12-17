package com.rescue.agent;

import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrderInsurerTest {

    private static final String CASE = "2612172700009";

    private OrderInsurer insurer;
    private final List<Object[]> requests = new ArrayList<>();
    private Map<String, Object> order;
    private Map<String, Object> companyDetail;
    private Map<String, Object> postResponse = Map.of("retCode", 1, "retMsg", "Operate Successful!");
    private Map<String, Object> evaluation = Map.of("scoreName", "未评价");

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        ExternalOrderController orders = mock(ExternalOrderController.class);
        ExternalCaller caller = mock(ExternalCaller.class);
        RestTemplate http = mock(RestTemplate.class);
        order = new HashMap<>(Map.of("caseId", CASE, "caseStatus", 20, "caseStatusName", "供应商已签收",
                "caseFromOrgId", 1016, "caseFromOrgName", "江苏人保", "vehNo", "苏A12345"));
        companyDetail = new HashMap<>(Map.of("companyName", "中国人民财产保险股份有限公司江苏省分公司",
                "appId", "P0040194@1016", "appSecret", "1016@app321test"));

        when(orders.queryOrder(CASE)).thenAnswer(inv -> ApiResponse.ok(order));
        when(caller.callAsAdmin(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("admin-token"));
        when(http.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            HttpEntity<?> entity = inv.getArgument(2);
            requests.add(new Object[]{url, entity.getBody(), entity.getHeaders().getFirst("esb-token")});
            if (url.endsWith("/api/oms/company/1016")) {
                return ResponseEntity.ok(Map.of("retCode", 1, "detail", companyDetail));
            }
            if (url.endsWith(OrderInsurer.EVALUATION_QUERY_PATH)) {
                return ResponseEntity.ok(Map.of("retCode", 1, "detail", evaluation));
            }
            return ResponseEntity.ok(postResponse);
        });
        insurer = new OrderInsurer(orders, caller, http, "https://sos.example");
    }

    private Object[] request(String pathSuffix) {
        return requests.stream().filter(r -> String.valueOf(r[0]).endsWith(pathSuffix)).reduce((a, b) -> b).orElseThrow();
    }

    // ── 催单 ──

    @Test
    void urgeUsesAppOfOrderSource() {
        OrderInsurer.UrgePlan plan = insurer.planUrge(CASE, "尽快联系客户111！");
        assertEquals("P0040194@1016", plan.app().appId());
        assertTrue(plan.summary().contains("1016"));
        assertTrue(plan.summary().contains("尽快联系客户111！"));
        assertFalse(plan.summary().contains("app321test"), "确认卡不显示 appSecret");
        Object[] company = request("/api/oms/company/1016");
        assertEquals("https://sos.example/api/oms/company/1016", company[0]);
        assertEquals("admin-token", company[2]);

        Map<String, Object> out = insurer.runUrge(plan);
        Object[] post = request(OrderInsurer.URGE_PATH);
        assertEquals("https://sos.example/api/order/appApi/insurer/insurerUrge", post[0]);
        assertEquals(Map.of("caseId", CASE, "liaisonContent", "尽快联系客户111！",
                "appId", "P0040194@1016", "appSecret", "1016@app321test"), post[1]);
        assertNull(post[2], "客户侧接口不带 esb-token");
        assertTrue(String.valueOf(out.get("done")).contains("已催单"));
    }

    @Test
    void urgeDefaultsContent() {
        assertEquals(OrderInsurer.DEFAULT_CONTENT, insurer.planUrge(CASE, " ").content());
    }

    @Test
    void urgeRejectsFinishedOrder() {
        order.put("caseStatus", 40);
        order.put("caseStatusName", "已取消");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> insurer.planUrge(CASE, null));
        assertTrue(e.getMessage().contains("已取消"));
    }

    @Test
    void rejectsSourceWithoutApp() {
        companyDetail.put("appId", "");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> insurer.planUrge(CASE, null));
        assertTrue(e.getMessage().contains("appId"));
    }

    @Test
    void urgeRejectsTooLongContent() {
        assertThrows(IllegalArgumentException.class, () -> insurer.planUrge(CASE, "催".repeat(201)));
    }

    @Test
    void platformRejectionFailsRun() {
        OrderInsurer.UrgePlan plan = insurer.planUrge(CASE, null);
        postResponse = Map.of("retCode", 99, "retMsg", "系统错误！");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> insurer.runUrge(plan));
        assertTrue(e.getMessage().contains("99"));
    }

    // ── 评价 ──

    @Test
    void evaluatePostsScoreAsGivenAndReadsBack() {
        order.put("caseStatus", 36);
        order.put("caseStatusName", "已完成");
        OrderInsurer.EvaluatePlan plan = insurer.planEvaluate(CASE, 1.0);
        assertEquals(1, plan.score());
        assertFalse(plan.summary().contains("已有评价"));
        assertFalse(plan.summary().contains("app321test"));
        assertEquals("admin-token", request(OrderInsurer.EVALUATION_QUERY_PATH)[2]);

        evaluation = Map.of("scoreName", "不满意", "score", 40, "typeName", "用户短信评价", "time", "2026-12-17 10:35:54");
        Map<String, Object> out = insurer.runEvaluate(plan);
        Object[] post = request(OrderInsurer.EVALUATE_PATH);
        assertEquals("https://sos.example/api/order/appApi/insurer/evaluationRescue", post[0]);
        assertEquals(Map.of("caseId", CASE, "evaluationScore", 1,
                "appId", "P0040194@1016", "appSecret", "1016@app321test"), post[1]);
        assertNull(post[2]);
        assertTrue(String.valueOf(out.get("done")).contains("不满意（40 分）"));
    }

    @Test
    void evaluateWarnsWhenAlreadyEvaluated() {
        order.put("caseStatus", 38);
        order.put("caseStatusName", "空驶");
        evaluation = Map.of("scoreName", "不满意", "score", 40, "typeName", "用户短信评价", "time", "2026-12-17 10:35:54");
        OrderInsurer.EvaluatePlan plan = insurer.planEvaluate(CASE, "5");
        assertEquals(5, plan.score());
        assertTrue(plan.summary().contains("已有评价：不满意（40 分）"));
    }

    @Test
    void evaluateRejectsUnfinishedOrder() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> insurer.planEvaluate(CASE, 1));
        assertTrue(e.getMessage().contains("供应商已签收"));
    }

    @Test
    void evaluateRejectsBadScore() {
        order.put("caseStatus", 36);
        assertThrows(IllegalArgumentException.class, () -> insurer.planEvaluate(CASE, null));
        assertThrows(IllegalArgumentException.class, () -> insurer.planEvaluate(CASE, "好评"));
        assertThrows(IllegalArgumentException.class, () -> insurer.planEvaluate(CASE, 1.5));
        assertThrows(IllegalArgumentException.class, () -> insurer.planEvaluate(CASE, -1));
        assertThrows(IllegalArgumentException.class, () -> insurer.planEvaluate(CASE, 101));
    }
}
