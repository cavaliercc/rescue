package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.PreDispatchService;
import com.rescue.service.TaskService;
import com.rescue.util.ExternalRetCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 供应商拒绝 / 退回：救援公司把派给它的单推回平台。语义照平台前端 v3.0 的 rescue-reject-modal / rescue-back-modal：
 * 两个按钮调同一个接口 {@code POST rms/supplierBack}，只看订单状态——10 已派单叫「拒绝」、20 已签收叫「退回」，
 * 都由<b>这家公司自己的调度账号</b>操作，原因字典 {@code RESCUE_REJECT_BACK_REASON}（分组 {@code COMPANY_BACK}）必选。
 * <p>
 * 已调度、技师没到达的单平台没有退回按钮：先撤回技师（{@link OrderClosing} 的 taskCancel，订单回到 20）再退回，一张确认卡。
 * 坐席把单拿回来是另一回事，见 {@link OrderClosing} 的 RETRACT。2026-12-30 实测见 docs/dev/agent.md。
 */
@Slf4j
@Component
public class SupplierReturn {

    static final String REASON_DICT = "RESCUE_REJECT_BACK_REASON";
    static final String REASON_GROUP = "COMPANY_BACK";
    /** 一次最多几单 */
    static final int MAX_BATCH = 10;
    /** 救援公司自有订单，平台不给拒绝 / 退回按钮（v3.0 policyClauseFlag32） */
    private static final int OWN_ORDER = 32;

    private final ExternalOrderController orders;
    private final PreDispatchService suppliers;
    private final OrderClosing closing;
    private final TaskService tasks;
    private final RestTemplate http;
    private final String baseUrl;
    /** 回查订单的间隔：平台处理要一会儿 */
    private final long pollMs;

    @Autowired
    public SupplierReturn(ExternalOrderController orders, PreDispatchService suppliers, OrderClosing closing, TaskService tasks,
                          RestTemplate http, @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this(orders, suppliers, closing, tasks, http, baseUrl, 1500);
    }

    SupplierReturn(ExternalOrderController orders, PreDispatchService suppliers, OrderClosing closing, TaskService tasks,
                   RestTemplate http, String baseUrl, long pollMs) {
        this.orders = orders;
        this.suppliers = suppliers;
        this.closing = closing;
        this.tasks = tasks;
        this.http = http;
        this.baseUrl = baseUrl;
        this.pollMs = pollMs;
    }

    /** {@code recall} 非空 = 技师已调度，要先撤回的那位；{@code rejectOnly} 留着执行前重新预检；
     *  {@code backTime} 是平台上次记的退回时间，变了就说明这次退回生效了 */
    public record Plan(String caseId, String statusName, long orgId, String orgName, boolean reject, OrderClosing.Plan recall,
                       OrderClosing.Option reason, String remark, boolean rejectOnly, String backTime) {

        String verb() {
            return reject ? "拒绝" : "退回";
        }

        String org() {
            return orgName + "（" + orgId + "）";
        }

        public String title() {
            return "供应商" + verb() + " " + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（平台：" + statusName + "）");
            if (recall != null) {
                lines.add("· 先撤回技师 " + recall.techName() + "（取消救援任务 " + recall.workId() + "，订单回到「供应商已签收」），再退回");
                if (!recall.localTasks().isEmpty()) {
                    lines.add("· 同时停掉本系统这单还在跑的模拟任务：" + String.join("、", recall.localTasks()));
                }
            }
            lines.add("· 用「" + org() + "」自己的调度账号" + verb() + "这单" + (reject
                    ? "（它还没签收，平台上这一步叫「拒绝」）" : "（它已经签收，平台上这一步叫「退回」）"));
            lines.add("· 原因：" + reason.label() + (remark.isEmpty() ? "" : "；备注：" + remark));
            lines.add("· 订单回到「未派单」，本系统不会自动改派；平台约 50 秒后可能自动派给别家");
            return String.join("\n", lines);
        }

        /** 批量确认卡上的一行 */
        String brief() {
            return caseId + "（" + statusName + "）：" + (recall == null ? "" : "先撤回 " + recall.techName() + "，")
                    + org() + " " + verb();
        }
    }

    /** 预检没过的单列在 skipped（「单号：原因」），不进确认 */
    public record Batch(List<Plan> plans, List<String> skipped) {
        public String title() {
            return "供应商批量退回 " + plans.size() + " 单";
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("· 共 " + plans.size() + " 单，用各自救援公司的调度账号逐单处理，某单失败不影响其它单：");
            for (int i = 0; i < plans.size(); i++) lines.add("  " + (i + 1) + ". " + plans.get(i).brief());
            Plan first = plans.get(0);
            lines.add("· 原因：" + first.reason().label() + (first.remark().isEmpty() ? "" : "；备注：" + first.remark()));
            if (!skipped.isEmpty()) {
                lines.add("· 跳过 " + skipped.size() + " 单：");
                for (String s : skipped) lines.add("  - " + s);
            }
            lines.add("· 订单回到「未派单」，本系统不会自动改派；平台约 50 秒后可能自动派给别家");
            return String.join("\n", lines);
        }
    }

    // ── 预览 ────────────────────────────────────────────────────

    /** rejectOnly：用户明说「拒绝」，签收过就不替他改成退回；company：用户点了名的公司（编号或名称），这单不在它手里就拒；不给就是当前那家 */
    public Plan plan(String caseId, boolean rejectOnly, String company, String reason, String remark) {
        String id = caseId == null ? "" : caseId.trim();
        if (!id.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + caseId);
        Map<String, Object> order = order(id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        Integer orgId = OrderSimulation.intOrNull(order.get("caseToOrgId"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，供应商退不了"
                    + (status == 40 ? "" : "；要退的是核算就用核算退回（return_cost）"));
        }
        if (status < 10 || orgId == null) {
            throw new IllegalStateException("订单 " + id + " 还是「" + statusName + "」，没派给救援公司，没有供应商可以拒绝 / 退回");
        }
        String orgName = OrderSimulation.str(order.get("caseToOrgName"));
        if (company != null && !company.isBlank()) {
            String c = company.trim();
            boolean same = c.matches("\\d+") ? c.equals(String.valueOf(orgId)) : orgName.contains(c) || c.contains(orgName) && !orgName.isEmpty();
            if (!same) throw new IllegalStateException("订单 " + id + " 现在在「" + orgName + "（" + orgId + "）」手里，不是「" + c + "」，它拒绝 / 退回不了");
        }
        if (Objects.equals(OrderSimulation.intOrNull(order.get("policyClauseFlag")), OWN_ORDER)) {
            throw new IllegalStateException("订单 " + id + " 是救援公司自有订单，平台不让供应商拒绝 / 退回");
        }
        boolean reject = status == 10;
        if (rejectOnly && !reject) {
            throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，供应商签收过了，拒绝不了，现在只能退回；要退回请明说");
        }
        OrderClosing.Plan recall = null;
        if (status == 22 || status == 25) {
            OrderClosing.RescueTask task = closing.currentTask(id);
            if (task == null) {
                throw new IllegalStateException("订单 " + id + " 是「" + statusName + "」，但没查到进行中的救援任务，撤不了技师，也就退不回去；过一会儿再试");
            }
            if (task.taskStatus() >= 32) {
                throw new IllegalStateException("技师 " + task.techName() + " 已经到达，供应商退不了；要结束这单用空驶（empty_run），"
                        + "要重来由坐席收回订单（retract_order）");
            }
            recall = closing.plan(OrderClosing.Kind.CANCEL_TASK, id, null, null);
        } else if (status != 10 && status != 20) {
            throw new IllegalStateException("订单 " + id + " 是「" + statusName + "」（" + status + "），供应商只能在签收前拒绝、调度前退回");
        }
        if (!suppliers.hasAccount(orgId)) {
            throw new IllegalStateException("没有「" + orgName + "（" + orgId + "）」的调度账号，拒绝 / 退回只能由它自己操作："
                    + "在 .env 的 EXTERNAL_RESCUE_SUPPLIER_ACCOUNTS 里加上，或改由坐席收回订单（retract_order）");
        }
        return new Plan(id, statusName, orgId, orgName, reject, recall, reason(reason), remark == null ? "" : remark.trim(), rejectOnly,
                OrderSimulation.str(order.get("caseBackTime")));
    }

    public Batch planMany(List<String> caseIds, boolean rejectOnly, String company, String reason, String remark) {
        if (caseIds.size() > MAX_BATCH) throw new IllegalArgumentException("一次最多 " + MAX_BATCH + " 单，收到 " + caseIds.size() + " 单");
        List<Plan> plans = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String id : caseIds) {
            try {
                plans.add(plan(id, rejectOnly, company, reason, remark));
            } catch (RuntimeException e) {
                skipped.add(id + "：" + e.getMessage());
            }
        }
        if (plans.isEmpty()) throw new IllegalStateException("没有能拒绝 / 退回的单：\n" + String.join("\n", skipped));
        return new Batch(plans, skipped);
    }

    /** 平台要求原因必选：没给用「其他」，字典里没有这一项就列出来让用户挑，不替他选 */
    private OrderClosing.Option reason(String wanted) {
        List<OrderClosing.Option> options = closing.dict(REASON_DICT, REASON_GROUP);
        if (wanted != null && !wanted.isBlank()) return OrderClosing.pick(options, wanted, 0, "拒绝 / 退回原因");
        return options.stream().filter(o -> o.label().matches("(其他|其它).*")).findFirst()
                .orElseThrow(() -> new IllegalStateException("要选一个拒绝 / 退回原因，可选：" + options.stream()
                        .map(o -> o.key() + " " + o.label()).toList()));
    }

    // ── 执行 ────────────────────────────────────────────────────

    public Map<String, Object> run(Plan plan) {
        // 确认前可能签收了 / 改派了：重新预检，和确认卡上写的不一样就不做
        Plan fresh = plan(plan.caseId(), plan.rejectOnly(), null, String.valueOf(plan.reason().key()), plan.remark());
        if (fresh.orgId() != plan.orgId()) {
            throw new IllegalStateException("这单已经从「" + plan.org() + "」转到「" + fresh.org() + "」手里，没有执行，请重新发起");
        }
        if (fresh.reject() != plan.reject() || !Objects.equals(workId(fresh), workId(plan))) {
            throw new IllegalStateException("这单的状态变了（" + plan.statusName() + " → " + fresh.statusName() + "），没有执行，请重新发起");
        }
        List<String> done = new ArrayList<>();
        String backTime = fresh.backTime();
        if (fresh.recall() != null) {
            closing.run(fresh.recall());
            done.add("已撤回技师 " + fresh.recall().techName() + "（救援任务 " + fresh.recall().workId() + "）");
            Map<String, Object> now = waitFor(fresh.caseId(), o -> OrderSimulation.statusOf(o) == 20);
            if (now == null || OrderSimulation.statusOf(now) != 20) {
                throw new IllegalStateException("技师已撤回，但订单没回到「供应商已签收」（现在：" + describe(now) + "），没有继续退回");
            }
            backTime = OrderSimulation.str(now.get("caseBackTime"));
        }
        try {
            done.add(submit(fresh, backTime));
        } catch (RuntimeException e) {
            if (fresh.recall() == null) throw e;
            throw new IllegalStateException("技师已撤回，但退回没成：" + e.getMessage());
        }
        for (String taskId : tasks.activeTaskIds(fresh.caseId(), null)) {
            try {
                tasks.stop(taskId);
                done.add("已停掉本系统的模拟任务 " + taskId);
            } catch (RuntimeException e) {
                done.add("停模拟任务 " + taskId + " 失败：" + e.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("done", done);
        return out;
    }

    public Map<String, Object> runMany(Batch batch) {
        return EachRun.run(batch.plans(), "单", Plan::brief, this::run);
    }

    /** 提交并回查；没收到平台的回答时不重发，以订单还在不在这家手里为准 */
    private String submit(Plan p, String backTime) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", p.caseId());
        body.put("handleReason", String.valueOf(p.reason().key()));
        body.put("remark", p.remark());
        body.put("dataTransMethod", 0);
        body.put("cancelType", 0);
        boolean[] noAnswer = {false};
        String label = "供应商" + p.verb();
        ApiResponse<Map<String, Object>> r = suppliers.callAsSupplier(p.orgId(), label, token -> {
            try {
                return ApiResponse.ok(post(body, token));
            } catch (ResourceAccessException | HttpServerErrorException e) {
                noAnswer[0] = true;
                throw e;
            }
        });
        if (!noAnswer[0]) {
            if (r.getCode() != 200 || r.getData() == null) throw new IllegalStateException(r.getMsg());
            Object code = r.getData().get("retCode");
            if (!ExternalRetCode.isSuccess(code)) {
                throw new IllegalStateException(label + "被平台拒绝 [" + code + "] " + r.getData().getOrDefault("retMsg", ""));
            }
        }
        log.info("[agent] {} {} 公司 {}{}", label, p.caseId(), p.orgId(), noAnswer[0] ? "（没收到回答）" : "");
        Map<String, Object> now = waitFor(p.caseId(), o -> left(o, p, backTime));
        boolean left = now != null && left(now, p, backTime);
        if (noAnswer[0] && !left) {
            throw new IllegalStateException("没收到平台的回答，回查订单" + (now == null ? "也没查到" : "还是" + describe(now))
                    + "。没有重发，过一会儿查一下这单，还没变再重新" + p.verb());
        }
        return "「" + p.org() + "」已" + p.verb() + "这单，原因：" + p.reason().label() + "；平台现在是" + describe(now)
                + (left ? "" : "，还没看到变化，过一会儿再查一下");
    }

    /** 这次退回生效了：平台记了新的退回时间，或者订单回到未派单 / 转给了别家（自动派单可能又派回同一家，所以先看时间） */
    private static boolean left(Map<String, Object> order, Plan p, String backTime) {
        Integer org = OrderSimulation.intOrNull(order.get("caseToOrgId"));
        return !OrderSimulation.str(order.get("caseBackTime")).equals(backTime) || OrderSimulation.statusOf(order) < 10 || org == null || org != p.orgId();
    }

    private static String workId(Plan p) {
        return p.recall() == null ? null : p.recall().workId();
    }

    private static String describe(Map<String, Object> order) {
        if (order == null) return "（没查到）";
        String org = OrderSimulation.str(order.get("caseToOrgName"));
        int status = OrderSimulation.statusOf(order);
        return "「" + OrderSimulation.str(order.get("caseStatusName")) + "」（" + status + "）"
                + (status < 10 || org.isEmpty() ? "" : "，在「" + org + "（" + order.get("caseToOrgId") + "）」手里");
    }

    /** 最多查 6 次，条件成立就回；一直不成立回最后查到的，一次都没查到回 null */
    private Map<String, Object> waitFor(String caseId, java.util.function.Predicate<Map<String, Object>> ok) {
        Map<String, Object> last = null;
        for (int i = 0; i < 6; i++) {
            if (i > 0) {
                try {
                    Thread.sleep(pollMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return last;
                }
            }
            try {
                last = order(caseId);
                if (ok.test(last)) return last;
            } catch (RuntimeException e) {
                log.warn("[agent] 回查订单 {} 失败：{}", caseId, e.getMessage());
            }
        }
        return last;
    }

    private Map<String, Object> order(String caseId) {
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);
        return order;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> post(Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        Map<String, Object> resp = http.exchange(baseUrl + "/api/rms/supplierBack", HttpMethod.POST,
                new HttpEntity<>(body, headers), Map.class).getBody();
        return resp == null ? Map.of() : resp;
    }
}
