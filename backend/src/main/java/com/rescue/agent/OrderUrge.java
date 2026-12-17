package com.rescue.agent;

import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.util.ExternalRetCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客户（保险公司）催单：{@code POST /api/order/appApi/insurer/insurerUrge}，
 * 报文 {@code {caseId, liaisonContent, appId, appSecret}}，不带 esb-token，靠 appId / appSecret 认客户身份。
 * <p>
 * appId / appSecret 是平台「客户管理」里每家客户公司的接口凭证（如 1016 江苏人保 = {@code P0040194@1016} /
 * {@code 1016@app321test}），预检时按订单的来源机构 {@code caseFromOrgId} 用管理员账号现查
 * {@code GET /api/oms/company/{orgId}} 的 {@code detail.appId / appSecret}（坐席账号查会报「无权做此操作」）。
 */
@Slf4j
@Component
public class OrderUrge {

    static final String PATH = "/api/order/appApi/insurer/insurerUrge";
    static final String DEFAULT_CONTENT = "请尽快安排救援";
    static final int MAX_CONTENT = 200;

    /** 客户公司的接口凭证 */
    public record App(int orgId, String orgName, String appId, String appSecret) {
    }

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final RestTemplate http;
    private final String baseUrl;

    @Autowired
    public OrderUrge(ExternalOrderController orders,
                     ExternalCaller caller,
                     RestTemplate http,
                     @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.orders = orders;
        this.caller = caller;
        this.http = http;
        this.baseUrl = baseUrl;
    }

    public record Plan(String caseId, String statusName, String vehNo, App app, String content) {
        public String title() {
            return "催单 " + caseId;
        }

        public String summary() {
            return "用客户催单接口（insurerUrge）以来源客户身份催单：\n· 订单：" + caseId
                    + (vehNo == null || vehNo.isBlank() ? "" : "（" + vehNo + "）") + "，当前「" + statusName + "」"
                    + "\n· 来源客户：" + app.orgId() + (app.orgName().isBlank() ? "" : " " + app.orgName())
                    + "，appId " + app.appId()
                    + "\n· 催单内容：" + content;
        }
    }

    public Plan plan(String caseId, String content) {
        String c = content == null || content.isBlank() ? DEFAULT_CONTENT : content.trim();
        if (c.length() > MAX_CONTENT) throw new IllegalArgumentException("催单内容最长 " + MAX_CONTENT + " 字");

        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + caseId + " 已是「" + statusName + "」，不用再催");
        }
        Integer fromOrg = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
        if (fromOrg == null) throw new IllegalStateException("订单 " + caseId + " 没有来源机构（caseFromOrgId），不知道用哪家客户的身份催单");
        App app = appOf(fromOrg, OrderSimulation.str(order.get("caseFromOrgName")));
        return new Plan(caseId, statusName, OrderSimulation.str(order.get("vehNo")), app, c);
    }

    /** 管理员账号查客户公司明细，取接口凭证 */
    @SuppressWarnings("unchecked")
    App appOf(int orgId, String orderOrgName) {
        ApiResponse<Map<String, Object>> res = caller.callAsAdmin("查客户公司 " + orgId, token -> {
            HttpHeaders headers = new HttpHeaders();
            headers.set("esb-token", token);
            ResponseEntity<Map> resp = http.exchange(baseUrl + "/api/oms/company/" + orgId, HttpMethod.GET,
                    new HttpEntity<>(headers), Map.class);
            Map<String, Object> body = resp.getBody();
            if (body == null) return ApiResponse.fail("查客户公司 " + orgId + "：平台无响应");
            if (!ExternalRetCode.isSuccess(body.get("retCode"))) {
                return ApiResponse.fail("查客户公司 " + orgId + " 失败：[" + body.get("retCode") + "] " + body.get("retMsg"));
            }
            return ApiResponse.ok(body);
        });
        if (res == null || res.getCode() != 200 || res.getData() == null) {
            throw new IllegalStateException(res == null ? "查客户公司 " + orgId + " 无响应" : res.getMsg());
        }
        Object detail = res.getData().get("detail");
        Map<String, Object> d = detail instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        String appId = OrderSimulation.str(d.get("appId")).trim();
        String secret = OrderSimulation.str(d.get("appSecret")).trim();
        String name = OrderSimulation.str(d.get("companyName"));
        if (name.isBlank()) name = orderOrgName == null ? "" : orderOrgName;
        if (appId.isEmpty() || secret.isEmpty()) {
            throw new IllegalStateException("来源客户 " + orgId + (name.isBlank() ? "" : "（" + name + "）")
                    + " 在平台「客户管理」里没配接口 appId / appSecret，用不了客户催单接口");
        }
        return new App(orgId, name, appId, secret);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> run(Plan plan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", plan.caseId());
        body.put("liaisonContent", plan.content());
        body.put("appId", plan.app().appId());
        body.put("appSecret", plan.app().appSecret());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = http.exchange(baseUrl + PATH, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
        Map<String, Object> r = resp.getBody();
        if (r == null) throw new IllegalStateException("催单接口无响应");
        if (!ExternalRetCode.isSuccess(r.get("retCode"))) {
            throw new IllegalStateException("催单被拒：[" + r.get("retCode") + "] " + r.get("retMsg"));
        }
        log.info("[agent] 催单 caseId={} appId={} content={}", plan.caseId(), plan.app().appId(), plan.content());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("content", plan.content());
        out.put("done", "已催单（订单 " + plan.caseId() + "，以 " + plan.app().orgName() + " 身份，内容「" + plan.content()
                + "」），平台回 " + r.get("retCode") + (r.get("retMsg") == null ? "" : " " + r.get("retMsg")));
        return out;
    }
}
