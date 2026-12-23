package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.service.TaskService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static com.rescue.agent.ToolSupport.bool;
import static com.rescue.agent.ToolSupport.boolArg;
import static com.rescue.agent.ToolSupport.clamp;
import static com.rescue.agent.ToolSupport.enumOf;
import static com.rescue.agent.ToolSupport.intArg;
import static com.rescue.agent.ToolSupport.integer;
import static com.rescue.agent.ToolSupport.maxRouteKm;
import static com.rescue.agent.ToolSupport.numArg;
import static com.rescue.agent.ToolSupport.number;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;

/** 单张订单的 GPS 模拟：启动、停在中途的接着走 */
class SimulationTools extends ToolFamily {

    private final TaskService taskService;
    private final OrderSimulation simulation;
    private final ReportFiling reportFiling;
    private final OrderResume resume;
    private final TechBusy techBusy;

    SimulationTools(ExternalOrderController orders, TaskService taskService, OrderSimulation simulation,
                    ReportFiling reportFiling, OrderResume resume, TechBusy techBusy) {
        super(orders);
        this.taskService = taskService;
        this.simulation = simulation;
        this.reportFiling = reportFiling;
        this.resume = resume;
        this.techBusy = techBusy;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

        Map<String, Object> simProps = new LinkedHashMap<>();
        simProps.put("caseId", str("订单号 caseId 或外部单号/报案号（如 HGDD2612010001）"));
        simProps.put("tech", str("技师：hu=胡伟、chen=陈123456（有 App 账号）；也可以写救援公司 1057 里别的技师姓名（如 技师王、岳京礼、张林林），"
                + "他们没有 App 账号，签收 / 到达 / 开始 / 完成由客服账号代点；别的救援公司配了 App 账号的技师按姓名或账号写"
                + "（如 达达 / dd@1035、黄万 / diaodu@1035、测试技师 / jishiceshi@1030、ddd / dd@1030），派单时自动派到他所属的公司，不用填 rescueOrgId。"
                + "不填自动挑 1057 空闲的（先胡伟 / 陈，都被占就换别人）。订单已调度给某位技师时只能用他"));
        simProps.put("speedKmh", number("车速 km/h，默认 60（10~120）"));
        simProps.put("intervalSeconds", integer("GPS 上报间隔秒，默认 10（5~120）"));
        simProps.put("autoTechnicianFlow", bool("是否自动走 签收→到达→开始→完成，默认 true"));
        simProps.put("uploadPhotos", bool("救援过程中是否分步上传照片（需自动技师流程），默认 true"));
        simProps.put("randomDestKm", number("订单没有目的地（搭电/换胎等）时随机终点的驾车里程 km，默认 5；用户指定公里数用 maxRouteKm"));
        simProps.put("maxRouteKm", number("只跑前 N km（用户说「跑 3 公里 / 只跑 N 公里 / 路线短一点」时填）：有目的地的单轨迹在 N km 处截断、技师流程压在这段里走完，平台上的目的地不改；没目的地的单直接按 N km 找随机终点。不填 = 跑全程"));
        simProps.put("rescueOrgId", integer("订单未派单时派给哪家救援机构，默认 1057"));
        simProps.put("reportScene", str("跑的过程中自动报备：平台报备场景名或关键词（如「客户等不及」），不报就别传"));
        simProps.put("reportAt", enumOf("走到哪一步时报备，默认 arrived 到达", "signed", "arrived", "started", "completed"));
        simProps.put("reportRemark", str("报备内容（文本说明类场景），不传自动写一句"));
        simProps.put("reportBookTime", str("预约时间类场景的时间 yyyy-MM-dd HH:mm"));
        simProps.put("reportAmount", number("补贴类场景的金额（元）"));
        simProps.put("stopAfter", enumOf("走到哪一步就停：dispatched 只派单调度、不启动模拟；signed 技师签收；arrived 技师到达；"
                + "started 开始救援；completed 走完全程（默认）。停在中途时订单就留在那一步，技师在平台上仍挂着这单",
                "dispatched", "signed", "arrived", "started", "completed"));
        list.add(new AgentTool("simulate_order",
                "给一单跑完整的 GPS 模拟（写操作，需用户确认）：按需派单给救援机构、调度技师（救援项目保持订单原项目）、"
                        + "规划驾车路线（没有目的地就随机一个终点，只用于轨迹）、启动模拟任务并自动走技师流程。"
                        + "caseId 支持 13 位平台单号或外部单号/报案号（自动反查）。调用后只做预检并返回待确认说明，用户确认后才执行。",
                schema(simProps, "caseId"), true,
                args -> {
                    OrderSimulation.Params first = new OrderSimulation.Params(
                            requireCaseId(args, "caseId"),
                            strArg(args, "tech", null),
                            args.get("rescueOrgId") == null ? null : intArg(args, "rescueOrgId", 1057),
                            clamp(numArg(args, "speedKmh", 60), 10, 120),
                            (int) clamp(intArg(args, "intervalSeconds", 10), 5, 120),
                            clamp(numArg(args, "randomDestKm", 5), 0.5, 50),
                            boolArg(args, "autoTechnicianFlow", true),
                            boolArg(args, "uploadPhotos", true),
                            20,
                            OrderSimulation.normalizeStop(strArg(args, "stopAfter", null)),
                            maxRouteKm(args));
                    // 技师占用要扫订单，和路线规划同时跑
                    CompletableFuture<Void> scan = first.autoTechnicianFlow() && !first.dispatchOnly()
                            ? techBusy.prefetch(14) : CompletableFuture.completedFuture(null);
                    OrderSimulation.Plan planned = simulation.plan(first);
                    scan.join();
                    OrderSimulation.Plan plan = swapBusyTech(planned);
                    OrderSimulation.Params params = plan.params();
                    // 技师在平台上被别的单占着（本系统可能查不到）：签收必然失败，派单前就拦下
                    if (params.autoTechnicianFlow() && !params.dispatchOnly()) {
                        // 同一小鹏工单的单不算占用：需求要求同一技师同时做几个项目
                        Set<String> group = simulation.sameGroup(plan.order(), params.caseId());
                        List<TechBusy.Holding> held = techBusy.blockingFor(plan.tech().jisId(), 14).stream()
                                .filter(h -> !h.caseId().equals(params.caseId()) && !group.contains(h.caseId())).toList();
                        if (!held.isEmpty()) {
                            TechBusy.Holding h = held.get(0);
                            throw new IllegalStateException(plan.tech().name() + " 在平台上被 " + h.caseId() + "（" + h.caseStatusName()
                                    + "，任务" + h.taskStatusName() + "）占着，签收不了新单。先把那单处理掉：没到达用 cancel_task 撤回，"
                                    + "已到达用 empty_run 空驶或 retract_order 收回订单，或换一位技师");
                        }
                    }
                    // 跑的过程中自动报备：预览时就把场景 / 录入值定下来，走到那一步再提交
                    String reportScene = strArg(args, "reportScene", null);
                    ReportFiling.Plan report = null;
                    String reportAt = null;
                    String summary = plan.summary();
                    if (reportScene != null) {
                        if (!params.autoTechnicianFlow() || params.dispatchOnly()) {
                            throw new IllegalArgumentException("过程中报备要跟着自动技师流程走，只派单 / 不走技师流程时请单独用 submit_report");
                        }
                        reportAt = strArg(args, "reportAt", "arrived");
                        int reportStep = switch (reportAt) {
                            case "signed" -> 1;
                            case "arrived" -> 2;
                            case "started" -> 3;
                            case "completed" -> 4;
                            default -> throw new IllegalArgumentException("reportAt 只能是 signed / arrived / started / completed");
                        };
                        String stop = params.flowStop();
                        int stopStep = stop == null ? 4 : switch (stop) { case "signed" -> 1; case "arrived" -> 2; default -> 3; };
                        if (reportStep > stopStep) throw new IllegalArgumentException("报备在「" + reportAt + "」，但模拟停在「" + stop + "」之前就结束了");
                        report = reportFiling.plan(new ReportFiling.Params(params.caseId(), reportScene, null,
                                        strArg(args, "reportRemark", null), strArg(args, "reportBookTime", null),
                                        args.get("reportAmount") == null ? null : numArg(args, "reportAmount", 0), null, null),
                                plan.needAssign() ? plan.rescueOrgId() : null);
                        summary += "\n· 走到「" + Map.of("signed", "签收", "arrived", "到达", "started", "开始", "completed", "完成").get(reportAt)
                                + "」时自动报备：\n    " + report.summary().replace("\n", "\n    ");
                    }
                    ReportFiling.Plan reportPlan = report;
                    String stage = reportAt;
                    boolean named = first.tech() != null;
                    if (!named && plan.needDispatch()) {
                        summary += "\n· 技师要是因违规被平台禁止接单，自动换同公司下一位空闲的";
                    }
                    // 执行时用确认卡上那条路线（随机终点不重抽）
                    return new PendingActions.Proposal("模拟订单 " + params.caseId(), summary, () -> {
                        OrderSimulation.Result r = named ? runNamed(plan)
                                : simulation.runSwapping(params, plan.route(), tried -> freeTechs(plan, tried).findFirst().orElse(null));
                        if (reportPlan == null) return r;
                        List<String> done = new ArrayList<>(r.done());
                        if (r.taskId() != null && r.autoTechnicianFlow()) {
                            taskService.onStage(r.taskId(), stage, ReportStageHook.KIND, ReportStageHook.payload(reportPlan));
                            done.add("已设好：走到「" + stage + "」时报备「" + reportPlan.scene().sceneName() + "」，结果看进度卡");
                        } else {
                            done.add("⚠ 没开成自动技师流程，过程中报备不会触发；需要的话单独用 submit_report");
                        }
                        return new OrderSimulation.Result(r.taskId(), r.workId(), r.techName(), r.totalPoints(), r.routeKm(),
                                r.estimatedMinutes(), r.randomDestination(), r.autoTechnicianFlow(), r.uploadPhotos(), done);
                    });
                }));

        list.add(new AgentTool("resume_order",
                "续跑（写操作，需用户确认）：本系统模拟停在中途的单（停在签收 / 到达 / 开始，或中途某一步失败）接着往下走，"
                        + "用同一个模拟任务、派单技师自己的账号，剩下的路线接着报、步骤照常触发、照片照常传。默认走到完成。",
                schema(Map.of(
                        "caseId", str("订单号或外部单号"),
                        "stopAfter", enumOf("这次走到哪停：signed 签收 / arrived 到达 / started 开始 / completed 完成（默认）",
                                "signed", "arrived", "started", "completed")), "caseId"), true,
                args -> {
                    OrderResume.Plan plan = resume.plan(requireCaseId(args, "caseId"), strArg(args, "stopAfter", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> resume.run(plan));
                }));

        return list;
    }

    /**
     * 没点名技师、默认挑的那位在平台上被别的单占着（本系统查不到的那种）：换一位本地和平台上都空着的技师，
     * 先胡伟 / 陈，再救援公司里其他技师（客服代点）。点名了、已调度的单、只派单 / 不走技师流程的都不换。
     */
    OrderSimulation.Plan swapBusyTech(OrderSimulation.Plan plan) {
        OrderSimulation.Params p = plan.params();
        if (p.tech() != null || !plan.needDispatch() || !p.autoTechnicianFlow() || p.dispatchOnly()) return plan;
        Set<String> group = simulation.sameGroup(plan.order(), p.caseId());
        if (blockers(plan.tech().jisId(), p.caseId()).stream().allMatch(h -> group.contains(h.caseId()))) return plan;
        for (OrderSimulation.Tech t : freeTechs(plan, Set.of(plan.tech().jisId())).toList()) {
            OrderSimulation.Plan swapped = simulation.check(p.withTech(t.key())).withRoute(plan.route());
            TechBusy.Holding h = blockers(plan.tech().jisId(), p.caseId()).get(0);
            swapped.warnings().add(0, plan.tech().name() + " 在平台上被 " + h.caseId() + " 占着，自动换成 " + t.name());
            return swapped;
        }
        return plan; // 都被占：照常走下面的拦截，报出原因
    }

    /** 同公司里能接这单的其他技师：没试过、没被平台禁止接单、本系统和平台上都没活（按需逐个查，用几个查几个） */
    private Stream<OrderSimulation.Tech> freeTechs(OrderSimulation.Plan plan, Set<String> tried) {
        boolean flow = plan.params().autoTechnicianFlow() && !plan.params().dispatchOnly();
        return simulation.candidatesFor(plan.rescueOrgId()).stream()
                .filter(t -> !tried.contains(t.jisId()) && !simulation.isBanned(t.jisId()))
                .filter(t -> taskService.activeTaskIds(null, t.jisId()).isEmpty())
                .filter(t -> !flow || blockers(t.jisId(), plan.params().caseId()).isEmpty());
    }

    /** 用户点名的技师不擅自换：被禁止接单就报错，顺带说同公司还有谁空着 */
    private OrderSimulation.Result runNamed(OrderSimulation.Plan plan) {
        try {
            return simulation.run(plan.params(), plan.route());
        } catch (OrderSimulation.TechBannedException e) {
            List<String> free = List.of();
            try {
                free = freeTechs(plan, Set.of(e.tech.jisId())).limit(3).map(OrderSimulation.Tech::name).toList();
            } catch (RuntimeException ignored) {
                // 查不到人选不影响报原来的错
            }
            throw new IllegalStateException(e.getMessage() + (free.isEmpty() ? "（同公司没有查到别的空闲技师）"
                    : "。你点名了 " + e.tech.name() + "，没有自动换人；同公司现在空闲的：" + String.join("、", free) + "，要换就说换谁"), e);
        }
    }

    private List<TechBusy.Holding> blockers(String jisId, String caseId) {
        return techBusy.blockingFor(jisId, 14).stream().filter(h -> !h.caseId().equals(caseId)).toList();
    }
}
