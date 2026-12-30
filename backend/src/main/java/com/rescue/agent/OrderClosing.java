package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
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
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 不想跑完的单把它结束掉、把技师放出来。两种做法（语义照平台前端 v3.0）：
 * <ul>
 *   <li><b>取消救援任务</b>（{@code rescue-info.vue} 任务行的「取消任务」，{@code POST rms/taskCancel {caseId, taskId}}，坐席令牌）：
 *       任务变 40、技师撤回，订单回到「供应商已签收」(20)，之后可以重新派技师 / 重新模拟。</li>
 *   <li><b>技师空驶</b>（{@code intervene-modal.vue} 客服介入 → 空驶，{@code POST rms/jisEmptyDriver}，坐席令牌）：
 *       订单变 38 空驶，这单就结束了。</li>
 *   <li><b>收回订单</b>（{@code take-back-modal.vue} 订单详情的「收回」，{@code POST rms/retractToAgent {caseId, handleReason, remark}}，坐席令牌，
 *       原因字典 {@code AGENT_ORDER_RETRACT_REASON}）：订单从救援公司收回、<b>回到 0 未派单</b>，当前救援任务一起变 40、技师放出来。
 *       2026-11-30 实测 10 已派单 / 20 别家已签收 / 22 已调度 / <b>25 技师已到达</b> 都能收（2611302700023 / 024）——
 *       所以到达后想重来不用空驶。收回后平台约 50 秒后可能又自动派给别家。</li>
 * </ul>
 * <ul>
 *   <li><b>取消订单</b>（{@code cancel-order-modal.vue}，代理商走 {@code POST rms/agentStaffCancel {caseId, handleReason, handleSubReason,
 *       remark, dataTransMethod:0, cancelType:0}}）：订单变 40 已取消，这单就结束了。<b>要用客服账号</b>（kefugm@1000，
 *       {@link ExternalCaller#callAsCustomerService}）——坐席 admin@1000 只有「投诉取消」权限，没投诉的单回「该订单无投诉，您没有取消该订单的权限」；
 *       供应商取消 {@code rms/supplierCancel} 只能取消自己建的单；通用取消 {@code order/cancelOrder} 平台后端没有（404）。
 *       原因字典 {@code AGENT_CANCEL_REASON#0}（来源 1351 / 4944 用各自的 #1351 / #4944），原因 1~5 要选子原因
 *       （{@code GET oms/getSubDictItemList/AGENT_CANCEL_REASON/{原因}}，6 及以后回 4098 = 没有）。2026-11-30 实测 2611302700023 未派单 → 40。</li>
 * </ul>
 * <p>
 * 预览定好要动哪个任务 / 空驶原因写在确认卡上，执行前重新预检、成功后停掉本系统这单还在跑的模拟任务并回查平台状态。
 */
@Slf4j
@Component
public class OrderClosing {

    /** 测试单默认按「用户取消」空驶 */
    static final int DEFAULT_EMPTY_REASON = 1;
    /** 收回默认「其他」 */
    static final int DEFAULT_RETRACT_REASON = 99;
    static final String RETRACT_REASON_DICT = "AGENT_ORDER_RETRACT_REASON";
    /** 测试单默认按「5 重复报案 / 21 误操作」取消 */
    static final int DEFAULT_CANCEL_REASON = 5;
    static final int DEFAULT_CANCEL_SUB_REASON = 21;
    static final String CANCEL_REASON_DICT = "AGENT_CANCEL_REASON";

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final RestTemplate http;
    private final TaskService taskService;
    private final String baseUrl;
    /** 读后台账号角色（取消订单选账号）；单测里可以不给，就照用客服账号 */
    private ExternalAuthController auth;

    @Autowired(required = false)
    void setAuth(ExternalAuthController auth) {
        this.auth = auth;
    }

    @Autowired
    public OrderClosing(ExternalOrderController orders, ExternalCaller caller, RestTemplate http, TaskService taskService,
                        @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.orders = orders;
        this.caller = caller;
        this.http = http;
        this.taskService = taskService;
        this.baseUrl = baseUrl;
    }

    /** CANCEL_TASK 取消救援任务（撤回技师）；EMPTY 技师空驶；RETRACT 收回订单（回到未派单）；CANCEL_ORDER 整单取消（客服账号） */
    public enum Kind { CANCEL_TASK, EMPTY, RETRACT, CANCEL_ORDER }

    public record Option(int key, String label) {
    }

    /** 这单当前有效的救援任务 */
    record RescueTask(String workId, String techName, int taskStatus) {
    }

    /** workId / techName 在收回 / 取消一张还没派技师的单时为 null；fromOrg 只有收回时用；subReason 只有取消订单时用（可为 null） */
    public record Plan(Kind kind, String caseId, String statusName, String workId, String techName, Option reason,
                       String remark, List<String> localTasks, String fromOrg, Option subReason,
                       PlatformAccounts.Pick cs) {

        public Plan(Kind kind, String caseId, String statusName, String workId, String techName, Option reason,
                    String remark, List<String> localTasks, String fromOrg, Option subReason) {
            this(kind, caseId, statusName, workId, techName, reason, remark, localTasks, fromOrg, subReason, null);
        }

        public Plan(Kind kind, String caseId, String statusName, String workId, String techName, Option reason,
                    String remark, List<String> localTasks, String fromOrg) {
            this(kind, caseId, statusName, workId, techName, reason, remark, localTasks, fromOrg, null);
        }

        public Plan(Kind kind, String caseId, String statusName, String workId, String techName, Option reason,
                    String remark, List<String> localTasks) {
            this(kind, caseId, statusName, workId, techName, reason, remark, localTasks, null, null);
        }

        public String title() {
            return (switch (kind) {
                case CANCEL_TASK -> "取消救援任务 ";
                case EMPTY -> "技师空驶 ";
                case RETRACT -> "收回订单 ";
                case CANCEL_ORDER -> "取消订单 ";
            }) + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（平台：" + statusName + "）");
            if (kind == Kind.CANCEL_ORDER) {
                lines.add("· 用 " + (cs == null || cs.unchecked() && cs.note() == null ? "客服账号" : "账号 " + cs.loginName())
                        + " 在平台上整单取消，订单变成「已取消」，这单就结束了，不能再派单 / 模拟");
                if (cs != null && cs.note() != null) lines.add("· 换账号：" + cs.note());
                lines.add(workId == null ? "· 还没派技师" : "· 当前救援任务 " + workId + "（技师 " + techName + "）随订单一起结束，技师放出来");
                lines.add("· 取消原因：" + reason.label() + (subReason == null ? "" : " / " + subReason.label()) + "；备注：" + remark);
                lines.add("· 只想重来（订单回到未派单）用收回订单，不用取消");
            } else if (kind == Kind.RETRACT) {
                lines.add("· 把订单从「" + fromOrg + "」收回，订单回到「未派单」，之后可以重新派单 / 重新模拟");
                lines.add(workId == null ? "· 还没派技师" : "· 当前救援任务 " + workId + "（技师 " + techName + "）会一起取消，技师放出来");
                lines.add("· 收回原因：" + reason.label() + "；备注：" + remark);
                lines.add("· 平台约 50 秒后可能又把它自动派给别家；要接着跑直接说「模拟这单」，会先改派回来");
            } else if (kind == Kind.CANCEL_TASK) {
                lines.add("· 取消救援任务 " + workId + "，把技师 " + techName + " 撤回；订单本身不取消，回到「供应商已签收」，"
                        + "之后可以重新派技师 / 重新模拟");
            } else {
                lines.add("· 客服介入，标记技师 " + techName + " 空驶（救援任务 " + workId + "），空驶原因：" + reason.label()
                        + "；订单变成「空驶」就结束了");
                lines.add("· 备注：" + remark);
            }
            if (!localTasks.isEmpty()) lines.add("· 同时停掉本系统这单还在跑的模拟任务：" + String.join("、", localTasks));
            lines.add("· 平台上改了就回不去");
            return String.join("\n", lines);
        }
    }

    // ── 预览 ────────────────────────────────────────────────────

    public Plan plan(Kind kind, String caseId, String reason, String remark) {
        return plan(kind, caseId, reason, remark, null);
    }

    /** subReason 只有 CANCEL_ORDER 用：取消原因的子类型（编号或名称），不给用默认 */
    public Plan plan(Kind kind, String caseId, String reason, String remark, String subReason) {
        String id = caseId == null ? "" : caseId.trim();
        if (!id.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + caseId);
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(id), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + id);
        return planOf(kind, id, order, reason, remark, subReason);
    }

    private Plan planOf(Kind kind, String id, Map<String, Object> order, String reason, String remark, String subReason) {
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，没什么可撤的");
        }
        RescueTask task = currentTask(id);
        if (kind == Kind.CANCEL_ORDER) {
            Integer from = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
            String dictType = CANCEL_REASON_DICT + "#" + (from != null && (from == 1351 || from == 4944) ? from : 0);
            Option why = pick(dict(dictType), reason, DEFAULT_CANCEL_REASON, "取消原因");
            List<Option> subs = subDict(CANCEL_REASON_DICT, why.key());
            Option sub = subs.isEmpty() ? null : pick(subs, subReason,
                    why.key() == DEFAULT_CANCEL_REASON ? DEFAULT_CANCEL_SUB_REASON : subs.get(0).key(), "「" + why.label() + "」的子原因");
            String note = remark == null || remark.isBlank() ? "【AI助手】测试单取消" : remark.trim();
            // 坐席取消（agentStaffCancel）要坐席角色：客服账号没有就换管理员账号，都没有就拒
            PlatformAccounts.Pick cs = PlatformAccounts.pickCs(auth, PlatformAccounts.zuoxi("取消订单"));
            return new Plan(kind, id, statusName, task == null ? null : task.workId(), task == null ? null : task.techName(),
                    why, note, taskService.activeTaskIds(id, null), null, sub, cs);
        }
        if (kind == Kind.RETRACT) {
            if (status < 10) throw new IllegalStateException("订单 " + id + " 还是「" + statusName + "」，没派给任何救援公司，不用收回");
            String from = OrderSimulation.str(order.get("caseToOrgName")) + "（" + order.get("caseToOrgId") + "）";
            Option why = pick(dict(RETRACT_REASON_DICT), reason, DEFAULT_RETRACT_REASON, "收回原因");
            String note = remark == null || remark.isBlank() ? "【AI助手】测试单收回" : remark.trim();
            return new Plan(kind, id, statusName, task == null ? null : task.workId(), task == null ? null : task.techName(),
                    why, note, taskService.activeTaskIds(id, null), from);
        }
        if (task == null) {
            throw new IllegalStateException("订单 " + id + "（" + statusName + "）没有进行中的救援任务，还没派技师；"
                    + (status >= 10 ? "要把订单从救援公司收回（回到未派单）用 retract_order；" : "")
                    + "要让这单就此结束用 cancel_order（整单取消）");
        }
        // 救援任务状态（2026-11-30 实测）：22 已调度 / 30 已签收 / 32 已到达；到达后平台不让取消任务
        // （回「[已到达->已取消：错误的操作流程]」），只能空驶
        if (kind == Kind.CANCEL_TASK && task.taskStatus() >= 32) {
            throw new IllegalStateException("技师 " + task.techName() + " 已经到达（任务状态 " + task.taskStatus()
                    + "），平台不让再撤回任务；要结束这单用空驶（empty_run），要重来用收回订单（retract_order，订单回到未派单）");
        }
        Option why = null;
        String note = null;
        if (kind == Kind.EMPTY) {
            why = pick(dict("EMPTY_DRIVER_REASON"), reason, DEFAULT_EMPTY_REASON, "空驶原因");
            note = remark == null || remark.isBlank() ? "【AI助手】测试单空驶" : remark.trim();
        }
        return new Plan(kind, id, statusName, task.workId(), task.techName(), why, note, taskService.activeTaskIds(id, null));
    }

    /** 编号或名称（包含即可）；没给用默认；对不上列出可选项 */
    static Option pick(List<Option> options, String wanted, int fallback, String what) {
        if (options.isEmpty()) throw new IllegalStateException("平台没有返回" + what + "字典");
        if (wanted == null || wanted.isBlank()) {
            return options.stream().filter(o -> o.key() == fallback).findFirst().orElse(options.get(0));
        }
        String w = wanted.trim();
        for (Option o : options) if (String.valueOf(o.key()).equals(w) || o.label().equals(w)) return o;
        List<Option> hits = options.stream().filter(o -> o.label().contains(w) || w.contains(o.label())).toList();
        if (hits.size() == 1) return hits.get(0);
        throw new IllegalArgumentException("没有这个" + what + "「" + wanted + "」，可选：" + options.stream()
                .map(o -> o.key() + " " + o.label()).toList());
    }

    // ── 执行 ────────────────────────────────────────────────────

    public Map<String, Object> run(Plan plan) {
        // 确认前状态可能变了（跑完了 / 别人处理过了）：重新预检一遍，但用确认卡上定下的原因
        Plan fresh = plan(plan.kind(), plan.caseId(), plan.reason() == null ? null : String.valueOf(plan.reason().key()), plan.remark(),
                plan.subReason() == null ? null : String.valueOf(plan.subReason().key()));
        // 收回 / 取消订单连同任务一起结束，任务变没变都无所谓
        if (fresh.kind() != Kind.RETRACT && fresh.kind() != Kind.CANCEL_ORDER && !fresh.workId().equals(plan.workId())) {
            throw new IllegalStateException("这单的救援任务变了（" + plan.workId() + " → " + fresh.workId() + "），请重新发起");
        }
        return execute(fresh);
    }

    /** 不出确认卡、直接整单取消（页面上整批确认过了）；{@code order} 是刚从平台查到的订单。返回做了什么，最后一条是平台现在的状态 */
    public List<?> cancelNow(String caseId, Map<String, Object> order, String remark) {
        return (List<?>) execute(planOf(Kind.CANCEL_ORDER, caseId, order, null, remark, null)).get("done");
    }

    private Map<String, Object> execute(Plan fresh) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", fresh.caseId());
        String path;
        boolean asCs = false;
        if (fresh.kind() == Kind.CANCEL_ORDER) {
            path = "/api/rms/agentStaffCancel";
            asCs = true;
            body.put("handleReason", fresh.reason().key());
            if (fresh.subReason() != null) body.put("handleSubReason", fresh.subReason().key());
            body.put("remark", fresh.remark());
            body.put("dataTransMethod", 0);
            body.put("cancelType", 0);
        } else if (fresh.kind() == Kind.RETRACT) {
            path = "/api/rms/retractToAgent";
            body.put("handleReason", fresh.reason().key());
            body.put("remark", fresh.remark());
        } else if (fresh.kind() == Kind.CANCEL_TASK) {
            body.put("taskId", fresh.workId());
            path = "/api/rms/taskCancel";
        } else {
            body.put("taskId", fresh.workId());
            path = "/api/rms/jisEmptyDriver";
            body.put("dataTransMethod", 0);
            body.put("jsStatue", "jisEmptyDriver");
            body.put("handleReason", String.valueOf(fresh.reason().key()));
            body.put("remark", fresh.remark());
        }
        String label = switch (fresh.kind()) {
            case CANCEL_TASK -> "取消救援任务";
            case EMPTY -> "技师空驶";
            case RETRACT -> "收回订单";
            case CANCEL_ORDER -> "取消订单";
        };
        postChecked(path, body, label, asCs ? (fresh.cs() == null ? ExternalAuthController.Account.CS : fresh.cs().account()) : null);
        log.info("[agent] {} {} 任务 {}", label, fresh.caseId(), fresh.workId());

        List<String> done = new ArrayList<>();
        if (fresh.kind() == Kind.CANCEL_ORDER) {
            done.add("平台已取消订单（客服账号），原因：" + fresh.reason().label()
                    + (fresh.subReason() == null ? "" : " / " + fresh.subReason().label())
                    + (fresh.workId() == null ? "" : "；救援任务 " + fresh.workId() + "（技师 " + fresh.techName() + "）随订单结束"));
        } else if (fresh.kind() == Kind.RETRACT) {
            done.add("平台已把订单从「" + fresh.fromOrg() + "」收回，原因：" + fresh.reason().label()
                    + (fresh.workId() == null ? "" : "；救援任务 " + fresh.workId() + "（技师 " + fresh.techName() + "）已一起取消"));
        } else {
            done.add("平台已" + label + "（任务 " + fresh.workId() + "，技师 " + fresh.techName() + "）"
                    + (fresh.reason() == null ? "" : "，原因：" + fresh.reason().label()));
        }
        for (String taskId : taskService.activeTaskIds(fresh.caseId(), null)) {
            try {
                taskService.stop(taskId);
                done.add("已停掉本系统的模拟任务 " + taskId);
            } catch (RuntimeException e) {
                done.add("停模拟任务 " + taskId + " 失败：" + e.getMessage());
            }
        }
        try {
            Map<String, Object> after = OrderSimulation.unwrap(orders.queryOrder(fresh.caseId()), "查订单");
            if (after != null) done.add("平台现在是「" + OrderSimulation.str(after.get("caseStatusName")) + "」（" + after.get("caseStatus") + "）");
        } catch (RuntimeException e) {
            done.add("回查订单状态失败：" + e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("done", done);
        return out;
    }

    /**
     * 模拟前顺手收回（别家已签收 / 已调度的单，{@link OrderSimulation} 用）：原因「其他」，不重新预检、不停本地任务
     * （调用方的预检已经确认这单没有本地活跃任务）。
     */
    public void retractForReassign(String caseId, String fromOrg) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", caseId);
        body.put("handleReason", DEFAULT_RETRACT_REASON);
        body.put("remark", "【AI助手】从「" + fromOrg + "」收回，改派后模拟");
        postChecked("/api/rms/retractToAgent", body, "收回订单", null);
        log.info("[agent] 模拟前收回 {}（原属 {}）", caseId, fromOrg);
    }

    // ── 平台调用 ────────────────────────────────────────────────

    /** {@code csAccount} 非空 = 用这个后台账号（取消订单），null = 坐席令牌 */
    private void postChecked(String path, Object body, String label, ExternalAuthController.Account csAccount) {
        Map<String, Object> resp = csAccount != null ? postAsCs(csAccount, path, body, label) : post(path, body, label);
        Object retCode = resp.get("retCode");
        if (retCode != null && !ExternalRetCode.isSuccess(retCode)) {
            throw new IllegalStateException(label + "被平台拒绝 [" + retCode + "] " + resp.getOrDefault("retMsg", ""));
        }
    }

    List<Option> dict(String dictType) {
        return dict(dictType, null);
    }

    /** group：字典里的分组（平台的 itemGroup），null = 不分组 */
    List<Option> dict(String dictType, String group) {
        Map<String, Object> resp = post("/api/oms/getDictItemList",
                group == null ? Map.of("dictType", dictType) : Map.of("dictType", dictType, "itemGroup", group), "查字典 " + dictType);
        return options(resp.get("list"));
    }

    private static List<Option> options(Object list) {
        List<Option> out = new ArrayList<>();
        if (list instanceof List<?> l) {
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> m) || m.get("key") == null) continue;
                try {
                    out.add(new Option(Integer.parseInt(String.valueOf(m.get("key")).trim()), String.valueOf(m.get("label"))));
                } catch (NumberFormatException ignored) {
                    // 非数字 key 的项平台表单也不会提交
                }
            }
        }
        return out;
    }

    /** 子字典（取消原因的子类型）：{@code GET oms/getSubDictItemList/{dict}/{key}}，4098 / 查不到 = 没有子类型 */
    List<Option> subDict(String dictType, int key) {
        ApiResponse<Map<String, Object>> r = caller.call("查子字典 " + dictType + "/" + key,
                token -> ApiResponse.ok(exchange(HttpMethod.GET, baseUrl + "/api/oms/getSubDictItemList/" + dictType + "/" + key, null, token)));
        if (r.getCode() != 200 || r.getData() == null) throw new IllegalStateException(r.getMsg());
        Object list = r.getData().get("list");
        if (list == null && r.getData().get("data") instanceof Map<?, ?> d) list = d.get("list");
        return options(list);
    }

    /** 这单当前有效的救援任务：代理回 {retCode, list:[{taskId, taskStatus, dispatchJisName…}]}；任务 40 / 44 视为已取消 / 已结束 */
    RescueTask currentTask(String caseId) {
        Object data = orders.queryRescueTaskListByCaseId(caseId).getData();
        Object list = data instanceof Map<?, ?> m ? m.get("list") : data;
        if (!(list instanceof List<?> l)) return null;
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> t)) continue;
            Object w = t.get("taskId") != null ? t.get("taskId") : t.get("rescueTaskId");
            Integer st = OrderSimulation.intOrNull(t.get("taskStatus"));
            if (w == null || String.valueOf(w).isBlank() || (st != null && (st == 40 || st == 44))) continue;
            return new RescueTask(String.valueOf(w), OrderSimulation.str(t.get("dispatchJisName")), st == null ? 0 : st);
        }
        return null;
    }

    private Map<String, Object> postAsCs(ExternalAuthController.Account account, String path, Object body, String label) {
        ApiResponse<Map<String, Object>> r = PlatformAccounts.call(caller, account, label + "失败",
                token -> ApiResponse.ok(exchange(HttpMethod.POST, baseUrl + path, body, token)));
        if (r.getCode() != 200 || r.getData() == null) throw new IllegalStateException(r.getMsg());
        return r.getData();
    }

    private Map<String, Object> post(String path, Object body, String label) {
        ApiResponse<Map<String, Object>> r = caller.call(label + "失败",
                token -> ApiResponse.ok(exchange(HttpMethod.POST, baseUrl + path, body, token)));
        if (r.getCode() != 200 || r.getData() == null) throw new IllegalStateException(r.getMsg());
        return r.getData();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> exchange(HttpMethod method, String url, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        Map<String, Object> resp = http.exchange(url, method, new HttpEntity<>(body, headers), Map.class).getBody();
        return resp == null ? Map.of() : resp;
    }
}
