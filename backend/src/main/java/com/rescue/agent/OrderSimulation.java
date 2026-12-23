package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.PreDispatchController;
import com.rescue.dto.ApiResponse;
import com.rescue.dto.rescue.DispatchTechnicianRequest;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.service.AmapService;
import com.rescue.service.RescueCaseService;
import com.rescue.service.TaskService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * 「给某单跑一遍模拟」的服务端编排，等价于多订单发起页的 {@code simulateRow}（单技师）：
 * 无目的地先随机终点 → 规划路线 → 技师 App 登录 → 状态 &lt;10 派单 → &lt;22 调度 → 取 workId → 启动 GPS 任务。
 *
 * <p>分两步：{@link #plan} 只读预检，把注定失败的组合（已完成/已取消、已派给别的技师、技师或订单已有活跃任务、
 * 没有救援坐标、没配高德 key）在动平台之前挡掉，并给出要做的事；{@link #run} 在用户确认后重新预检再执行。
 * 路线在派单之前算好——规划不出来就整单不动，不会把订单留在「已调度」上。
 */
@Slf4j
@Component
public class OrderSimulation {

    /**
     * 有 App 账号的技师 key，与 ExternalAuthController.app-login 的 tech 参数一致：hu / chen 固定，
     * 再加 .env 的 {@code EXTERNAL_RESCUE_APP_TECHS}（别的救援公司的技师，key = 账号小写，如 dd@1035），启动时并进来。
     */
    static final List<String> TECHS = new java.util.concurrent.CopyOnWriteArrayList<>(List.of("hu", "chen"));

    /** App 技师 key → 所属救援公司（编号 / 名称），登录时从 acctOrg 记下 */
    private final Map<String, Integer> techOrgs = new ConcurrentHashMap<>();
    private final Map<String, String> techOrgNames = new ConcurrentHashMap<>();

    private final ExternalOrderController orders;
    private final ExternalAuthController auth;
    private final PreDispatchController preDispatch;
    private final RescueCaseService rescueCases;
    /** 确认卡上的提醒，见 TaskService 的自动上下班 */
    static final String AUTO_DUTY_NOTE = "技师没上班的话会自动上班（坐席地图才看得到车在动），模拟结束恢复成未上班；上班期间平台可能派真实订单给他";

    private final TaskService taskService;
    private final AmapService amap;
    private final int defaultRescueOrgId;
    private final String defaultVehId;
    private final String companyName;
    /**
     * 技师 key → 身份（acctId 是稳定的）。预检只认这里，不为了「看是谁」去重新登录：同一设备再登录可能挤掉
     * 该技师正在跑的任务的 token。只有第一次（重启后）没缓存时才登录一次，run 时对已确认空闲的技师现登录拿新 token。
     */
    private final Map<String, Tech> identities = new ConcurrentHashMap<>();
    /** 别家已签收 / 已调度的单先收回（{@link OrderClosing#retractForReassign}）；单测里可以不设 */
    private OrderClosing closing;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setClosing(OrderClosing closing) {
        this.closing = closing;
    }

    /** 小鹏多项目拆单：同一小鹏工单的几张单允许同一技师并行跑（测联动）；单测里可以不设 */
    private com.rescue.service.XpengLink xpeng;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setXpeng(com.rescue.service.XpengLink xpeng) {
        this.xpeng = xpeng;
    }

    /** 这单所属的小鹏工单号（订单详情的 workId，只认小鹏来源）；不是这类单回空串 */
    String xpengGroup(Map<String, Object> order) {
        return xpeng == null ? "" : xpeng.groupOf(order);
    }

    /** 同一小鹏工单下别的订单号（不含自己）；不是这类单回空 */
    java.util.Set<String> sameGroup(Map<String, Object> order, String caseId) {
        String group = xpengGroup(order);
        return group.isEmpty() ? java.util.Set.of() : xpeng.siblings(group, caseId);
    }

    /** 技师手上本系统在跑的单里，属于同一小鹏工单的那几张 */
    List<String> siblingsRunning(String jisId, java.util.Set<String> group) {
        if (group.isEmpty()) return List.of();
        return taskService.activeCaseIds(jisId).stream().filter(group::contains).toList();
    }

    /** 把 .env 里配置的其他 App 技师并进 {@link #TECHS} */
    @jakarta.annotation.PostConstruct
    void registerAppTechs() {
        List<String> keys = auth.appTechKeys();
        if (keys == null) return;
        for (String k : keys) if (!TECHS.contains(k)) TECHS.add(k);
        if (!keys.isEmpty()) log.info("[agent] 其他 App 技师：{}", keys);
    }

    /** 1057 的车 ↔ 技师（没有 App 账号的技师从这里认）；单测里可以不设 */
    private VehicleTasks vehicleTasks;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setVehicleTasks(VehicleTasks vehicleTasks) {
        this.vehicleTasks = vehicleTasks;
    }

    public OrderSimulation(ExternalOrderController orders, ExternalAuthController auth,
                           PreDispatchController preDispatch, RescueCaseService rescueCases,
                           TaskService taskService, AmapService amap,
                           @Value("${agent.simulate.rescue-org-id:1057}") int defaultRescueOrgId,
                           @Value("${agent.simulate.veh-id:}") String defaultVehId,
                           @Value("${agent.simulate.company-name:}") String companyName) {
        this.orders = orders;
        this.auth = auth;
        this.preDispatch = preDispatch;
        this.rescueCases = rescueCases;
        this.taskService = taskService;
        this.amap = amap;
        this.defaultRescueOrgId = defaultRescueOrgId;
        this.defaultVehId = defaultVehId == null ? "" : defaultVehId.trim();
        this.companyName = companyName == null ? "" : companyName.trim();
    }

    /**
     * @param stopAfter 走到哪一步就停：dispatched 只派单调度不启动模拟；signed / arrived / started 自动技师流程走到这一步收尾；
     *                  null / completed 走完全程
     * @param maxRouteKm 只跑前 N km（&gt; 0 时）：轨迹在 N km 处截断，技师流程压在这段里走完，平台上的目的地不动；
     *                   没目的地的单直接按 N km 找随机终点。0 = 跑全程
     * @param options 多订单发起页才有的参数；AI助手发起的是 null
     */
    public record Params(String caseId, String tech, Integer rescueOrgId, double speedKmh, int intervalSeconds,
                         double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos, int estArrDur,
                         String stopAfter, double maxRouteKm, SimOptions options) {
        public Params(String caseId, String tech, Integer rescueOrgId, double speedKmh, int intervalSeconds,
                      double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos, int estArrDur,
                      String stopAfter, double maxRouteKm) {
            this(caseId, tech, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos,
                    estArrDur, stopAfter, maxRouteKm, null);
        }

        public Params(String caseId, String tech, Integer rescueOrgId, double speedKmh, int intervalSeconds,
                      double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos, int estArrDur) {
            this(caseId, tech, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos, estArrDur, null);
        }

        public Params(String caseId, String tech, Integer rescueOrgId, double speedKmh, int intervalSeconds,
                      double randomDestKm, boolean autoTechnicianFlow, boolean uploadPhotos, int estArrDur,
                      String stopAfter) {
            this(caseId, tech, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow, uploadPhotos,
                    estArrDur, stopAfter, 0);
        }

        public boolean dispatchOnly() {
            return "dispatched".equals(stopAfter);
        }

        Params withTech(String t) {
            return new Params(caseId, t, rescueOrgId, speedKmh, intervalSeconds, randomDestKm, autoTechnicianFlow,
                    uploadPhotos, estArrDur, stopAfter, maxRouteKm, options);
        }

        /** 走到停止点大约占全程的比例（签收 0%，到达 25%，开始 50%，与 TaskService 的触发点一致） */
        double flowShare() {
            return autoTechnicianFlow ? OrderSimulation.flowShare(flowStop()) : 1.0;
        }

        /** signed / arrived / started；其它（null、completed、dispatched）返回 null */
        String flowStop() {
            return stopAfter != null && STOP_LABEL.containsKey(stopAfter) && !"dispatched".equals(stopAfter)
                    && !"completed".equals(stopAfter) ? stopAfter : null;
        }
    }

    /** 停止点 → 平台上停留的状态（给确认卡 / 结果用） */
    static final Map<String, String> STOP_LABEL = Map.of(
            "dispatched", "已调度（不启动模拟）", "signed", "技师已签收", "arrived", "技师已到达",
            "started", "开始救援", "completed", "救援完成");

    /** 走到停止点（signed / arrived / started，null = 走完）大约占全程的比例 */
    static double flowShare(String flowStop) {
        if (flowStop == null) return 1.0;
        return switch (flowStop) { case "signed" -> 0.0; case "arrived" -> 0.25; default -> 0.5; };
    }

    /** 走完 {@code share} 比例的上报点大约要几分钟（至少 1 个点） */
    static int minutes(int points, double share, int intervalSeconds) {
        return (int) Math.ceil(Math.max(1, Math.ceil(points * share)) * (double) intervalSeconds / 60);
    }

    static String normalizeStop(String v) {
        if (v == null || v.isBlank()) return null;
        String s = v.trim().toLowerCase();
        if (!STOP_LABEL.containsKey(s)) {
            throw new IllegalArgumentException("stopAfter 只能是 dispatched / signed / arrived / started / completed，收到「" + v + "」");
        }
        return "completed".equals(s) ? null : s;
    }

    /**
     * 技师身份。hu / chen 是有 App 账号的（key 即 app-login 的 tech，token 只在 run 时现取——同一设备再登录会挤掉旧会话）；
     * 其余是救援公司里没有 App 账号的技师（key = jisId，token 为空），签收 / 到达 / 开始 / 完成由客服账号代点。
     */
    record Tech(String key, String jisId, String name, String token) {
        boolean app() {
            return TECHS.contains(key);
        }
    }

    public record Plan(Params params, Map<String, Object> order, String workId, String dispatchedJisId,
                       Tech tech, boolean needAssign, int rescueOrgId, boolean needDispatch,
                       String vehId, String vehNote, AmapService.Point origin, AmapService.Point destination,
                       String destinationAddress, List<String> warnings, RoutePreview route) {

        Plan withRoute(RoutePreview r) {
            return new Plan(params, order, workId, dispatchedJisId, tech, needAssign, rescueOrgId, needDispatch,
                    vehId, vehNote, origin, destination, destinationAddress, warnings, r);
        }

        int caseStatus() {
            return statusOf(order);
        }

        /** 别家已签收 / 已调度：要先收回（回到未派单）再派 */
        public boolean retractFirst() {
            return OrderSimulation.retractFirst(order, needAssign);
        }

        /** 要改派时原来那家（名称 + 编号）；全新派单返回 null */
        public String reassignFrom() {
            return OrderSimulation.reassignFrom(order, needAssign);
        }

        /** 给用户确认用的一段话：这一步会动平台的哪些东西 */
        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + params.caseId() + "（" + str(order.get("caseStatusName")) + "，"
                    + str(order.get("rescueCategoryName")) + "，" + str(order.get("vehNo")) + "）");
            if (needAssign) lines.add(assignNote(order, rescueOrgId));
            if (needDispatch) {
                lines.add("· 调度技师 " + tech.name() + "（" + tech.jisId() + "），救援项目保持订单原项目「"
                        + str(order.get("rescueCategoryName")) + "」，车辆：" + vehNote);
            } else {
                lines.add("· 已调度给 " + tech.name() + "，不再派单/调度");
            }
            if (!tech.app() && !params.dispatchOnly()) {
                lines.add("· " + tech.name() + " 没有 App 账号：签收 / 到达 / 开始 / 完成由客服账号代点（客服「调度介入」），照片照常，不报位置");
            }
            if (params.dispatchOnly()) {
                lines.add("· 只派单 / 调度，不启动 GPS 模拟，订单停在「已调度」，等技师签收");
                for (String w : warnings) lines.add("⚠ " + w);
                return String.join("\n", lines);
            }
            if (route != null) {
                lines.add("· 路线：" + str(order.get("rescueAddress")) + " → " + route.destAddress()
                        + (route.random() ? "（随机终点，只用于 GPS 轨迹，不回传平台）" : ""));
                int full = route.minutes(params.intervalSeconds());
                int part = minutes(route.points().size(), params.flowShare(), params.intervalSeconds());
                lines.add("· 驾车 " + route.kmNote() + "，" + route.points().size() + " 个上报点，"
                        + (params.flowStop() == null ? "约 " + full + " 分钟跑完" : "约 " + part + " 分钟走到「" + STOP_LABEL.get(params.flowStop()) + "」"));
            } else {
                lines.add("· 路线：" + str(order.get("rescueAddress")) + " → "
                        + (destination == null ? "随机终点（约 " + (params.maxRouteKm() > 0 ? params.maxRouteKm() : params.randomDestKm())
                        + " km，只用于 GPS 轨迹，不回传平台）" : destinationAddress
                        + (params.maxRouteKm() > 0 ? "，只跑前 " + params.maxRouteKm() + " km" : "")));
            }
            String flow = params.flowStop() == null ? "签收→到达→开始→完成"
                    : switch (params.flowStop()) {
                        case "signed" -> "签收";
                        case "arrived" -> "签收→到达";
                        default -> "签收→到达→开始";
                    };
            lines.add("· GPS 上报：" + (int) params.speedKmh() + " km/h，每 " + params.intervalSeconds() + " 秒一次"
                    + (params.autoTechnicianFlow() ? "；自动 " + flow : "；不自动走技师流程")
                    + (params.autoTechnicianFlow() && params.uploadPhotos() ? "，过程中传照片" : ""));
            if (params.flowStop() != null) {
                lines.add("· 走到「" + STOP_LABEL.get(params.flowStop()) + "」就结束模拟，平台上订单停在这一步；"
                        + tech.name() + " 在平台上仍挂着这单，完成或取消前接不了别的单");
            }
            for (String w : warnings) lines.add("⚠ " + w);
            if (route != null) for (String w : route.warnings()) lines.add("⚠ " + w);
            return String.join("\n", lines);
        }
    }

    /**
     * 预检时就定下的终点 + 路线 + 上报点：确认卡上显示真实里程 / 点数，执行时原样使用（随机终点不重抽，所见即所得）。
     */
    public record RoutePreview(AmapService.Point dest, String destAddress, boolean random, double km,
                               List<AmapService.Point> points, List<String> warnings, double fullKm) {
        public RoutePreview(AmapService.Point dest, String destAddress, boolean random, double km,
                            List<AmapService.Point> points, List<String> warnings) {
            this(dest, destAddress, random, km, points, warnings, 0);
        }

        int minutes(int intervalSeconds) {
            return (int) Math.ceil(points.size() * (double) intervalSeconds / 60);
        }

        /** 只跑了全程的一段（maxRouteKm 截断）：轨迹停在半路，没到 destAddress */
        public boolean truncated() {
            return fullKm > km;
        }

        /** 「3.0 km」或「3.0 km（全程 16.0 km，只跑前 3.0 km，轨迹停在半路）」 */
        public String kmNote() {
            return km + " km" + (truncated() ? "（全程 " + fullKm + " km，只跑前 " + km + " km，轨迹停在半路，平台上的目的地不变）" : "");
        }
    }

    /** 上报点少于这个数，签收→到达→开始→完成会挤在几分钟里走完 */
    static final int MIN_GOOD_POINTS = 6;

    public record Result(String taskId, String workId, String techName, int totalPoints, double routeKm,
                         int estimatedMinutes, boolean randomDestination, boolean autoTechnicianFlow,
                         boolean uploadPhotos, List<String> done) {
    }

    // ── 被平台禁止接单的技师 ────────────────────────────────────

    /** 平台拒绝调度后记多久：这段时间自动挑人时跳过他（禁令什么时候解除查不到，过期就再试一次） */
    private static final java.time.Duration BANNED_TTL = java.time.Duration.ofHours(2);
    /** 一单最多换几次人 */
    static final int MAX_SWAPS = 4;
    private final Map<String, java.time.Instant> banned = new java.util.concurrent.ConcurrentHashMap<>();

    /** 调度被平台拒：「该技师因违规被禁止接单，请调度其他技师，或向平台申诉。」换个人就行，订单没坏 */
    public static class TechBannedException extends IllegalStateException {
        final Tech tech;
        final List<String> done;

        TechBannedException(String message, Tech tech, List<String> done, Throwable cause) {
            super(message, cause);
            this.tech = tech;
            this.done = List.copyOf(done);
        }
    }

    /** 错误是「违规被禁止接单」就记下这位技师，返回 true */
    boolean noteBanned(String jisId, RuntimeException e) {
        if (e.getMessage() == null || !e.getMessage().contains("禁止接单")) return false;
        banned.put(jisId, java.time.Instant.now());
        return true;
    }

    boolean isBanned(String jisId) {
        java.time.Instant at = banned.get(jisId);
        if (at == null) return false;
        if (at.plus(BANNED_TTL).isAfter(java.time.Instant.now())) return true;
        banned.remove(jisId, at);
        return false;
    }

    /** 技师所属救援公司；没有 App 账号的都是默认公司的 */
    int companyOf(Tech t) {
        Integer org = orgOf(t);
        return org == null ? defaultRescueOrgId : org;
    }

    /**
     * 跑一单，调度时技师被平台禁止接单就换下一位接着来（订单这时停在「已派单」，重新预检后直接调度）。
     * 只用于用户没点名技师的单。{@code next}：试过的技师编号 → 下一位，没有了回 null。
     */
    Result runSwapping(Params p, RoutePreview preview, java.util.function.Function<java.util.Set<String>, Tech> next) {
        java.util.Set<String> tried = new java.util.LinkedHashSet<>();
        List<String> before = new ArrayList<>();
        Params cur = p;
        while (true) {
            try {
                Result r = run(cur, preview);
                if (before.isEmpty()) return r;
                List<String> done = new ArrayList<>(before);
                done.addAll(r.done());
                return new Result(r.taskId(), r.workId(), r.techName(), r.totalPoints(), r.routeKm(), r.estimatedMinutes(),
                        r.randomDestination(), r.autoTechnicianFlow(), r.uploadPhotos(), done);
            } catch (TechBannedException e) {
                tried.add(e.tech.jisId());
                Tech t = tried.size() > MAX_SWAPS ? null : next.apply(tried);
                if (t == null) {
                    String swaps = String.join("；", before.stream().filter(s -> s.contains("自动换成")).toList());
                    throw new IllegalStateException((swaps.isEmpty() ? "" : swaps + "。") + e.getMessage() + "（没有别的空闲技师可换了）", e);
                }
                // 路线行后面那次会再写一遍
                e.done.stream().filter(s -> s.startsWith("已派单") || s.startsWith("已把订单从") || s.startsWith("已从")).forEach(before::add);
                before.add(e.tech.name() + " 因违规被平台禁止接单，自动换成 " + t.name());
                log.info("[agent] 订单 {} 技师 {} 被禁止接单，换成 {}", p.caseId(), e.tech.name(), t.name());
                cur = cur.withTech(t.key());
            }
        }
    }

    // ── 预检 ────────────────────────────────────────────────────

    /** 只读预检（不规划路线）：订单状态、活跃任务、技师、车辆 */
    Plan check(Params p) {
        return check(p, true);
    }

    /**
     * @param requireIdleTech false：技师手上有活也不拒（批量模拟会排队等他跑完），只用于预览
     */
    Plan check(Params p, boolean requireIdleTech) {
        String caseId = p.caseId();
        Startable s = startable(caseId);
        Tech wanted = p.tech() == null || p.tech().isBlank() ? null : resolve(p.tech());
        Map<String, Object> order = s.order();
        int status = statusOf(order);

        Map<String, Object> firstTask = firstRescueTask(caseId);
        String dispatchedJisId = firstTask == null ? "" : Objects.toString(firstTask.get("dispatchJisId"), "");
        String workId = firstTask == null ? "" : workIdOf(firstTask);
        // 别的救援公司的 App 技师：派到他所属的公司（点名了他，或这单已调度给他）
        Tech orgTech = wanted != null ? wanted : appTechByJis(dispatchedJisId);
        Integer techOrg = orgTech == null ? null : orgOf(orgTech);
        if (p.rescueOrgId() != null && techOrg != null && !techOrg.equals(p.rescueOrgId())) {
            throw new IllegalArgumentException("技师 " + orgTech.name() + " 属于救援公司 " + techOrg + "，不能派到 " + p.rescueOrgId()
                    + "；不填救援公司就会派到他那家");
        }
        int orgId = p.rescueOrgId() != null ? p.rescueOrgId() : techOrg != null ? techOrg : defaultRescueOrgId;
        Integer toOrg = intOrNull(order.get("caseToOrgId"));
        boolean needAssign = needAssign(order, orgId);
        boolean needDispatch = status < 22;
        if (retractFirst(order, needAssign)) {
            if (p.options() != null && !p.options().takeBack()) {
                throw new IllegalStateException("这单在「" + reassignFrom(order, true) + "」手里（" + str(order.get("caseStatusName"))
                        + "），收回后才能派给 " + orgId + "，对方的救援任务会取消；确定要收回，就在「更多调度选项」里打开「别家已签收的单」再试");
            }
            requireRetract(caseId, order, orgId);
            needDispatch = true;
            firstTask = null; // 那是别家的任务 / 技师，和本系统无关
            dispatchedJisId = "";
            workId = "";
        }

        Tech tech = chooseTech(wanted, needDispatch ? "" : dispatchedJisId,
                firstTask == null ? "" : Objects.toString(firstTask.get("dispatchJisName"), ""), orgId);
        // 小鹏同一工单的单可以和技师手上那张并行跑（需求要求同一技师同时做几个项目，测联动）
        java.util.Set<String> group = sameGroup(order, caseId);
        List<String> siblingsRunning = siblingsRunning(tech.jisId(), group);
        List<String> busyTech = !requireIdleTech ? List.of()
                : group.isEmpty() ? taskService.activeTaskIds(null, tech.jisId())
                : taskService.activeCaseIds(tech.jisId()).stream().filter(c -> !group.contains(c)).toList();
        if (!busyTech.isEmpty()) {
            throw new IllegalStateException("技师 " + tech.name() + " 正在跑 " + busyTech.get(0)
                    + "（平台规定一位技师同时只能有一个执行中任务），等它跑完或换一位技师");
        }

        if (p.dispatchOnly() && !needDispatch) {
            throw new IllegalStateException("订单 " + caseId + " 已经调度给 " + tech.name() + " 了，不需要再派");
        }
        if (p.flowStop() != null && !p.autoTechnicianFlow()) {
            throw new IllegalArgumentException("要停在「" + STOP_LABEL.get(p.flowStop()) + "」得开自动技师流程");
        }

        // 已派单的单属于 caseToOrgId 那家，调度 / 查车都按它；要派 / 改派的按派给的那家
        int ownerOrg = needAssign || toOrg == null ? orgId : toOrg;
        List<String> warnings = new ArrayList<>();
        if (!siblingsRunning.isEmpty()) {
            warnings.add("同一小鹏工单（workId " + xpengGroup(order) + "）的 " + String.join("、", siblingsRunning) + " 正由 "
                    + tech.name() + " 在跑：本单和它并行（测同组联动），技师不重新登录，免得挤掉那单的会话");
        } else if (!xpengGroup(order).isEmpty() && p.autoTechnicianFlow() && !p.dispatchOnly()) {
            warnings.add("小鹏工单 " + xpengGroup(order) + " 的单：签收 / 到达 / 开始前先查平台联动，已联动的步骤跳过，结果记在任务的联动记录里");
        }
        if (!tech.app() && !p.dispatchOnly() && p.autoTechnicianFlow()) {
            // 客服代点四步要坐席角色：客服账号没有就换管理员账号（确认卡提示），都没有在预检就拒
            PlatformAccounts.Pick kefu = PlatformAccounts.pickCs(auth, PlatformAccounts.zuoxi("客服介入代点技师步骤"));
            if (kefu.note() != null) warnings.add(kefu.note());
        }
        if (!needAssign && needDispatch && toOrg != null && toOrg != orgId) {
            warnings.add("这单已派给「" + str(order.get("caseToOrgName")) + "」（" + toOrg + "），技师 " + tech.name() + " 属于 "
                    + orgId + "，平台可能拒绝调度（未验证）");
        }
        if (techOrg != null && techOrg != defaultRescueOrgId) {
            warnings.add(tech.name() + " 是救援公司 " + techOrg + "（" + techOrgNames.getOrDefault(tech.key(), "") + "）的技师：派单到这家，用他自己的 App 账号签收");
        }
        if (needDispatch && isBanned(tech.jisId())) {
            warnings.add("平台刚拒绝过调度给 " + tech.name() + "（因违规被禁止接单），这次多半还会失败");
        }
        if (tech.app() && p.autoTechnicianFlow() && !p.dispatchOnly() && taskService.isAutoOnDuty()) warnings.add(AUTO_DUTY_NOTE);
        boolean pickedVeh = p.options() != null && p.options().vehId() != null;
        String vehId = pickedVeh ? p.options().vehId() : defaultVehId;
        String vehNote = vehId.isEmpty() ? "不指定" : vehId + (pickedVeh ? "（指定）" : "（配置）");
        if (needDispatch && vehId.isEmpty()) {
            String[] v = vehicleOf(ownerOrg, caseId, tech.jisId());
            if (v != null) {
                vehId = v[0];
                vehNote = v[1] + "（" + v[0] + "，技师绑定的车）";
            }
        }
        return new Plan(p, order, workId, dispatchedJisId, tech, needAssign, orgId, needDispatch,
                vehId, vehNote, s.origin(), s.dest(), s.destAddress(), warnings, null);
    }

    // ── simulate_order 与 H5 模拟（OrderH5）共用 ────────────────

    /** 能开始模拟的订单：状态 0~22、本系统没有运行中的任务、有救援坐标 */
    record Startable(Map<String, Object> order, AmapService.Point origin, AmapService.Point dest, String destAddress) {
    }

    Startable startable(String caseId) {
        if (caseId == null || !caseId.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + caseId);
        if (!amap.configured()) throw new IllegalStateException("后端未配置高德 Web 服务 key（.env 的 AMAP_SERVICE_KEY），规划不了路线");
        Map<String, Object> order = unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);
        int status = statusOf(order);
        // 技师流程从签收开始，>22（25 救援中 / 36 已完成 / 38 空驶 / 40 已取消 …）的单 jisSign 必然失败
        if (status < 0 || status > 22) {
            throw new IllegalStateException("订单 " + caseId + " 当前是「" + str(order.get("caseStatusName"))
                    + "」（" + status + "），已在技师流程中或已结束，只能模拟 未派单 / 已派单 / 供应商已签收 / 供应商已调度 的单"
                    + (status == 36 || status == 38 || status == 40 ? ""
                    : "；如果是本系统模拟停在中途的单，用续跑（resume_order）；想从头重来，先收回订单（retract_order）再模拟"));
        }
        AmapService.Point origin = point(order.get("rescueLon"), order.get("rescueLat"));
        if (origin == null) throw new IllegalStateException("订单 " + caseId + " 没有救援坐标，规划不了路线");
        List<String> busyCase = taskService.activeTaskIds(caseId, null);
        if (!busyCase.isEmpty()) {
            throw new IllegalStateException("订单 " + caseId + " 已有运行中的模拟任务 " + busyCase.get(0) + "，先停掉再跑");
        }
        AmapService.Point dest = point(order.get("destLon"), order.get("destLat"));
        return new Startable(order, origin, dest, dest == null ? "" : str(order.get("destAddress")));
    }

    /**
     * 要不要派 / 改派到 orgId。平台建单后常自动派给别家（2026-11-30 起新单约 50 秒后自动派到 1030 三盟）。还停在「已派单」(10)
     * 就改派给本系统的救援机构（agentAssign 对 10 的单同样有效，2611302700017 实测）。别家已签收（20）/ 已调度（22）的
     * agentAssign 改不了，先收回（rms/retractToAgent，订单回到 0、对方任务变 40，2611302700024 实测）再派，见 {@link #retractFirst}
     */
    static boolean needAssign(Map<String, Object> order, int orgId) {
        int status = statusOf(order);
        Integer toOrg = intOrNull(order.get("caseToOrgId"));
        return status < 10 || ((status == 10 || status == 20 || status == 22) && toOrg != null && toOrg != orgId);
    }

    /** 别家已签收 / 已调度：要先收回（回到未派单）再派 */
    static boolean retractFirst(Map<String, Object> order, boolean needAssign) {
        return needAssign && statusOf(order) >= 20;
    }

    /** 要改派时原来那家（名称 + 编号）；全新派单返回 null */
    static String reassignFrom(Map<String, Object> order, boolean needAssign) {
        if (!needAssign || statusOf(order) < 10 || order.get("caseToOrgId") == null) return null;
        return str(order.get("caseToOrgName")) + "（" + order.get("caseToOrgId") + "）";
    }

    /** 确认卡上「派单 / 改派 / 先收回」那一行（要派单时才调） */
    static String assignNote(Map<String, Object> order, int orgId) {
        String from = reassignFrom(order, true);
        if (retractFirst(order, true)) {
            return "· 先收回：这单已被「" + from + "」" + str(order.get("caseStatusName"))
                    + "，先把订单收回（对方的救援任务一起取消），再派单给救援机构 " + orgId;
        }
        return from == null ? "· 派单给救援机构 " + orgId
                : "· 改派：从「" + from + "」改派给救援机构 " + orgId + "（平台自动派过去的，还没签收）";
    }

    /** 要先收回的单，预检时确认收得回（单测里没设 OrderClosing 就拒） */
    void requireRetract(String caseId, Map<String, Object> order, int orgId) {
        if (closing == null) {
            throw new IllegalStateException("订单 " + caseId + " 已被「" + str(order.get("caseToOrgName")) + "」（"
                    + order.get("caseToOrgId") + "）签收，改派不了，本系统的技师（属于 " + orgId + "）也调度不了这单");
        }
    }

    /** 按需 先收回 → 派单 / 改派到 orgId，做了什么写进 done */
    void assign(String caseId, Map<String, Object> order, int orgId, String operatorToken, List<String> done) {
        if (!needAssign(order, orgId)) return;
        String from = reassignFrom(order, true);
        boolean retract = retractFirst(order, true);
        if (retract) {
            requireRetract(caseId, order, orgId);
            closing.retractForReassign(caseId, from);
            done.add("已把订单从「" + from + "」收回");
        }
        rescueCases.agentAssign(caseId, orgId, operatorToken);
        done.add(from == null || retract ? "已派单给救援机构 " + orgId : "已从「" + from + "」改派给救援机构 " + orgId);
    }

    /** 测试里调小 */
    long taskWaitMs = 1500;

    /** 派单 / 调度后平台才生成救援任务：稍等再取，最多 3 次；取不到返回 null */
    Map<String, Object> awaitRescueTask(String caseId) {
        for (int i = 0; i < 3; i++) {
            sleep(taskWaitMs);
            Map<String, Object> t = firstRescueTask(caseId);
            if (t != null && !workIdOf(t).isBlank()) return t;
        }
        return null;
    }

    /** 启动请求里各通道都一样的字段 */
    static TaskStartRequest baseRequest(String caseId, String workId, Map<String, Object> order, double speedKmh,
                                        int intervalSeconds, boolean autoFlow, boolean photos, String flowStop) {
        TaskStartRequest req = new TaskStartRequest();
        req.setCaseId(caseId);
        req.setWorkId(workId == null || workId.isBlank() ? null : workId);
        req.setSpeed(speedKmh);
        req.setInterval(intervalSeconds);
        req.setCompanyId(intOrNull(order.get("caseFromOrgId")));
        req.setAutoTechnicianFlow(autoFlow);
        req.setUploadPhotos(photos);
        req.setRescueType(intOrNull(order.get("rescueType")));
        req.setRescueCategoryName(str(order.get("rescueCategoryName")));
        req.setReportEnabled(false);
        req.setStopAfter(autoFlow ? flowStop : null);
        return req;
    }

    /**
     * 启动 GPS 任务。自动技师流程的签收在启动时同步做：没签上（技师有别的执行中任务、H5 验证码错 …）后面全会失败，
     * 就停掉任务，抛 {@code signFailed.apply(taskId, 原因)}。
     */
    String launch(TaskStartRequest req, List<AmapService.Point> points, BiFunction<String, String, String> signFailed) {
        List<TaskService.RoutePoint> rp = new ArrayList<>();
        for (AmapService.Point pt : points) rp.add(new TaskService.RoutePoint(pt.lon(), pt.lat()));
        String taskId = taskService.start(req, rp).getTaskId();
        if (Boolean.TRUE.equals(req.getAutoTechnicianFlow())) {
            TaskService.TaskStatus st = taskService.getStatus(taskId);
            if (st != null && !st.isSigned()) {
                taskService.stop(taskId);
                throw new IllegalStateException(signFailed.apply(taskId, st.getFlowError() == null ? "原因见任务日志" : st.getFlowError()));
            }
        }
        return taskId;
    }

    /**
     * 启动后的两句：已启动 … / 刚启动还在跑、约几分钟后跑完。明说「刚启动、还没跑完」：模型曾把「已启动模拟任务」
     * 说成「已启动并跑完全程模拟」（2026-12-03 评测 5/10）
     */
    static void startedNotes(List<String> done, String what, String taskId, String destAddress, String flowStop, int minutes) {
        String stop = flowStop == null ? null : "「" + STOP_LABEL.get(flowStop) + "」";
        done.add("已启动" + what + " " + taskId + "（终点：" + destAddress + "）" + (stop == null ? "" : "，走到" + stop + "就结束"));
        done.add("模拟刚启动，现在还在跑，约 " + Math.max(1, minutes) + " 分钟后" + (stop == null ? "跑完" : "走到" + stop)
                + "（进度看进度卡或 task_status）");
    }

    /** 预检 + 路线预览（只读，会调高德）：给确认卡用 */
    public Plan plan(Params p) {
        Plan plan = check(p);
        return p.dispatchOnly() ? plan : plan.withRoute(previewRoute(plan));
    }

    /** 定终点（没有就随机）→ 规划 → 重采样；里程远低于目标或点太少时给出提示 */
    RoutePreview previewRoute(Plan plan) {
        Params p = plan.params();
        return previewRoute(plan.origin(), plan.destination(), plan.destinationAddress(), p.randomDestKm(), p.maxRouteKm(),
                p.speedKmh(), p.intervalSeconds());
    }

    /**
     * 同上，不依赖 Plan（H5 模拟 {@link OrderH5} 也用）。
     * maxRouteKm &gt; 0：没目的地的单按它找随机终点；规划出的路线比它长就截到前 maxRouteKm km 再采样。
     */
    RoutePreview previewRoute(AmapService.Point origin, AmapService.Point dest, String destAddress,
                              double randomDestKm, double maxRouteKm, double speedKmh, int intervalSeconds) {
        boolean random = dest == null;
        double target = Math.max(0.5, maxRouteKm > 0 ? maxRouteKm : randomDestKm);
        if (random) {
            AmapService.Destination d = amap.pickDestination(origin, target);
            dest = d.point();
            destAddress = d.address();
        }
        AmapService.Route route = amap.planDriving(origin, dest);
        double fullKm = Math.round(route.distanceMeters() / 100.0) / 10.0;
        boolean cut = maxRouteKm > 0 && route.distanceMeters() > maxRouteKm * 1000;
        List<AmapService.Point> raw = cut ? AmapService.truncate(route.points(), maxRouteKm * 1000) : route.points();
        List<AmapService.Point> points = AmapService.resample(raw, speedKmh / 3.6 * intervalSeconds);
        if (points.size() < 2) throw new IllegalStateException("路线太短或步长太大，采样点不足：调低速度或上报间隔");
        double km = cut ? Math.round(maxRouteKm * 10) / 10.0 : fullKm;
        List<String> warnings = new ArrayList<>();
        if (random && km < target * 0.5) {
            warnings.add("随机终点只找到 " + km + " km 的路线（目标 " + target + " km），救援点附近路网稀疏（景区 / 湖边 / 园区）");
        }
        if (points.size() < MIN_GOOD_POINTS) {
            int minutes = (int) Math.ceil(points.size() * (double) intervalSeconds / 60);
            warnings.add("只有 " + points.size() + " 个上报点，签收→完成会在约 " + minutes
                    + " 分钟内走完；想更像真实救援可以调低速度或缩短上报间隔" + (random ? "、调大随机终点里程" : ""));
        }
        return new RoutePreview(dest, destAddress, random, km, points, warnings, cut ? fullKm : 0);
    }

    /**
     * 已调度的单：签收人必须是派单技师——有 App 账号的用他自己的账号，没有的由客服代点（指定了别人就拒）。
     * 未调度：用指定的，没指定就先挑有 App 账号且手上没活的，再挑救援公司里其他没活的技师。
     */
    private Tech chooseTech(Tech wanted, String dispatchedJisId, String dispatchedName, int orgId) {
        if (!dispatchedJisId.isBlank()) {
            if (wanted != null && !wanted.jisId().equals(dispatchedJisId)) {
                throw new IllegalStateException("这单已调度给 " + (dispatchedName.isBlank() ? dispatchedJisId : dispatchedName)
                        + "，签收人必须是他，不能换成 " + wanted.name() + "（要换人先用 dispatch_order 换技师）");
            }
            Tech app = appTechByJis(dispatchedJisId);
            if (app != null) return app;
            Tech t = new Tech(dispatchedJisId, dispatchedJisId,
                    dispatchedName.isBlank() ? "技师 " + dispatchedJisId : dispatchedName, null);
            identities.putIfAbsent(dispatchedJisId, t);
            return t;
        }
        if (wanted != null) return wanted;
        List<Tech> all = candidatesFor(orgId);
        if (all.isEmpty()) throw new IllegalStateException("救援公司 " + orgId + " 没有本系统能用的技师（.env 的 EXTERNAL_RESCUE_APP_TECHS），点名一位技师");
        List<Tech> allowed = all.stream().filter(t -> !isBanned(t.jisId())).toList();
        if (allowed.isEmpty()) allowed = all;
        for (Tech t : allowed) {
            if (taskService.activeTaskIds(null, t.jisId()).isEmpty()) return t;
        }
        return allowed.get(0);
    }

    /**
     * 默认救援公司（1057）能用来模拟的技师：先有 App 账号的（hu / chen 等），再这家公司里其他绑了车的技师（客服代点）。
     * 别的救援公司的 App 技师不在里面（批量模拟轮转、没点名时自动挑都只用本公司的人），点名才用，见 {@link #resolve}。
     */
    List<Tech> candidates() {
        List<Tech> out = new ArrayList<>();
        for (String key : TECHS) {
            Integer hint = orgHint(key);
            if (hint != null && hint != defaultRescueOrgId) continue;
            if (key.equals("hu") || key.equals("chen")) out.add(identity(key));
            else tryIdentity(key).ifPresent(out::add);
        }
        for (Tech t : roster()) {
            if (out.stream().noneMatch(o -> o.jisId().equals(t.jisId()))) out.add(t);
        }
        return out;
    }

    /** 救援公司（默认 1057）里绑了车、没有 App 账号的技师；查不了返回空 */
    List<Tech> roster() {
        List<Tech> out = new ArrayList<>();
        if (vehicleTasks == null) return out;
        List<VehicleTasks.Binding> bindings;
        try {
            bindings = vehicleTasks.bindings();
        } catch (RuntimeException e) {
            log.info("[agent] 查车辆技师绑定失败: {}", e.getMessage());
            return out;
        }
        if (bindings == null) return out;
        for (VehicleTasks.Binding b : bindings) {
            if (b.jisId() == null || b.jisId().isBlank()) continue;
            if (out.stream().anyMatch(t -> t.jisId().equals(b.jisId()))) continue;
            if (identities.values().stream().anyMatch(c -> c.app() && c.jisId().equals(b.jisId()))) continue;
            Tech t = identities.computeIfAbsent(b.jisId(),
                    id -> new Tech(id, id, b.jisName().isBlank() ? "技师 " + id : b.jisName(), null));
            out.add(t);
        }
        return out;
    }

    /** 指定救援公司里能用来自动挑的技师：默认公司见 {@link #candidates}，别家只有配置了的 App 技师 */
    List<Tech> candidatesFor(int orgId) {
        if (orgId == defaultRescueOrgId) return candidates();
        List<Tech> out = new ArrayList<>();
        for (String key : TECHS) {
            Integer hint = orgHint(key);
            if (hint != null && hint == orgId) tryIdentity(key).ifPresent(out::add);
        }
        return out;
    }

    /** 全部能点名的技师：默认公司的 + 别的救援公司的 App 技师（登录失败的跳过） */
    List<Tech> allTechs() {
        List<Tech> out = new ArrayList<>(candidates());
        for (String key : TECHS) {
            Integer hint = orgHint(key);
            if (hint == null || hint == defaultRescueOrgId) continue;
            tryIdentity(key).filter(t -> out.stream().noneMatch(o -> o.jisId().equals(t.jisId()))).ifPresent(out::add);
        }
        return out;
    }

    /** App 技师所属救援公司；客服代点的技师（默认公司的）回 null */
    Integer orgOf(Tech t) {
        if (t == null || !t.app()) return null;
        Integer o = techOrgs.get(t.key());
        if (o == null) {
            identity(t.key());
            o = techOrgs.get(t.key());
        }
        return o;
    }

    /** 不登录先猜所属公司：登录过的看 acctOrg，没登录的看账号后缀 @1035；hu / chen 这类手机号账号猜不出回 null（当默认公司） */
    Integer orgHint(String key) {
        Integer o = techOrgs.get(key);
        if (o != null) return o;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("@(\\d+)$").matcher(key);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    /** 已登录（缓存里有）的 App 技师里按技师编号找；没有就逐个登录配置的 App 技师找 */
    Tech appTechByJis(String jisId) {
        if (jisId == null || jisId.isBlank()) return null;
        for (Tech t : identities.values()) if (t.app() && jisId.equals(t.jisId())) return t;
        for (String key : TECHS) {
            Tech t = key.equals("hu") || key.equals("chen") ? identity(key) : tryIdentity(key).orElse(null);
            if (t != null && jisId.equals(t.jisId())) return t;
        }
        return null;
    }

    /** 配置的 App 技师登录失败（密码改了 / 账号停用）不影响别的技师 */
    private java.util.Optional<Tech> tryIdentity(String key) {
        try {
            return java.util.Optional.of(identity(key));
        } catch (RuntimeException e) {
            log.warn("[agent] App 技师 {} 登录失败，先不用他: {}", key, e.getMessage());
            return java.util.Optional.empty();
        }
    }

    /** hu / chen / 配置的技师账号、技师编号或姓名（全名优先，唯一包含也行）→ 技师 */
    Tech resolve(String wanted) {
        String w = wanted.trim();
        if (TECHS.contains(w.toLowerCase())) return identity(w.toLowerCase());
        List<Tech> all = allTechs();
        for (Tech t : all) if (t.jisId().equals(w) || t.name().equals(w)) return t;
        Tech cached = identities.get(w);
        if (cached != null) return cached;
        List<Tech> hits = all.stream().filter(t -> t.name().contains(w) || w.contains(t.name())).toList();
        if (hits.size() == 1) return hits.get(0);
        List<String> names = all.stream().map(Tech::name).toList();
        throw new IllegalArgumentException(hits.isEmpty()
                ? "没有这个技师：" + w + "，可选 " + names
                : "「" + w + "」匹配到多位技师，说全名：" + hits.stream().map(Tech::name).toList());
    }

    /** 技师身份（缓存，不重新登录）：批量模拟要 jisId 判断技师空没空、要姓名展示 */
    Tech techOf(String key) {
        return TECHS.contains(key) ? identity(key) : resolve(key);
    }

    private final Object loginLock = new Object();

    private Tech identity(String key) {
        Tech cached = identities.get(key);
        if (cached != null) return cached;
        // 批量检查是几单一起查的：别让同一位技师同时登录两次，后一次会挤掉前一次的 token
        synchronized (loginLock) {
            cached = identities.get(key);
            return cached != null ? cached : login(key);
        }
    }

    @SuppressWarnings("unchecked")
    Tech login(String key) {
        ApiResponse<Map<String, Object>> resp = auth.appLogin(key);
        Map<String, Object> data = unwrap(resp, "技师 " + key + " App 登录");
        Map<String, Object> user = data.get("user") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        String jisId = Objects.toString(user.get("acctId"), "");
        if (jisId.isBlank()) throw new IllegalStateException("技师 " + key + " 登录结果里没有 acctId");
        String name = Objects.toString(user.get("realName"), key);
        if (user.get("acctOrg") instanceof Map<?, ?> org) {
            Integer orgId = intOrNull(org.get("id"));
            if (orgId != null) techOrgs.put(key, orgId);
            techOrgNames.put(key, Objects.toString(org.get("name"), ""));
        }
        Tech t = new Tech(key, jisId, name, Objects.toString(data.get("token"), ""));
        identities.put(key, t);
        return t;
    }

    /** 技师当前绑定的在线车辆（供应商账号查监控中心）；查不到就调度不带车 */
    private String[] vehicleOf(int orgId, String caseId, String jisId) {
        try {
            ApiResponse<List<Map<String, Object>>> resp = preDispatch.vehicles(orgId, caseId);
            if (resp.getCode() != 200 || resp.getData() == null) return null;
            for (Map<String, Object> v : resp.getData()) {
                if (jisId.equals(Objects.toString(v.get("jisId"), ""))) {
                    return new String[]{Objects.toString(v.get("vehId"), ""), Objects.toString(v.get("vehNo"), "")};
                }
            }
        } catch (RuntimeException e) {
            log.info("[agent] 查技师车辆失败（调度不带车辆）: {}", e.getMessage());
        }
        return null;
    }

    // ── 执行 ────────────────────────────────────────────────────

    public Result run(Params p) {
        return run(p, null);
    }

    /**
     * @param preview 确认卡上那条路线（{@link #plan} 算的）；null 就现算。订单状态 / 技师空闲照样重新预检。
     */
    public Result run(Params p, RoutePreview preview) {
        Plan plan = check(p);
        List<String> done = new ArrayList<>();
        String caseId = p.caseId();
        try {
            // 1. 终点 + 路线：放在动平台之前
            RoutePreview route = p.dispatchOnly() ? null : preview != null ? preview : previewRoute(plan);
            if (route != null) {
                if (route.random()) done.add("随机终点：" + route.destAddress());
                done.add("路线规划：" + route.kmNote() + "，" + route.points().size() + " 个上报点");
                for (String w : route.warnings()) done.add("⚠ " + w);
            }

            // 2. 有 App 账号的技师现登录（token 要最新的）；没有的由客服代点，不用登录。
            //    技师正在跑同一小鹏工单的另一张单时不重新登录（同一设备再登录会挤掉那单的 token），用缓存的身份
            String group = xpengGroup(plan.order());
            boolean shareSession = !siblingsRunning(plan.tech().jisId(), sameGroup(plan.order(), caseId)).isEmpty();
            Tech tech = !plan.tech().app() ? plan.tech() : shareSession ? identity(plan.tech().key()) : login(plan.tech().key());
            if (!tech.jisId().equals(plan.tech().jisId())) throw new IllegalStateException("技师账号 acctId 变了，请重试");
            String operatorToken = auth.getCachedToken();

            // 3. 派单 / 调度
            assign(caseId, plan.order(), plan.rescueOrgId(), operatorToken, done);
            if (plan.needDispatch()) {
                DispatchTechnicianRequest d = new DispatchTechnicianRequest();
                d.setRescueJsId(tech.jisId());
                d.setRescueVehId(plan.vehId().isEmpty() ? null : Integer.valueOf(plan.vehId()));
                // 平台用它覆盖订单的救援项目，必须是订单自己的；页面上显式选了别的项目才按选的报
                Integer other = p.options() == null ? null : p.options().dispatchCategory();
                d.setRealRescueCategory(other != null ? String.valueOf(other) : str(plan.order().get("rescueCategory")));
                d.setEstArrDur(p.estArrDur());
                try {
                    rescueCases.dispatchTechnician(caseId, d, operatorToken);
                } catch (RuntimeException e) {
                    if (!noteBanned(tech.jisId(), e)) throw e;
                    throw new TechBannedException(e.getMessage(), tech, done, e);
                }
                done.add("已调度技师 " + tech.name());
                if (!tech.app()) done.add(tech.name() + " 没有 App 账号，技师步骤由客服账号代点");
            }

            // 4. workId：调度后平台才生成任务，稍等再取
            // 这次调度过就一定重新取：调度会生成新的救援任务，预检时看到的可能是旧的
            String workId = plan.needDispatch() ? "" : plan.workId();
            Map<String, Object> rescueTask = workId.isBlank() ? awaitRescueTask(caseId) : firstRescueTask(caseId);
            if (workId.isBlank() && rescueTask != null) workId = workIdOf(rescueTask);
            // 平台实际调度的救援车（任务上的 dispatchVehId / dispatchVehNo）：按车报位置、任务列表显示车牌都用它
            String[] rescueVeh = dispatchedVehicle(rescueTask, plan.vehId());
            if (p.dispatchOnly()) {
                done.add("按要求停在「已调度」，没有启动模拟" + (workId.isBlank() ? "" : "（救援任务号 " + workId + "）"));
                return new Result(null, workId, tech.name(), 0, 0, 0, false, false, false, done);
            }
            List<AmapService.Point> points = route.points();
            boolean autoFlow = p.autoTechnicianFlow() && !workId.isBlank();
            boolean photos = p.uploadPhotos() && autoFlow;
            if (p.autoTechnicianFlow() && !autoFlow) {
                done.add("没取到救援任务号，自动技师流程和传照片已关闭" + (p.flowStop() == null ? "" : "，不会自动走到「" + STOP_LABEL.get(p.flowStop()) + "」"));
            }

            // 5. 启动 GPS 任务
            TaskStartRequest req = baseRequest(caseId, workId, plan.order(), p.speedKmh(), p.intervalSeconds(), autoFlow, photos, p.flowStop());
            req.setJisId(tech.jisId());
            req.setJisName(tech.name());
            req.setVehId(rescueVeh[0].isEmpty() ? null : rescueVeh[0]);
            req.setVehNo(rescueVeh[1].isEmpty() ? null : rescueVeh[1]);
            String orgName = techOrgNames.get(tech.key());
            boolean otherOrg = tech.app() && techOrgs.containsKey(tech.key()) && techOrgs.get(tech.key()) != defaultRescueOrgId;
            req.setCompanyName(otherOrg && orgName != null && !orgName.isBlank() ? orgName : companyName.isEmpty() ? null : companyName);
            if (p.options() != null) {
                if (p.options().companyName() != null) req.setCompanyName(p.options().companyName());
                if (p.options().report() != null) req.readReport(p.options().report());
            }
            req.setEsbToken(tech.token());
            req.setChannel(tech.app() ? "APP" : TaskService.CHANNEL_KEFU);
            req.setLinkGroup(group.isEmpty() ? null : group);
            String taskId = launch(req, points, (id, why) -> "技师签收失败，模拟任务 " + id + " 已停下，订单停在「已调度」：" + why
                    + (why.contains("执行中的任务") ? "（" + tech.name() + " 在平台上还挂着别的单，先把那单跑完、取消或空驶）" : ""));
            String flowStop = autoFlow ? p.flowStop() : null;
            // 停在中途时预计时长按那一步的进度算
            int minutes = minutes(points.size(), autoFlow ? p.flowShare() : 1.0, p.intervalSeconds());
            startedNotes(done, "模拟任务", taskId, route.destAddress(), flowStop, minutes);
            return new Result(taskId, workId, tech.name(), points.size(),
                    route.km(), minutes, route.random(), autoFlow, photos, done);
        } catch (RuntimeException e) {
            String prefix = done.isEmpty() ? "" : "已完成：" + String.join("；", done) + "。";
            if (e instanceof TechBannedException b) {
                throw new TechBannedException(prefix + "失败：" + b.tech.name() + " 调度不了，" + e.getMessage(), b.tech, done, e);
            }
            throw new IllegalStateException(prefix + "失败：" + e.getMessage(), e);
        }
    }

    // ── 小工具 ──────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    /**
     * 这单当前有效的救援任务。任务状态 40 / 44 是已取消 / 已结束——取消救援任务（cancel_task）后再派，列表里会同时有
     * 旧的已取消任务和新任务，拿旧的去签收平台回「[10002] 任务已取消，请刷新列表」（2026-11-30 实测）。
     */
    Map<String, Object> firstRescueTask(String caseId) {
        ApiResponse<Object> resp = orders.queryRescueTaskListByCaseId(caseId);
        if (resp.getCode() != 200) return null;
        for (Object row : RescueAgentTools.rowsOf(resp.getData())) {
            if (!(row instanceof Map<?, ?> m)) continue;
            Integer st = intOrNull(m.get("taskStatus"));
            if (st != null && (st == 40 || st == 44)) continue;
            return (Map<String, Object>) m;
        }
        return null;
    }

    /**
     * 救援车 {vehId, vehNo}：优先用平台任务上实际调度的 dispatchVehId / dispatchVehNo，
     * 没有（没取到任务、调度没带车）就退回计划里的 vehId、车牌留空——不再拿订单里客户车的车牌充数。
     */
    static String[] dispatchedVehicle(Map<String, Object> task, String plannedVehId) {
        String id = task == null ? "" : Objects.toString(task.get("dispatchVehId"), "").trim();
        String no = task == null ? "" : Objects.toString(task.get("dispatchVehNo"), "").trim();
        if (id.isEmpty() || "0".equals(id)) {
            id = plannedVehId == null ? "" : plannedVehId.trim();
            no = "";
        }
        return new String[]{id, no};
    }

    /** 与前端 fetchWorkId 同一套字段兜底 */
    static String workIdOf(Map<String, Object> task) {
        for (String k : List.of("rescueTaskId", "taskId", "workId", "id")) {
            Object v = task.get(k);
            if (v != null && !String.valueOf(v).isBlank()) return String.valueOf(v);
        }
        return "";
    }

    static int statusOf(Map<String, Object> order) {
        Integer s = intOrNull(order.get("caseStatus"));
        return s == null ? -1 : s;
    }

    static AmapService.Point point(Object lon, Object lat) {
        String x = str(lon);
        String y = str(lat);
        if (x.isEmpty() || y.isEmpty()) return null;
        try {
            double lo = Double.parseDouble(x);
            double la = Double.parseDouble(y);
            if (lo == 0 || la == 0) return null;
        } catch (NumberFormatException e) {
            return null;
        }
        return new AmapService.Point(x, y);
    }

    static Integer intOrNull(Object v) {
        if (v instanceof Number n) return n.intValue();
        if (v == null) return null;
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    static <T> T unwrap(ApiResponse<T> resp, String what) {
        if (resp == null) throw new IllegalStateException(what + "无响应");
        if (resp.getCode() != 200) throw new IllegalStateException(what + "失败：" + resp.getMsg());
        return resp.getData();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
