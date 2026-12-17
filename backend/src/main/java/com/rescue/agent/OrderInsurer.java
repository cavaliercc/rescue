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
 * 客户（保险公司）侧接口：以订单来源客户的身份操作，报文带 {@code appId / appSecret}，不带 esb-token。
 * <ul>
 *   <li><b>催单</b>（{@link #planUrge} / {@link #runUrge}）：{@code POST /api/order/appApi/insurer/insurerUrge}，
 *       {@code {caseId, liaisonContent, appId, appSecret}}。</li>
 *   <li><b>评价</b>（{@link #planEvaluate} / {@link #runEvaluate}）：{@code POST /api/order/appApi/insurer/evaluationRescue}，
 *       {@code {caseId, evaluationScore, appId, appSecret}}，分值原样传（实测 1 → 平台显示「不满意」，记 40 分）；
 *       提交前后用 {@code oms/evaluation/queryCaseEvaluationByCaseId} 查平台显示的评价。</li>
 * </ul>
 * appId / appSecret 是平台「客户管理」里每家客户公司的接口凭证（如 1016 江苏人保 = {@code P0040194@1016}），
 * 预检时按订单的来源机构 {@code caseFromOrgId} 用管理员账号现查 {@code GET /api/oms/company/{orgId}} 的
 * {@code detail.appId / appSecret}（坐席账号查会报「无权做此操作」）。
 */
@Slf4j
@Component
public class OrderInsurer {

    static final String URGE_PATH = "/api/order/appApi/insurer/insurerUrge";
    static final String EVALUATE_PATH = "/api/order/appApi/insurer/evaluationRescue";
    static final String EVALUATION_QUERY_PATH = "/api/oms/evaluation/queryCaseEvaluationByCaseId";
    static final String DEFAULT_CONTENT = "请尽快安排救援";
    static final int MAX_CONTENT = 200;
    static final int MAX_SCORE = 100;

    /** 客户公司的接口凭证 */
    public record App(int orgId, String orgName, String appId, String appSecret) {
    }

    /** 平台上这单的评价；{@code scoreName} 没评过时是「未评价」 */
    public record Evaluation(String scoreName, Integer score, String typeName, String time) {
        boolean evaluated() {
            return score != null || !(scoreName.isBlank() || "未评价".equals(scoreName));
        }

        String text() {
            if (!evaluated()) return scoreName.isBlank() ? "未评价" : scoreName;
            return scoreName + (score == null ? "" : "（" + score + " 分）")
                    + (typeName.isBlank() ? "" : "，" + typeName) + (time.isBlank() ? "" : "，" + time);
        }
    }

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final RestTemplate http;
    private final String baseUrl;

    @Autowired
    public OrderInsurer(ExternalOrderController orders,
                        ExternalCaller caller,
                        RestTemplate http,
                        @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.orders = orders;
        this.caller = caller;
        this.http = http;
        this.baseUrl = baseUrl;
    }

    // ── 催单 ────────────────────────────────────────────────────

    public record UrgePlan(String caseId, String statusName, String vehNo, App app, String content) {
        public String title() {
            return "催单 " + caseId;
        }

        public String summary() {
            return "用客户催单接口（insurerUrge）以来源客户身份催单：\n· 订单：" + orderText(caseId, vehNo, statusName)
                    + "\n· 来源客户：" + appText(app)
                    + "\n· 催单内容：" + content;
        }
    }

    public UrgePlan planUrge(String caseId, String content) {
        String c = content == null || content.isBlank() ? DEFAULT_CONTENT : content.trim();
        if (c.length() > MAX_CONTENT) throw new IllegalArgumentException("催单内容最长 " + MAX_CONTENT + " 字");
        Map<String, Object> order = queryOrder(caseId);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + caseId + " 已是「" + statusName + "」，不用再催");
        }
        return new UrgePlan(caseId, statusName, OrderSimulation.str(order.get("vehNo")), appOf(caseId, order), c);
    }

    public Map<String, Object> runUrge(UrgePlan plan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", plan.caseId());
        body.put("liaisonContent", plan.content());
        Map<String, Object> r = postAsInsurer(URGE_PATH, body, plan.app(), "催单");
        log.info("[agent] 催单 caseId={} appId={} content={}", plan.caseId(), plan.app().appId(), plan.content());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("content", plan.content());
        out.put("done", "已催单（订单 " + plan.caseId() + "，以 " + plan.app().orgName() + " 身份，内容「" + plan.content()
                + "」），平台回 " + retText(r));
        return out;
    }

    // ── 评价 ────────────────────────────────────────────────────

    public record EvaluatePlan(String caseId, String statusName, String vehNo, App app, int score, Evaluation before) {
        public String title() {
            return "客户评价 " + caseId + "（" + score + " 分）";
        }

        public String summary() {
            StringBuilder sb = new StringBuilder("用客户评价接口（evaluationRescue）以来源客户身份评价：\n· 订单：")
                    .append(orderText(caseId, vehNo, statusName))
                    .append("\n· 来源客户：").append(appText(app))
                    .append("\n· 评价分值：").append(score).append("（原样提交，平台显示成哪档以提交后回查为准）");
            if (before != null && before.evaluated()) {
                sb.append("\n· ⚠ 这单平台上已有评价：").append(before.text()).append("，再提交可能被拒或覆盖");
            }
            return sb.toString();
        }
    }

    public EvaluatePlan planEvaluate(String caseId, Object scoreArg) {
        Integer score = scoreArg instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue()) ? n.intValue()
                : OrderSimulation.intOrNull(scoreArg == null ? null : String.valueOf(scoreArg).trim());
        if (score == null) throw new IllegalArgumentException("评价分值要填整数，收到：" + scoreArg);
        if (score < 0 || score > MAX_SCORE) throw new IllegalArgumentException("评价分值要在 0~" + MAX_SCORE + " 之间，收到：" + score);
        Map<String, Object> order = queryOrder(caseId);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status != 36 && status != 38) {
            throw new IllegalStateException("订单 " + caseId + " 当前「" + statusName + "」，客户评价要等订单完成（已完成 36 / 空驶 38）");
        }
        App app = appOf(caseId, order);
        return new EvaluatePlan(caseId, statusName, OrderSimulation.str(order.get("vehNo")), app, score, evaluationOrNull(caseId));
    }

    public Map<String, Object> runEvaluate(EvaluatePlan plan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", plan.caseId());
        body.put("evaluationScore", plan.score());
        Map<String, Object> r = postAsInsurer(EVALUATE_PATH, body, plan.app(), "客户评价");
        log.info("[agent] 客户评价 caseId={} appId={} score={}", plan.caseId(), plan.app().appId(), plan.score());
        Evaluation after = evaluationOrNull(plan.caseId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("evaluationScore", plan.score());
        if (after != null) out.put("platformEvaluation", after.text());
        out.put("done", "已提交客户评价（订单 " + plan.caseId() + "，以 " + plan.app().orgName() + " 身份，分值 " + plan.score()
                + "），平台回 " + retText(r)
                + (after == null ? "；回查评价失败，去订单详情看一下" : "；平台现在显示：" + after.text()));
        return out;
    }

    /** 平台上这单的评价（管理员账号查）；查不到回 null，不挡预检 */
    @SuppressWarnings("unchecked")
    Evaluation evaluationOrNull(String caseId) {
        try {
            ApiResponse<Map<String, Object>> res = caller.callAsAdmin("查订单评价", token -> {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.set("esb-token", token);
                ResponseEntity<Map> resp = http.exchange(baseUrl + EVALUATION_QUERY_PATH, HttpMethod.POST,
                        new HttpEntity<>(Map.of("caseId", caseId), headers), Map.class);
                Map<String, Object> b = resp.getBody();
                return b != null && ExternalRetCode.isSuccess(b.get("retCode")) ? ApiResponse.ok(b) : ApiResponse.fail("查订单评价失败");
            });
            if (res == null || res.getCode() != 200 || res.getData() == null) return null;
            if (!(res.getData().get("detail") instanceof Map<?, ?> d)) return null;
            return new Evaluation(OrderSimulation.str(d.get("scoreName")), OrderSimulation.intOrNull(d.get("score")),
                    OrderSimulation.str(d.get("typeName")), OrderSimulation.str(d.get("time")));
        } catch (RuntimeException e) {
            log.info("[agent] 查订单 {} 评价失败: {}", caseId, e.getMessage());
            return null;
        }
    }

    // ── 公共 ────────────────────────────────────────────────────

    private Map<String, Object> queryOrder(String caseId) {
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);
        return order;
    }

    private App appOf(String caseId, Map<String, Object> order) {
        Integer fromOrg = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
        if (fromOrg == null) {
            throw new IllegalStateException("订单 " + caseId + " 没有来源机构（caseFromOrgId），不知道用哪家客户的身份");
        }
        return appOf(fromOrg, OrderSimulation.str(order.get("caseFromOrgName")));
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
                    + " 在平台「客户管理」里没配接口 appId / appSecret，用不了客户侧接口");
        }
        return new App(orgId, name, appId, secret);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> postAsInsurer(String path, Map<String, Object> fields, App app, String label) {
        Map<String, Object> body = new LinkedHashMap<>(fields);
        body.put("appId", app.appId());
        body.put("appSecret", app.appSecret());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
        Map<String, Object> r = resp.getBody();
        if (r == null) throw new IllegalStateException(label + "接口无响应");
        if (!ExternalRetCode.isSuccess(r.get("retCode"))) {
            throw new IllegalStateException(label + "被拒：[" + r.get("retCode") + "] " + r.get("retMsg"));
        }
        return r;
    }

    private static String retText(Map<String, Object> r) {
        return r.get("retCode") + (r.get("retMsg") == null ? "" : " " + r.get("retMsg"));
    }

    static String orderText(String caseId, String vehNo, String statusName) {
        return caseId + (vehNo == null || vehNo.isBlank() ? "" : "（" + vehNo + "）") + "，当前「" + statusName + "」";
    }

    static String appText(App app) {
        return app.orgId() + (app.orgName().isBlank() ? "" : " " + app.orgName()) + "，appId " + app.appId();
    }
}
