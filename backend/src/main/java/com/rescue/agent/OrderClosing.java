package com.rescue.agent;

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
 * </ul>
 * <b>整单取消做不了</b>（2026-11-30 实测）：代理商取消 {@code rms/agentStaffCancel} 回「该订单无投诉，您没有取消该订单的权限」，
 * 供应商取消 {@code rms/supplierCancel}（救援公司账号）回「你无权取消该订单，请联系迪迪客服」——平台只让供应商取消它自己建的单。
 * <p>
 * 预览定好要动哪个任务 / 空驶原因写在确认卡上，执行前重新预检、成功后停掉本系统这单还在跑的模拟任务并回查平台状态。
 */
@Slf4j
@Component
public class OrderClosing {

    /** 测试单默认按「用户取消」空驶 */
    static final int DEFAULT_EMPTY_REASON = 1;

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final RestTemplate http;
    private final TaskService taskService;
    private final String baseUrl;

    @Autowired
    public OrderClosing(ExternalOrderController orders, ExternalCaller caller, RestTemplate http, TaskService taskService,
                        @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.orders = orders;
        this.caller = caller;
        this.http = http;
        this.taskService = taskService;
        this.baseUrl = baseUrl;
    }

    /** CANCEL_TASK 取消救援任务（撤回技师）；EMPTY 技师空驶 */
    public enum Kind { CANCEL_TASK, EMPTY }

    public record Option(int key, String label) {
    }

    /** 这单当前有效的救援任务 */
    record RescueTask(String workId, String techName, int taskStatus) {
    }

    public record Plan(Kind kind, String caseId, String statusName, String workId, String techName, Option reason,
                       String remark, List<String> localTasks) {

        public String title() {
            return (kind == Kind.CANCEL_TASK ? "取消救援任务 " : "技师空驶 ") + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（平台：" + statusName + "）");
            if (kind == Kind.CANCEL_TASK) {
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
        String id = caseId == null ? "" : caseId.trim();
        if (!id.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + caseId);
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(id), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，没什么可撤的");
        }
        RescueTask task = currentTask(id);
        if (task == null) {
            throw new IllegalStateException("订单 " + id + "（" + statusName + "）没有进行中的救援任务，还没派技师；"
                    + "整单取消平台不让我们的账号做（代理商要有投诉、供应商只能取消自己建的单），要取消请联系迪迪客服");
        }
        // 救援任务状态（2026-11-30 实测）：22 已调度 / 30 已签收 / 32 已到达；到达后平台不让取消任务
        // （回「[已到达->已取消：错误的操作流程]」），只能空驶
        if (kind == Kind.CANCEL_TASK && task.taskStatus() >= 32) {
            throw new IllegalStateException("技师 " + task.techName() + " 已经到达（任务状态 " + task.taskStatus()
                    + "），平台不让再撤回任务；要结束这单用空驶（empty_run）");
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
        Plan fresh = plan(plan.kind(), plan.caseId(), plan.reason() == null ? null : String.valueOf(plan.reason().key()), plan.remark());
        if (!fresh.workId().equals(plan.workId())) {
            throw new IllegalStateException("这单的救援任务变了（" + plan.workId() + " → " + fresh.workId() + "），请重新发起");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", fresh.caseId());
        body.put("taskId", fresh.workId());
        String path;
        if (fresh.kind() == Kind.CANCEL_TASK) {
            path = "/api/rms/taskCancel";
        } else {
            path = "/api/rms/jisEmptyDriver";
            body.put("dataTransMethod", 0);
            body.put("jsStatue", "jisEmptyDriver");
            body.put("handleReason", String.valueOf(fresh.reason().key()));
            body.put("remark", fresh.remark());
        }
        String label = fresh.kind() == Kind.CANCEL_TASK ? "取消救援任务" : "技师空驶";
        Map<String, Object> resp = post(path, body, label);
        Object retCode = resp.get("retCode");
        if (retCode != null && !ExternalRetCode.isSuccess(retCode)) {
            throw new IllegalStateException(label + "被平台拒绝 [" + retCode + "] " + resp.getOrDefault("retMsg", ""));
        }
        log.info("[agent] {} {} 任务 {} → {}", label, fresh.caseId(), fresh.workId(), resp.get("retMsg"));

        List<String> done = new ArrayList<>();
        done.add("平台已" + label + "（任务 " + fresh.workId() + "，技师 " + fresh.techName() + "）"
                + (fresh.reason() == null ? "" : "，原因：" + fresh.reason().label()));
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

    // ── 平台调用 ────────────────────────────────────────────────

    List<Option> dict(String dictType) {
        Map<String, Object> resp = post("/api/oms/getDictItemList", Map.of("dictType", dictType), "查字典 " + dictType);
        List<Option> out = new ArrayList<>();
        if (resp.get("list") instanceof List<?> l) {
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
