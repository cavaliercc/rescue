package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.service.TaskService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 续跑：本系统模拟停在中途的单（停止点 signed / arrived / started，或中途某个 jis* 失败）接着往下走。
 * <p>
 * 不新建任务，而是让<b>同一个模拟任务</b>继续（{@link TaskService#continueFlow}）：剩下的路线照常上报、步骤照常按进度触发、
 * 照片照常分步传，进度卡还是那个 taskId。签收人必须是派单技师，所以只认本系统 hu / chen 跑出来的任务；
 * 技师 token 在执行时现登录取最新的（同一设备再登录会挤掉旧 token，停下的这段时间里可能已经被挤了）。
 */
@Component
public class OrderResume {

    private static final String[] STEP_NAME = {"未签收", "已签收", "已到达", "开始救援", "已完成"};
    private static final String[] NEXT_NAME = {"签收", "签收", "到达", "开始", "完成"};

    private final ExternalOrderController orders;
    private final TaskService taskService;
    private final OrderSimulation sim;

    public OrderResume(ExternalOrderController orders, TaskService taskService, OrderSimulation sim) {
        this.orders = orders;
        this.taskService = taskService;
        this.sim = sim;
    }

    public record Plan(String caseId, String statusName, TaskService.FlowSnapshot snap, String techKey, String techName,
                       String stopAfter, int targetStep, boolean autoDuty) {

        public String title() {
            return "续跑订单 " + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（平台：" + statusName + "）上次模拟 " + snap.taskId() + " 停在「"
                    + STEP_NAME[snap.step()] + "」，技师 " + techName);
            List<String> steps = new ArrayList<>();
            for (int i = snap.step() + 1; i <= targetStep; i++) steps.add(NEXT_NAME[i]);
            lines.add("· 接着走：" + String.join(" → ", steps)
                    + (targetStep < 4 ? "，走到「" + STEP_NAME[targetStep] + "」再停" : "，走完全程")
                    + (snap.uploadPhotos() ? "，过程中照常传照片" : ""));
            int left = Math.max(0, snap.total() - snap.reported());
            lines.add(left > 0
                    ? "· 剩余 " + left + " 个上报点接着报（每 " + snap.intervalSeconds() + " 秒一次），步骤按原来的进度点触发"
                    : "· 路线已经跑完，每 " + snap.intervalSeconds() + " 秒推一步");
            lines.add(OrderSimulation.TECHS.contains(techKey)
                    ? "· 同一个模拟任务接着跑，技师用 " + techName + " 自己的 App 账号（执行时重新登录）"
                    : "· 同一个模拟任务接着跑，" + techName + " 没有 App 账号，技师步骤由客服账号代点");
            if (autoDuty) lines.add("⚠ " + OrderSimulation.AUTO_DUTY_NOTE);
            if (targetStep < 4) lines.add("⚠ 停下后 " + techName + " 在平台上仍挂着这单，完成或取消前接不了别的单");
            return String.join("\n", lines);
        }
    }

    public Plan plan(String caseId, String stopAfter) {
        String id = caseId == null ? "" : caseId.trim();
        if (!id.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + caseId);
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(id), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + id + " 在平台上已是「" + statusName + "」，没什么可续的");
        }

        TaskService.FlowSnapshot snap = taskService.latestFlow(id);
        if (snap == null) {
            throw new IllegalStateException("本系统没有订单 " + id + " 的模拟记录，续跑不了；还没开始模拟的单用 simulate_order");
        }
        if ("running".equals(snap.state()) || "paused".equals(snap.state())) {
            throw new IllegalStateException("订单 " + id + " 的模拟 " + snap.taskId() + " 还在" + ("paused".equals(snap.state()) ? "暂停中，用 task_control 继续" : "跑") + "，不用续跑");
        }
        if ("H5".equalsIgnoreCase(snap.channel())) throw new IllegalStateException("H5 通道的模拟不支持续跑");
        if (!snap.autoFlow() || snap.workId() == null || snap.workId().isBlank()) {
            throw new IllegalStateException("上次模拟 " + snap.taskId() + " 没开自动技师流程（多半是没取到救援任务号），续跑不了");
        }
        if (snap.completed()) throw new IllegalStateException("上次模拟 " + snap.taskId() + " 已经走到完成了");

        String techKey = null, techName = snap.jisName();
        for (String key : OrderSimulation.TECHS) {
            OrderSimulation.Tech t;
            try {
                t = sim.techOf(key);
            } catch (RuntimeException e) {
                continue; // 别家 App 技师登录不了，不影响认别人
            }
            if (t != null && t.jisId().equals(snap.jisId())) {
                techKey = key;
                techName = t.name();
            }
        }
        if (techKey == null) {
            // 没有 App 账号的技师：上次就是客服代点的，这次照旧
            if (snap.jisId() == null || snap.jisId().isBlank()) {
                throw new IllegalStateException("上次模拟 " + snap.taskId() + " 没记下技师编号，续跑不了");
            }
            techKey = snap.jisId();
        }
        List<String> busy = new ArrayList<>(taskService.activeTaskIds(null, snap.jisId()));
        busy.remove(snap.taskId());
        if (!busy.isEmpty()) {
            throw new IllegalStateException(techName + " 正在跑 " + busy.get(0) + "，等它跑完再续跑这单");
        }

        String stop = OrderSimulation.normalizeStop(stopAfter);
        if ("dispatched".equals(stop)) throw new IllegalArgumentException("续跑的停止点只能是 signed / arrived / started / completed");
        int target = stop == null ? 4 : switch (stop) { case "signed" -> 1; case "arrived" -> 2; default -> 3; };
        if (target <= snap.step()) {
            throw new IllegalArgumentException("这单已经走到「" + STEP_NAME[snap.step()] + "」，停止点要在它之后");
        }
        return new Plan(id, statusName, snap, techKey, techName, stop, target,
                OrderSimulation.TECHS.contains(techKey) && taskService.isAutoOnDuty());
    }

    public Map<String, Object> run(Plan plan) {
        // 重新预检：停下到确认之间状态可能变了（别人在页面上点了、技师接了别的单）
        Plan fresh = plan(plan.caseId(), plan.stopAfter());
        String token = null;
        String name = fresh.techName();
        if (OrderSimulation.TECHS.contains(fresh.techKey())) {
            OrderSimulation.Tech tech = sim.login(fresh.techKey());
            if (!tech.jisId().equals(fresh.snap().jisId())) throw new IllegalStateException("技师账号 acctId 变了，请重试");
            token = tech.token();
            name = tech.name();
        }
        TaskService.TaskStatus st = taskService.continueFlow(fresh.snap().taskId(), fresh.stopAfter(), token);

        int left = Math.max(0, fresh.snap().total() - fresh.snap().reported());
        int ticks = Math.max(left, fresh.targetStep() - fresh.snap().step());
        int minutes = (int) Math.ceil(ticks * (double) fresh.snap().intervalSeconds() / 60);
        List<String> done = new ArrayList<>();
        done.add("已续跑模拟任务 " + st.getTaskId() + "（" + name + (token == null ? "，客服代点" : "") + "），从「" + STEP_NAME[fresh.snap().step()] + "」接着走到「"
                + STEP_NAME[fresh.targetStep()] + "」");
        done.add("续跑刚开始，现在还在跑，约 " + Math.max(1, minutes) + " 分钟后走到「" + STEP_NAME[fresh.targetStep()]
                + "」（进度看进度卡或 task_status）");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskId", st.getTaskId());
        out.put("estimatedMinutes", Math.max(1, minutes));
        out.put("done", done);
        return out;
    }
}
