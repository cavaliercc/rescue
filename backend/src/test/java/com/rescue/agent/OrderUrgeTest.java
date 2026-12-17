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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrderUrgeTest {

    private static final String CASE = "2612172700009";

    private ExternalOrderController orders;
    private OrderUrge urge;
    private final List<Object[]> requests = new ArrayList<>();
    private Map<String, Object> order;
    private Map<String, Object> companyDetail;
    private Map<String, Object> urgeResponse = Map.of("retCode", 1, "retMsg", "Operate Successful!");

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        orders = mock(ExternalOrderController.class);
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
            return ResponseEntity.ok(urgeResponse);
        });
        urge = new OrderUrge(orders, caller, http, "https://sos.example");
    }

    @Test
    void plansWithAppOfOrderSourceAndPostsUrge() {
        OrderUrge.Plan plan = urge.plan(CASE, "尽快联系客户111！");
        assertEquals("P0040194@1016", plan.app().appId());
        assertTrue(plan.summary().contains("1016"));
        assertTrue(plan.summary().contains("尽快联系客户111！"));
        assertTrue(!plan.summary().contains("app321test"), "确认卡不显示 appSecret");
        Object[] company = requests.get(0);
        assertEquals("https://sos.example/api/oms/company/1016", company[0]);
        assertEquals("admin-token", company[2]);

        Map<String, Object> out = urge.run(plan);
        Object[] post = requests.get(1);
        assertEquals("https://sos.example/api/order/appApi/insurer/insurerUrge", post[0]);
        assertEquals(Map.of("caseId", CASE, "liaisonContent", "尽快联系客户111！",
                "appId", "P0040194@1016", "appSecret", "1016@app321test"), post[1]);
        assertNull(post[2], "催单接口不带 esb-token");
        assertTrue(String.valueOf(out.get("done")).contains("已催单"));
    }

    @Test
    void defaultsContent() {
        assertEquals(OrderUrge.DEFAULT_CONTENT, urge.plan(CASE, " ").content());
    }

    @Test
    void rejectsFinishedOrder() {
        order.put("caseStatus", 40);
        order.put("caseStatusName", "已取消");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> urge.plan(CASE, null));
        assertTrue(e.getMessage().contains("已取消"));
    }

    @Test
    void rejectsSourceWithoutApp() {
        companyDetail.put("appId", "");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> urge.plan(CASE, null));
        assertTrue(e.getMessage().contains("appId"));
    }

    @Test
    void rejectsTooLongContent() {
        assertThrows(IllegalArgumentException.class, () -> urge.plan(CASE, "催".repeat(201)));
    }

    @Test
    void platformRejectionFailsRun() {
        OrderUrge.Plan plan = urge.plan(CASE, null);
        urgeResponse = Map.of("retCode", 99, "retMsg", "系统错误！");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> urge.run(plan));
        assertTrue(e.getMessage().contains("99"));
    }
}
