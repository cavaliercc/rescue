package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.service.H5RescueApiService;
import com.rescue.service.TaskService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static com.rescue.agent.OrderSimulation.intOrNull;
import static com.rescue.agent.OrderSimulation.str;

/**
 * AI助手的 H5 通道模拟（页面版是 TaskH5View，契约见 docs/dev/task-simulation.md「H5 模拟」）。技师端全走技师 H5 接口，
 * 签收要真实短信验证码，所以分两步：
 * <ol>
 *   <li>{@link #planPrepare} / {@link #runPrepare}（h5_prepare）：没派单先派给救援机构 → 改派成线下技师（executeFlag=3）
 *       → 生成 H5 链接拿 h5Id → 取救援任务号 → 给技师手机发验证码。结果（h5Id / sno …）留在内存里等第二步，30 分钟有效。</li>
 *   <li>{@link #planStart} / {@link #runStart}（h5_start）：用户把收到的验证码给回来 → 规划路线 → TaskService 走 H5 通道启动
 *       （启动时 校验验证码 → 绑设备号 → jisSign），之后 GPS + 到达 / 开始 / 完成自动走。签收没成（验证码错 / 过期）就停掉任务报错。</li>
 * </ol>
 * H5 任务不支持续跑（TaskService.continueFlow 拒 H5），停在中途后只能在 H5 页面手动点或重新准备。
 * 订单检查、派单 / 收回、取救援任务、启动和签收检查都用 {@link OrderSimulation} 的同一套。
 */
@Slf4j
@Component
public class OrderH5 {

    static final String DEFAULT_PHONE = "18912979138";
    static final String DEFAULT_NAME = "H5测试技师";
    static final Duration SESSION_TTL = Duration.ofMinutes(30);

    private final ExternalAuthController auth;
    private final H5RescueApiService h5Api;
    private final OrderSimulation simulation;
    private final int defaultRescueOrgId;

    /** caseId → 第一步准备好的 H5 会话 */
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    @Autowired
    public OrderH5(ExternalAuthController auth, H5RescueApiService h5Api, OrderSimulation simulation,
                   @Value("${agent.simulate.rescue-org-id:1057}") int defaultRescueOrgId) {
        this.auth = auth;
        this.h5Api = h5Api;
        this.simulation = simulation;
        this.defaultRescueOrgId = defaultRescueOrgId;
    }

    public record Session(String caseId, String h5Id, String workId, String sno, String phone, String jisName,
                          int rescueOrgId, Instant createdAt) {
        boolean fresh() {
            return Duration.between(createdAt, Instant.now()).compareTo(SESSION_TTL) < 0;
        }
    }

    static String mask(String phone) {
        return phone != null && phone.length() == 11 ? phone.substring(0, 3) + "****" + phone.substring(7) : String.valueOf(phone);
    }

    Session session(String caseId) {
        Session s = sessions.get(caseId);
        return s != null && s.fresh() ? s : null;
    }

    // ── 第一步：准备 + 发验证码 ─────────────────────────────────

    /** {@code resendOnly}：30 分钟内准备过，只重发验证码（不再派单 / 生成链接） */
    public record PreparePlan(String caseId, Map<String, Object> order, int rescueOrgId, boolean needAssign,
                              String existingTaskId, String phone, String jisName, boolean resendOnly) {
        public String title() {
            return (resendOnly ? "重发 H5 验证码 " : "H5 模拟准备 ") + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + str(order.get("caseStatusName")) + "，" + str(order.get("rescueCategoryName")) + "）");
            if (resendOnly) {
                lines.add("· 30 分钟内已准备过，只给 " + mask(phone) + " 重发短信验证码");
            } else {
                if (needAssign) lines.add(OrderSimulation.assignNote(order, rescueOrgId));
                lines.add("· " + (existingTaskId == null ? "首调" : "改调") + "成线下技师「" + jisName + "」" + mask(phone)
                        + "（H5 执行方式 executeFlag=3）");
                lines.add("· 生成技师 H5 链接");
                lines.add("· 给 " + mask(phone) + " 发短信验证码");
            }
            lines.add("· 收到验证码后告诉我（如「验证码 123456」），我再启动 H5 模拟");
            return String.join("\n", lines);
        }
    }

    public PreparePlan planPrepare(String caseId, String phone, String jisName, Integer rescueOrgId) {
        String p = phone == null || phone.isBlank() ? DEFAULT_PHONE : phone.trim();
        if (!p.matches("1\\d{10}")) throw new IllegalArgumentException("技师手机号要是 11 位手机号（能收短信的），收到「" + phone + "」");
        String name = jisName == null || jisName.isBlank() ? DEFAULT_NAME : jisName.trim();
        Map<String, Object> order = simulation.startable(caseId).order();
        Session s = session(caseId);
        if (s != null && s.phone().equals(p)) {
            return new PreparePlan(caseId, order, s.rescueOrgId(), false, null, p, s.jisName(), true);
        }
        int org = rescueOrgId != null ? rescueOrgId : defaultRescueOrgId;
        boolean needAssign = OrderSimulation.needAssign(order, org);
        if (OrderSimulation.retractFirst(order, needAssign)) simulation.requireRetract(caseId, order, org);
        Map<String, Object> task = needAssign ? null : simulation.firstRescueTask(caseId);
        String taskId = task == null ? null : OrderSimulation.workIdOf(task);
        return new PreparePlan(caseId, order, org, needAssign, taskId == null || taskId.isBlank() ? null : taskId, p, name, false);
    }

    public Map<String, Object> runPrepare(PreparePlan plan) {
        List<String> done = new ArrayList<>();
        Session session;
        if (plan.resendOnly()) {
            Session old = session(plan.caseId());
            if (old == null) throw new IllegalStateException("H5 准备已过期，重新准备一次");
            String sno = h5Api.sendVerifyCode(plan.phone());
            session = new Session(old.caseId(), old.h5Id(), old.workId(), sno, old.phone(), old.jisName(), old.rescueOrgId(), Instant.now());
            done.add("已给 " + mask(plan.phone()) + " 重发验证码");
        } else {
            String caseId = plan.caseId();
            Map<String, Object> order = plan.order();
            if (plan.needAssign()) simulation.assign(caseId, order, plan.rescueOrgId(), auth.getCachedToken(), done);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("caseId", caseId);
            body.put("estArrDur", 20);
            body.put("carOwnerObjection", 0);
            body.put("dragFloorNum", 0);
            body.put("wheelGroupNum", null);
            body.put("dispatchJisName", plan.jisName());
            body.put("dispatchJisPhone", plan.phone());
            body.put("dispatchVehNo", "");
            // 平台用它覆盖订单的救援项目，必须是订单自己的
            body.put("realRescueCategory", str(order.get("rescueCategory")));
            body.put("projectUnit", "");
            body.put("executeFlag", "3");
            if (plan.existingTaskId() != null) body.put("taskId", plan.existingTaskId());
            h5Api.offlineDispatch(body, plan.existingTaskId() != null, null);
            done.add((plan.existingTaskId() == null ? "已首调" : "已改调") + "成线下技师「" + plan.jisName() + "」（H5 执行方式）");

            Integer rescueType = intOrNull(order.get("rescueType"));
            Integer fromOrg = intOrNull(order.get("caseFromOrgId"));
            String h5Id = h5Api.genH5Link(rescueType == null ? 1 : rescueType, caseId, fromOrg == null ? 0 : fromOrg,
                    plan.rescueOrgId(), null);
            done.add("已生成技师 H5 链接：https://sos.jsecode.com/jisH5/?id=" + h5Id);

            // 派线下后平台才生成救援任务，稍等再取（传照片要用）
            String workId = plan.existingTaskId();
            if (workId == null) {
                Map<String, Object> t = simulation.awaitRescueTask(caseId);
                workId = t == null ? "" : OrderSimulation.workIdOf(t);
            }
            if (workId.isBlank()) done.add("⚠ 没取到救援任务号，过程中不会传照片");

            String sno = h5Api.sendVerifyCode(plan.phone());
            done.add("已给 " + mask(plan.phone()) + " 发验证码");
            session = new Session(caseId, h5Id, workId, sno, plan.phone(), plan.jisName(), plan.rescueOrgId(), Instant.now());
        }
        sessions.put(plan.caseId(), session);
        log.info("[agent] H5 准备 {} h5Id={} workId={}", plan.caseId(), session.h5Id(), session.workId());
        done.add("收到验证码后告诉我（如「验证码 123456」），我再启动 H5 模拟；30 分钟内有效");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("h5Id", session.h5Id());
        out.put("workId", session.workId());
        out.put("waitingFor", "verifyCode");
        out.put("done", done);
        return out;
    }

    // ── 第二步：填验证码启动 ─────────────────────────────────

    public record StartPlan(Session session, Map<String, Object> order, String verifyCode, int speedKmh, int intervalSeconds,
                            boolean uploadPhotos, String stopAfter, OrderSimulation.RoutePreview route) {
        public String title() {
            return "H5 模拟 " + session.caseId();
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + session.caseId() + "（" + str(order.get("caseStatusName")) + "，" + str(order.get("rescueCategoryName")) + "）");
            lines.add("· 通道：技师 H5（线下技师「" + session.jisName() + "」" + mask(session.phone()) + "，验证码 " + verifyCode + "）");
            lines.add("· 路线：" + str(order.get("rescueAddress")) + " → " + route.destAddress() + (route.random() ? "（随机终点）" : "")
                    + "，" + route.kmNote() + "，" + route.points().size() + " 个上报点，约 " + minutes() + " 分钟");
            for (String w : route.warnings()) lines.add("· ⚠ " + w);
            lines.add("· 车速 " + speedKmh + " km/h，上报间隔 " + intervalSeconds + " 秒");
            lines.add("· 自动走 签收 → 到达 → 开始 → 完成" + (stopAfter == null ? "" : "，走到「" + OrderSimulation.STOP_LABEL.get(stopAfter) + "」就停")
                    + "；照片" + (uploadPhotos && !session.workId().isBlank() ? "按 H5 清单分步传" : "不传"));
            if (stopAfter != null) lines.add("· H5 任务不支持续跑，停在中途后要在 H5 页面手动接着点");
            return String.join("\n", lines);
        }

        /** 走到停止点（没有就走完）大约几分钟 */
        int minutes() {
            return OrderSimulation.minutes(route.points().size(), OrderSimulation.flowShare(stopAfter), intervalSeconds);
        }
    }

    /**
     * 车速 / 间隔 / 里程的默认值和上下限、stopAfter 的规范化（{@link OrderSimulation#normalizeStop}）在工具层做，和 simulate_order 一样
     */
    public StartPlan planStart(String caseId, String verifyCode, int speedKmh, int intervalSeconds, double randomDestKm,
                               boolean uploadPhotos, String stopAfter) {
        return planStart(caseId, verifyCode, speedKmh, intervalSeconds, randomDestKm, 0, uploadPhotos, stopAfter);
    }

    /** @param maxRouteKm 只跑前 N km（同 {@link OrderSimulation.Params#maxRouteKm}），0 = 全程 */
    public StartPlan planStart(String caseId, String verifyCode, int speedKmh, int intervalSeconds, double randomDestKm,
                               double maxRouteKm, boolean uploadPhotos, String stopAfter) {
        Session s = session(caseId);
        if (s == null) {
            throw new IllegalStateException("订单 " + caseId + " 还没做 H5 准备（或已超过 30 分钟）：先 h5_prepare 发验证码");
        }
        String code = verifyCode == null ? "" : verifyCode.trim();
        if (!code.matches("\\d{4,8}")) throw new IllegalArgumentException("验证码要是 4~8 位数字，收到「" + verifyCode + "」");
        if ("dispatched".equals(stopAfter)) throw new IllegalArgumentException("H5 模拟不能停在「已调度」：h5_prepare 已经派好了");
        OrderSimulation.Startable st = simulation.startable(caseId);
        OrderSimulation.RoutePreview route = simulation.previewRoute(st.origin(), st.dest(), st.destAddress(),
                randomDestKm, maxRouteKm, speedKmh, intervalSeconds);
        return new StartPlan(s, st.order(), code, speedKmh, intervalSeconds, uploadPhotos, stopAfter, route);
    }

    public Map<String, Object> runStart(StartPlan plan) {
        Session s = plan.session();
        Map<String, Object> order = plan.order();
        List<String> done = new ArrayList<>();
        if (plan.route().random()) done.add("随机终点：" + plan.route().destAddress());
        done.add("路线规划：" + plan.route().kmNote() + "，" + plan.route().points().size() + " 个上报点");

        TaskStartRequest req = OrderSimulation.baseRequest(s.caseId(), s.workId(), order, plan.speedKmh(), plan.intervalSeconds(),
                true, plan.uploadPhotos() && !s.workId().isBlank(), plan.stopAfter());
        req.setJisName(s.jisName());
        req.setJisPhone(s.phone());
        req.setVehNo(str(order.get("vehNo")));
        req.setChannel(TaskService.CHANNEL_H5);
        req.setH5Id(s.h5Id());
        req.setVerifyCode(plan.verifyCode());
        req.setSno(s.sno());
        // 签收（校验验证码 → 绑设备号 → jisSign）在启动时同步做
        String taskId = simulation.launch(req, plan.route().points(), (id, why) -> "H5 签收失败，模拟任务 " + id + " 已停下：" + why
                + "（验证码错了 / 过期就用 h5_prepare 重发一次）");
        sessions.remove(s.caseId());
        int minutes = plan.minutes();
        done.add("H5 验证码校验通过，技师已签收");
        OrderSimulation.startedNotes(done, " H5 模拟任务", taskId, plan.route().destAddress(), plan.stopAfter(), minutes);
        log.info("[agent] H5 模拟 {} 启动 {}", s.caseId(), taskId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskId", taskId);
        out.put("workId", s.workId());
        out.put("h5Id", s.h5Id());
        out.put("totalPoints", plan.route().points().size());
        out.put("routeKm", plan.route().km());
        out.put("estimatedMinutes", Math.max(1, minutes));
        out.put("done", done);
        return out;
    }
}
