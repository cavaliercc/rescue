package com.rescue.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.ProblemReportCfgController;
import com.rescue.controller.ReportController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.ReportSimulationService;
import com.rescue.service.TaskService;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 给大模型的工具。只读的直接执行；写操作（{@code write=true}）的 handler 只做预检并返回
 * {@link PendingActions.Proposal}，用户在页面上确认后才执行。
 * 只读工具直接调现有 controller / service 的 Java 方法（不绕 HTTP），
 * 所以坐席 token 的自动补齐、401 重登、手动令牌这些逻辑和页面上一模一样。
 * 返回值都先 {@link #compact} 去掉空字段，省模型的上下文。
 */
@Component
public class RescueAgentTools {

    /** 订单列表每行只留这些，整行太长（一页 20 单就能把上下文吃满） */
    private static final List<String> ORDER_ROW_FIELDS = List.of(
            "caseId", "caseStatus", "caseStatusName", "caseReptTime", "caseFromOrgId", "caseFromOrgName",
            "rescueType", "rescueCategory", "rescueCategoryName", "rescueCityName", "rescueAddress",
            "expdestAddress", "vehNo", "userName");

    private static final List<String> TASK_FIELDS = List.of(
            "taskId", "caseId", "state", "channel", "progress", "reportedCount", "totalPoints", "remainingTime",
            "lastReportTime", "lastReportSuccess", "lastReportMsg", "autoTechnicianFlow",
            "signed", "arrived", "started", "completed", "uploadPhotos", "photoMessage", "vehPositionNote",
            "reportEnabled", "reportMessage", "reportDone", "reportReply", "reportPlatformResult");

    private final ExternalOrderController orders;
    private final ExternalAuthController auth;
    private final TaskService taskService;
    private final ReportController reports;
    private final ProblemReportCfgController reportCfg;
    private final ReportSimulationService reportSimulation;
    private final OrderSimulation simulation;
    private final OrderCreation creation;
    private final BatchSimulation batches;
    private final ReportFiling reportFiling;
    private final ActionLog actionLog;
    private final OrderResume resume;
    private final OrderClosing closing;
    private final TechBusy techBusy;
    private final OrderDispatch dispatch;
    private final OrderOperations operations;
    private final OrderAudit audit;
    private final OrderCheck check;
    private final OrderDuty duty;
    private final OrderRespond respond;
    private final ObjectMapper mapper;

    public RescueAgentTools(ExternalOrderController orders,
                            ExternalAuthController auth,
                            TaskService taskService,
                            ReportController reports,
                            ProblemReportCfgController reportCfg,
                            ReportSimulationService reportSimulation,
                            OrderSimulation simulation,
                            OrderCreation creation,
                            BatchSimulation batches,
                            ReportFiling reportFiling,
                            ActionLog actionLog,
                            OrderResume resume,
                            OrderClosing closing,
                            TechBusy techBusy,
                            OrderDispatch dispatch,
                            OrderOperations operations,
                            OrderAudit audit,
                            OrderDuty duty,
                            OrderRespond respond,
                            ObjectMapper mapper) {
        this.orders = orders;
        this.auth = auth;
        this.taskService = taskService;
        this.reports = reports;
        this.reportCfg = reportCfg;
        this.reportSimulation = reportSimulation;
        this.simulation = simulation;
        this.creation = creation;
        this.batches = batches;
        this.reportFiling = reportFiling;
        this.actionLog = actionLog;
        this.resume = resume;
        this.closing = closing;
        this.techBusy = techBusy;
        this.dispatch = dispatch;
        this.operations = operations;
        this.audit = audit;
        this.check = new OrderCheck(orders, taskService, audit);
        this.duty = duty;
        this.respond = respond;
        this.mapper = mapper;
    }

    /** 批量取消测试单；单测里可以不设（不设就不注册 cancel_orders） */
    private OrderBatchCancel batchCancel;
    private OrderSettlement settlement;
    private OrderCostAdjust costAdjust;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCostAdjust(OrderCostAdjust costAdjust) {
        this.costAdjust = costAdjust;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSettlement(OrderSettlement settlement) {
        this.settlement = settlement;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setBatchCancel(OrderBatchCancel batchCancel) {
        this.batchCancel = batchCancel;
    }

    /** 客户侧接口（催单 / 评价）；单测里可以不设（不设就不注册 urge_order / evaluate_order） */
    private OrderInsurer insurer;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInsurer(OrderInsurer insurer) {
        this.insurer = insurer;
    }

    /** 小鹏多项目拆单测试；单测里可以不设（不设就不注册 xpeng_create / xpeng_check） */
    private XpengOrders xpeng;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setXpeng(XpengOrders xpeng) {
        this.xpeng = xpeng;
    }

    /** 小鹏测试用例执行器；单测里可以不设（不设就不注册 xpeng_run_*） */
    private XpengCaseRunner xpengRunner;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setXpengRunner(XpengCaseRunner xpengRunner) {
        this.xpengRunner = xpengRunner;
    }

    /** H5 通道模拟；单测里可以不设（不设就不注册 h5_prepare / h5_start） */
    private OrderH5 h5;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setH5(OrderH5 h5) {
        this.h5 = h5;
    }

    public List<AgentTool> all() {
        List<AgentTool> list = new ArrayList<>();

        list.add(new AgentTool("platform_status",
                "检查本系统到 SOS 救援平台的网络是否连得通，以及坐席/报备账号的手动令牌状态。"
                        + "其它查平台的工具报超时、连不上时先调它确认。",
                schema(Map.of()), false,
                args -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("network", unwrap(orders.ping()));
                    out.put("manualToken", unwrap(auth.manualTokenStatus()));
                    return out;
                }));

        list.add(new AgentTool("query_order",
                "按订单号（13 位 caseId，也直接支持外部单号/报案号如 HGDD2612010001）查一单的详情：状态 caseStatus/caseStatusName、"
                        + "救援类型 rescueType（0 事故 1 故障）、救援项目 rescueCategory、来源机构 caseFromOrgId、"
                        + "救援地址与坐标、目的地；同时查它的救援任务（workId = 救援任务号，dispatchJisId = 已派技师）。",
                schema(Map.of("caseId", str("订单号 caseId 或外部单号/报案号")), "caseId"), false,
                args -> {
                    String caseId = requireCaseId(args, "caseId");
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("order", compact(unwrap(orders.queryOrder(caseId))));
                    try {
                        out.put("rescueTasks", compact(unwrap(orders.queryRescueTaskListByCaseId(caseId))));
                    } catch (RuntimeException e) {
                        out.put("rescueTasksError", e.getMessage());
                    }
                    return out;
                }));

        list.add(new AgentTool("find_orders_by_key",
                "按客户订单号 / 报案号这类外部单号反查平台订单号（caseId）。",
                schema(Map.of("key", str("客户订单号或关键字")), "key"), false,
                args -> compact(unwrap(orders.queryCaseIdListByKey(requireStr(args, "key"))))));

        OrderList orderList = new OrderList(orders, ORDER_ROW_FIELDS);
        list.add(new AgentTool("list_orders",
                "按报案日期范围分页列出平台订单（每行只含订单号、状态、来源、项目、城市、地址、车牌、车主），可按状态、来源筛选。"
                        + "日期格式 yyyy-MM-dd，不给就是今天。total 是范围内总单数；带 statuses 时会翻完整个范围再筛，matched 是符合的总数、"
                        + "byStatus 是各状态单数——直接用这些数字，不要自己一页页数。只问数量（今天多少单、各状态多少）时设 countOnly。",
                schema(Map.of(
                        "beginDate", str("开始日期 yyyy-MM-dd"),
                        "endDate", str("结束日期 yyyy-MM-dd"),
                        "statuses", Map.of("type", "array", "items", Map.of("type", "integer"),
                                "description", "只要这些状态的单（状态码）：0 未派单，10 已派单，20 供应商已签收，22 供应商已调度，25 救援中，36 已完成，38 空驶，40 已取消。"
                                        + "「还没派」= [0]；「没跑完 / 进行中」= [0,10,20,22,25]"),
                        "caseFromOrgId", integer("只看这个来源机构（客户）的单"),
                        "countOnly", bool("只要各状态的单数，不列订单，默认 false"),
                        "page", integer("页码，从 1 开始，默认 1"),
                        "pageSize", integer("每页条数，默认 20，最多 50"))), false,
                args -> orderList.run(new OrderList.Query(strArg(args, "beginDate", null), strArg(args, "endDate", null),
                        args.get("caseFromOrgId") == null ? null : (Integer) intArg(args, "caseFromOrgId", 0),
                        OrderList.statuses(stringList(args.get("statuses"))), boolArg(args, "countOnly", false),
                        Math.max(1, intArg(args, "page", 1)), Math.min(50, Math.max(1, intArg(args, "pageSize", 20)))))));

        list.add(new AgentTool("task_status",
                "查 GPS 模拟任务的状态。给 taskId（TASK_xxx）或 workId 查单个；不给就列出所有进行中的任务。"
                        + "state: idle/running/paused/stopped/completed；signed/arrived/started/completed 是技师签收/到达/开始/完成是否已触发；"
                        + "progress 是路线进度百分比。",
                schema(Map.of("taskId", str("任务号 TASK_xxx 或救援任务号 workId，可不填"))), false,
                args -> {
                    String id = strArg(args, "taskId", null);
                    if (id != null) return pick(mapper.convertValue(taskService.getStatus(id), Map.class), TASK_FIELDS);
                    List<Object> out = new ArrayList<>();
                    for (TaskService.TaskStatus s : taskService.getAllStatus()) {
                        out.add(pick(mapper.convertValue(s, Map.class), TASK_FIELDS));
                    }
                    return out;
                }));

        list.add(new AgentTool("check_order",
                "跑完自动核对（只读）：一次查完平台订单状态、本系统这单最近一次模拟（走到哪一步、GPS 点数和上报失败次数、技师流程报错）、"
                        + "平台案件附件（有效照片张数、缺哪些必拍照片），给出 verdict（正常 / 有问题 / 还在跑）和 problems 清单。"
                        + "按设定停在中途的不算问题。用户说「检查 / 核对一下这单」「跑得对不对」「照片传齐没」时用它，不要自己拼 query_order + task_status。"
                        + "多单（如刚批量模拟的那批）一次调用：caseIds 列出全部单号，返回汇总 + 每单结论和问题。",
                schema(Map.of(
                        "caseId", str("订单号或外部单号（一单时用）"),
                        "caseIds", Map.of("type", "array", "items", Map.of("type", "string"),
                                "description", "多单一起核对时的全部单号，最多 " + OrderCheck.MAX_BATCH + " 单"))), false,
                args -> {
                    List<String> ids = new ArrayList<>();
                    for (String raw : stringList(args.get("caseIds"))) ids.add(resolveCaseId(raw));
                    if (args.get("caseId") != null) ids.add(0, requireCaseId(args, "caseId"));
                    ids = ids.stream().distinct().toList();
                    if (ids.size() > 1) return check.checkMany(ids);
                    return check.check(ids.isEmpty() ? requireCaseId(args, "caseId") : ids.get(0));
                }));

        list.add(new AgentTool("task_logs",
                "查某个模拟任务的 GPS 位置上报历史（分页，最新在前）。",
                schema(Map.of(
                        "taskId", str("任务号或 workId"),
                        "page", integer("页码，默认 1"),
                        "limit", integer("每页条数，默认 20，最多 50")), "taskId"), false,
                args -> compact(taskService.getLogs(requireStr(args, "taskId"),
                        Math.max(1, intArg(args, "page", 1)),
                        Math.min(50, Math.max(1, intArg(args, "limit", 20)))))));

        list.add(new AgentTool("list_customers",
                "列出平台客户名录（订单来源机构，companyId 即建单用的 caseFromOrgId）。可按名称或编号过滤。",
                schema(Map.of("keyword", str("按名称/简称/编号过滤，可不填"))), false,
                args -> {
                    String kw = strArg(args, "keyword", null);
                    List<Map<String, Object>> all = unwrap(reports.customers());
                    if (kw == null) return all;
                    List<Map<String, Object>> hit = new ArrayList<>();
                    for (Map<String, Object> c : all) {
                        String text = c.get("companyId") + " " + c.get("companyName") + " " + c.get("shortName");
                        if (text.contains(kw)) hit.add(c);
                    }
                    return hit;
                }));

        list.add(new AgentTool("list_platform_report_scenes",
                "查平台上对某个客户 + 服务类型生效的问题报备配置（分类 → 场景 → 客户分支，含录入类型 typeInCategory）。",
                schema(Map.of(
                        "companyId", str("客户编号（订单的 caseFromOrgId），如 1069"),
                        "rescueType", integer("服务类型：0 事故，1 故障")), "companyId", "rescueType"), false,
                args -> compact(unwrap(reportCfg.appCategories(requireStr(args, "companyId"),
                        intArg(args, "rescueType", 1))))));

        list.add(new AgentTool("list_report_records",
                "查本系统的模拟报备记录（本地规则模拟的结果 + 同步到平台的结果 platformResult）。",
                schema(Map.of(
                        "caseId", str("按订单号过滤，可不填"),
                        "page", integer("页码，默认 1"),
                        "limit", integer("每页条数，默认 20，最多 50"))), false,
                args -> compact(reportSimulation.listRecords(strArg(args, "caseId", null), null, null,
                        Math.max(1, intArg(args, "page", 1)),
                        Math.min(50, Math.max(1, intArg(args, "limit", 20)))))));

        // ── 写操作：先预检，确认后执行 ─────────────────────────────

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
                    java.util.concurrent.CompletableFuture<Void> scan = first.autoTechnicianFlow() && !first.dispatchOnly()
                            ? techBusy.prefetch(14) : java.util.concurrent.CompletableFuture.completedFuture(null);
                    OrderSimulation.Plan planned = simulation.plan(first);
                    scan.join();
                    OrderSimulation.Plan plan = swapBusyTech(planned);
                    OrderSimulation.Params params = plan.params();
                    // 技师在平台上被别的单占着（本系统可能查不到）：签收必然失败，派单前就拦下
                    if (params.autoTechnicianFlow() && !params.dispatchOnly()) {
                        // 同一小鹏工单的单不算占用：需求要求同一技师同时做几个项目
                        java.util.Set<String> group = simulation.sameGroup(plan.order(), params.caseId());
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

        if (xpeng != null) {
            Map<String, Object> xpProps = new LinkedHashMap<>();
            xpProps.put("categories", Map.of("type", "array", "items", Map.of("type", "string"),
                    "description", "报案项目（编号或名称），如 [\"拖车\",\"搭电\"]、[1,3]；一单最多 5 个"));
            xpProps.put("city", str("救援地址所在地市，默认广州（需求只对广州拆单；别的城市用来测「不拆」）"));
            xpProps.put("count", integer("下几单（几张小鹏工单，每张各自拆单），1~" + XpengOrders.MAX_COUNT
                    + "，默认 1。项目相同的多单一次调用填 count，不要重复调用本工具"));
            xpProps.put("workId", str("小鹏工单号，默认自动生成 test_日期_时间；测重复推送时填同一个（只能配 count=1）"));
            xpProps.put("carCover", bool("是否需要车衣，默认 false"));
            list.add(new AgentTool("xpeng_create",
                    "用小鹏的报案接口下单（写操作，需用户确认）：测「小鹏广州多项目按项目拆单」。随机广州地址、车牌、车架号、车主，"
                            + "rescueTypeList 带多个项目；提交后按 workId 回查平台生成了几张单并核对是否按项目拆开。"
                            + "用户说「小鹏下单 / 小鹏报案 / 拆单测试」时用它，不要用 create_orders（那是滴滴渠道，不会拆单）。",
                    schema(xpProps, "categories"), true,
                    args -> {
                        List<Integer> cats = new ArrayList<>();
                        for (String raw : stringList(args.get("categories"))) {
                            Integer c = OrderMock.categoryOf(raw);
                            if (c == null) throw new IllegalArgumentException("不认识的救援项目「" + raw + "」");
                            cats.add(c);
                        }
                        XpengOrders.Params xp = new XpengOrders.Params(strArg(args, "city", null), cats,
                                strArg(args, "workId", null), boolArg(args, "carCover", false), 10);
                        int count = intArg(args, "count", 1);
                        if (count != 1) {
                            XpengOrders.Batch batch = xpeng.planMany(xp, count);
                            return new PendingActions.Proposal(batch.title(), batch.summary(), () -> xpeng.runMany(batch));
                        }
                        XpengOrders.Plan plan = xpeng.plan(xp);
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> xpeng.run(plan));
                    }));
            Map<String, Object> xcProps = new LinkedHashMap<>();
            xcProps.put("workId", str("小鹏工单号（如 test_20261206_101500），或组里任一 13 位订单号"));
            xcProps.put("expectCategories", Map.of("type", "array", "items", Map.of("type", "string"),
                    "description", "可选：报了哪些项目（编号或名称），用来核对拆单；本系统刚下的单不用填"));
            list.add(new AgentTool("xpeng_check",
                    "核对一张小鹏工单拆出的一组订单（只读）：是否按项目拆开、各项目派给了哪家救援公司 / 哪位技师、"
                            + "同一技师名下几张单的签收 / 到达是否一致（联动有没有生效），以及本系统模拟时记下的联动探测结果。"
                            + "用户说「核对这组小鹏单 / 看看联动生效没 / 拆单对不对」时用它。",
                    schema(xcProps, "workId"), false,
                    args -> {
                        List<Integer> expect = new ArrayList<>();
                        for (String raw : stringList(args.get("expectCategories"))) {
                            Integer c = OrderMock.categoryOf(raw);
                            if (c == null) throw new IllegalArgumentException("不认识的救援项目「" + raw + "」");
                            expect.add(c);
                        }
                        return xpeng.check(requireStr(args, "workId"), expect.isEmpty() ? null : expect);
                    }));
            Map<String, Object> xuProps = new LinkedHashMap<>();
            xuProps.put("workId", str("小鹏工单号，或组里任一 13 位订单号"));
            xuProps.put("mainCategory", str("可选：变更后的报案项目（编号或名称）；不填沿用原来的"));
            xuProps.put("appendCategories", Map.of("type", "array", "items", Map.of("type", "string"),
                    "description", "变更后的附加项目（编号或名称），如 [\"搭电\",\"地库\"]；这是变更后的完整附加项目，不是只写新增的；去掉全部附加项目传 []；"
                            + "只改地址、项目不动时不要传"));
            xuProps.put("address", str("可选：新的救援地址（中文，越详细越好，如「广州市天河区天河路385号」），用户要改救援地址时填；"
                    + "会用高德转成经纬度，项目不传就保持原样"));
            list.add(new AgentTool("xpeng_update",
                    "用小鹏的变更接口（updateRescue）改一张小鹏工单的项目和 / 或救援地址（写操作，需用户确认）：测「变更项目后新项目生成新订单、"
                            + "去掉的项目不自动取消」，或「改救援地址后这组订单的地址是否一起变」。车辆 / 车主照这组原单；"
                            + "提交后回查新增了哪几张单、原单有没有被动，改了地址的逐单回查地址。"
                            + "用户说「小鹏变更项目 / 小鹏加项目 / 小鹏改项目 / 小鹏改救援地址」时用它；平台侧改单个订单的服务项目才用 update_rescue_category。",
                    schema(xuProps, "workId"), true,
                    args -> {
                        Integer main = null;
                        String rawMain = strArg(args, "mainCategory", null);
                        if (rawMain != null && !rawMain.isBlank()) {
                            main = OrderMock.categoryOf(rawMain);
                            if (main == null) throw new IllegalArgumentException("不认识的救援项目「" + rawMain + "」");
                        }
                        List<Integer> append = null; // 没传 = 附加项目不变（只改地址）
                        if (args.containsKey("appendCategories") && args.get("appendCategories") != null) {
                            append = new ArrayList<>();
                            for (String raw : stringList(args.get("appendCategories"))) {
                                Integer c = OrderMock.categoryOf(raw);
                                if (c == null) throw new IllegalArgumentException("不认识的救援项目「" + raw + "」");
                                append.add(c);
                            }
                        }
                        XpengOrders.UpdatePlan plan = xpeng.planUpdate(requireStr(args, "workId"), main, append,
                                strArg(args, "address", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> xpeng.runUpdate(plan));
                    }));
            list.add(new AgentTool("xpeng_cancel",
                    "用小鹏的取消接口（cancelRescue）取消整张小鹏工单（写操作，需用户确认）：模拟小鹏侧撤单，提交后回查这组订单是否都变成已取消。"
                            + "用户说「小鹏取消 / 小鹏撤单 / 把这组小鹏单取消」时用它；只取消组里某一张单（客服人工取消）用 cancel_order。",
                    schema(Map.of(
                            "workId", str("小鹏工单号，或组里任一 13 位订单号"),
                            "reason", str("取消原因代码，默认 \"1\"（其他取值还没拿到）")), "workId"), true,
                    args -> {
                        XpengOrders.CancelPlan plan = xpeng.planCancel(requireStr(args, "workId"), strArg(args, "reason", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> xpeng.runCancel(plan));
                    }));
            list.add(new AgentTool("xpeng_urge",
                    "用小鹏的催单接口（insurerUrge）催一张小鹏工单（写操作，需用户确认）。用户说「小鹏催单 / 小鹏催一下」时用它。",
                    schema(Map.of(
                            "workId", str("小鹏工单号，或组里任一 13 位订单号"),
                            "content", str("催单内容，默认「请尽快安排救援」")), "workId"), true,
                    args -> {
                        XpengOrders.UrgePlan plan = xpeng.planUrge(requireStr(args, "workId"), strArg(args, "content", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> xpeng.runUrge(plan));
                    }));
        }

        if (xpengRunner != null) {
            list.add(new AgentTool("xpeng_run_cases",
                    "自动跑小鹏多项目拆单的测试用例（写操作，需用户确认）：后台按测试用例表里执行方式为「自动」的用例逐条执行"
                            + "（小鹏下单 / 变更 / 取消、派单、技师跑到某一步），按预期断言判通过 / 不通过 / 阻塞，带待澄清的记「待判定」；"
                            + "每条跑完自动取消建的单。用户说「自动跑小鹏用例 / 跑一下 XP-05 / 回归一下拆单用例」时用它。",
                    schema(Map.of("cases", str("要跑哪些：不填 = 全部自动用例；「明确」= 只跑不带待澄清的；"
                            + "或用例编号 / 前缀，逗号分隔，如 \"XP-05\"、\"XP-01-002, XP-09\"")), new String[0]), true,
                    args -> {
                        XpengCaseRunner.Plan plan = xpengRunner.plan(strArg(args, "cases", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(),
                                () -> xpengRunner.start(plan, AgentController.currentUser()));
                    }));
            list.add(new AgentTool("xpeng_run_status",
                    "查小鹏测试用例自动执行的进度和结果（只读）：每条用例的结论（通过 / 不通过 / 阻塞 / 待判定）和实际结果。"
                            + "用户问「小鹏用例跑得怎么样 / 哪些没过」时用它；不给 runId 看最近一批。",
                    schema(Map.of("runId", str("批次号（XPRUN_ 开头），不填 = 最近一批"),
                            "onlyProblems", bool("只看没通过的（不通过 / 阻塞 / 待判定），默认 false")), new String[0]), false,
                    args -> {
                        Map<String, Object> out = new LinkedHashMap<>(xpengRunner.status(strArg(args, "runId", null)));
                        if (boolArg(args, "onlyProblems", false) && out.get("cases") instanceof List<?> l) {
                            out.put("cases", l.stream().filter(c -> c instanceof Map<?, ?> m
                                    && !"通过".equals(m.get("verdict")) && !"未执行".equals(m.get("verdict"))).toList());
                        }
                        return out;
                    }));
            list.add(new AgentTool("xpeng_run_stop",
                    "停止正在跑的小鹏测试用例批次（写操作，需用户确认）：当前这条停在下一步并收尾（取消建的单），后面的不再执行。",
                    schema(Map.of("runId", str("批次号，不填 = 正在跑的那批")), new String[0]), true,
                    args -> new PendingActions.Proposal("停止小鹏用例批次", "当前这条停在下一步、取消建的单，后面的用例不再执行",
                            () -> xpengRunner.stop(strArg(args, "runId", null)))));
        }

        if (h5 != null) {
            list.add(new AgentTool("h5_prepare",
                    "H5 模拟第一步（写操作，需用户确认）：让技师走「技师 H5 页面」那条路（线下技师，不是 App）。没派单先派给救援机构 → "
                            + "改派成线下技师（executeFlag=3）→ 生成技师 H5 链接 → 给技师手机发短信验证码。签收要真实验证码，"
                            + "所以发完码要等用户把收到的码告诉你，再调 h5_start。30 分钟内再调一次只重发验证码。"
                            + "用户说「走 H5 / 用 H5 跑 / H5 模拟 / 线下技师」时用它，不要用 simulate_order。",
                    schema(Map.of(
                            "caseId", str("订单号或外部单号"),
                            "phone", str("技师手机号（收验证码的），默认 18912979138"),
                            "jisName", str("线下技师姓名，默认「H5测试技师」"),
                            "rescueOrgId", integer("未派单时派给哪家救援机构，默认 1057")), "caseId"), true,
                    args -> {
                        OrderH5.PreparePlan plan = h5.planPrepare(requireCaseId(args, "caseId"), strArg(args, "phone", null),
                                strArg(args, "jisName", null),
                                args.get("rescueOrgId") == null ? null : intArg(args, "rescueOrgId", 1057));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> h5.runPrepare(plan));
                    }));
            list.add(new AgentTool("h5_start",
                    "H5 模拟第二步（写操作，需用户确认）：用户把 h5_prepare 发出的短信验证码告诉你后调用。规划路线（没目的地就随机终点）→ "
                            + "以 H5 通道启动模拟：校验验证码 → 签收 → GPS 上报 → 到达 / 开始 / 完成自动走，照片按 H5 清单分步传。"
                            + "验证码错了 / 过期会报错并停掉任务，让用户 h5_prepare 重发。H5 任务不支持续跑（resume_order）。",
                    schema(Map.of(
                            "caseId", str("订单号或外部单号"),
                            "verifyCode", str("用户收到的短信验证码（4~8 位数字）"),
                            "speedKmh", integer("车速 km/h，默认 60（10~120）"),
                            "intervalSeconds", integer("GPS 上报间隔秒，默认 10（5~120）"),
                            "randomDestKm", number("订单没有目的地时随机终点的驾车里程 km，默认 5；用户指定公里数用 maxRouteKm"),
                            "maxRouteKm", number("只跑前 N km（用户说「跑 3 公里 / 只跑 N 公里 / 路线短一点」时填）：有目的地的单轨迹在 N km 处截断、技师流程压在这段里走完，平台上的目的地不改；没目的地的单直接按 N km 找随机终点。不填 = 跑全程"),
                            "uploadPhotos", bool("是否按 H5 清单分步传照片，默认 true"),
                            "stopAfter", enumOf("走到哪一步就停，默认 completed 走完", "signed", "arrived", "started", "completed")),
                            "caseId", "verifyCode"), true,
                    args -> {
                        OrderH5.StartPlan plan = h5.planStart(requireCaseId(args, "caseId"), strArg(args, "verifyCode", null),
                                (int) clamp(intArg(args, "speedKmh", 60), 10, 120),
                                (int) clamp(intArg(args, "intervalSeconds", 10), 5, 120),
                                clamp(numArg(args, "randomDestKm", 5), 0.5, 50),
                                maxRouteKm(args),
                                boolArg(args, "uploadPhotos", true),
                                OrderSimulation.normalizeStop(strArg(args, "stopAfter", null)));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> h5.runStart(plan));
                    }));
        }

        list.add(new AgentTool("dispatch_order",
                "派单 / 改派给救援公司、调度给技师（写操作，需用户确认），不跑模拟：平台的「人工派单」+「供应商人工调度」。"
                        + "已派给别家（如平台自动派的）可以改派；技师按这家公司在线且绑了车的技师姓名匹配（不限本系统的胡伟 / 陈），车辆一起带上。"
                        + "只说派单不说技师就只派单。已调度的单再给一位技师就是换技师（先撤回再调度，技师到达前才行）。"
                        + "多单派给同一家公司（如刚建的几单）一次调用、一张确认卡：caseIds 列出全部单号，不要逐单分多次调用。",
                schema(Map.of(
                        "caseId", str("订单号或外部单号（一单时用）"),
                        "caseIds", Map.of("type", "array", "items", Map.of("type", "string"),
                                "description", "多单一起派时的全部单号，最多 " + OrderDispatch.MAX_BATCH + " 单"),
                        "company", str("救援公司编号或名称（如 1057、鑫驰）；不传：未派单的派给本系统默认公司，已派单的保持原公司"),
                        "technician", str("技师姓名（如 胡伟、技师王），不传就只派单"))), true,
                args -> {
                    List<String> ids = new ArrayList<>();
                    for (String raw : stringList(args.get("caseIds"))) ids.add(resolveCaseId(raw));
                    if (args.get("caseId") != null) ids.add(0, requireCaseId(args, "caseId"));
                    ids = ids.stream().distinct().toList();
                    String company = strArg(args, "company", null);
                    String technician = strArg(args, "technician", null);
                    if (ids.size() > 1) {
                        OrderDispatch.Batch batch = dispatch.planMany(ids, company, technician);
                        return new PendingActions.Proposal(batch.title(), batch.summary(), () -> dispatch.runMany(batch));
                    }
                    OrderDispatch.Plan plan = dispatch.plan(ids.isEmpty() ? requireCaseId(args, "caseId") : ids.get(0), company, technician);
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> dispatch.run(plan));
                }));

        list.add(new AgentTool("cancel_task",
                "取消救援任务（写操作，需用户确认）：技师到达之前把已派的技师撤回，订单本身不取消、回到「供应商已签收」，之后可重新派技师 / 重新模拟。"
                        + "技师已到达后平台不让撤回，只能 empty_run。"
                        + "用来放出被一张单占着的技师。要整单取消用 cancel_order。会顺手停掉本系统这单还在跑的模拟任务。",
                schema(Map.of("caseId", str("订单号或外部单号")), "caseId"), true,
                args -> {
                    OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.CANCEL_TASK, requireCaseId(args, "caseId"), null, null);
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> closing.run(plan));
                }));

        list.add(new AgentTool("empty_run",
                "技师空驶（写操作，需用户确认）：客服介入把已调度 / 救援中的单标成技师空驶（平台「客服介入 → 空驶」），技师就此结束这单。"
                        + "会顺手停掉本系统这单还在跑的模拟任务。",
                schema(Map.of(
                        "caseId", str("订单号或外部单号"),
                        "reason", str("空驶原因编号或名称：1 用户取消（默认），2 用户离开，4 联系不上车主，6 车辆信息不符，7 事故车辆，"
                                + "8 被救援车辆在限行路段，9 搭电后车辆启动但无法行驶，10 无施救空间，11 救援不成功，"
                                + "12 工具不充分，13 搭电设备电量不足，5 其他"),
                        "remark", str("备注，不给自动写一句")), "caseId"), true,
                args -> {
                    OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.EMPTY, requireCaseId(args, "caseId"),
                            strArg(args, "reason", null), strArg(args, "remark", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> closing.run(plan));
                }));

        list.add(new AgentTool("cancel_order",
                "取消订单（写操作，需用户确认）：用客服账号在平台上整单取消（订单详情的「取消订单」），订单变「已取消」、这单结束，"
                        + "有救援任务的随订单结束、技师放出来；未派单 / 已派单 / 已调度 / 救援中都能取消，已完成 / 空驶 / 已取消的不行。"
                        + "用户说「取消订单 / 不要了 / 作废」时用它。想重来（订单回到未派单再跑）用 retract_order。"
                        + "会顺手停掉本系统这单还在跑的模拟任务。",
                schema(Map.of(
                        "caseId", str("订单号或外部单号"),
                        "reason", str("取消原因编号或名称：1 客户自解产生空驶费，2 等待时间长，3 无法施救，4 联系不上客户，"
                                + "5 重复报案（默认），6 费用问题，10 客户位置在管制路段，11 车辆类型无法施救，12 非正常路面无法施救"),
                        "subReason", str("子原因编号或名称（原因 1~5 才有）：1 客户自行解决 / 2 车辆恢复正常 / 3 暂时不需要；"
                                + "7 技师告知到达时间太长 / 8 联系太晚；11 交警管控路段 / 12 车身情况 / 13 非免费救援项目；"
                                + "16 无法接通 / 17 号码有误；20 其他平台重复录单 / 21 误操作（默认）。不给用默认"),
                        "remark", str("备注，不给自动写一句")), "caseId"), true,
                args -> {
                    OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.CANCEL_ORDER, requireCaseId(args, "caseId"),
                            strArg(args, "reason", null), strArg(args, "remark", null), strArg(args, "subReason", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> closing.run(plan));
                }));

        if (batchCancel != null) {
            Map<String, Object> bcProps = new LinkedHashMap<>();
            bcProps.put("caseIds", Map.of("type", "array", "items", Map.of("type", "string"),
                    "description", "要取消的订单号；给了就只看这些，不给按 source + 日期找"));
            bcProps.put("source", enumOf("不给 caseIds 时去哪找：agent = AI助手 create_orders 建的单（默认，不会碰别人的单）；"
                    + "platform = 平台订单列表按报案日期找（含多订单发起页等别处建的单，可配 caseFromOrgId）", "agent", "platform"));
            bcProps.put("beginDate", str("开始日期 yyyy-MM-dd，默认今天（北京时间）"));
            bcProps.put("endDate", str("结束日期 yyyy-MM-dd，默认今天"));
            bcProps.put("caseFromOrgId", integer("source=platform 时只取这个来源机构的单，如 1069"));
            bcProps.put("includeRunning", bool("本系统还有模拟在跑 / 暂停的单也取消，默认 false（跳过，可能有人在用）"));
            bcProps.put("reason", str("取消原因，同 cancel_order，默认 5 重复报案"));
            bcProps.put("subReason", str("子原因，同 cancel_order，默认 21 误操作"));
            bcProps.put("remark", str("备注，不给自动写一句"));
            list.add(new AgentTool("cancel_orders",
                    "批量取消订单（写操作，需用户确认）：清理测试单用。挑出候选单逐单预检，一张确认卡列出要取消的和跳过的（已结束、"
                            + "本系统模拟还在跑的默认跳过），确认后用客服账号逐单整单取消，单个失败不影响其它单；一次最多 "
                            + OrderBatchCancel.MAX_ORDERS + " 单。"
                            + "用户说「把今天建的测试单都取消 / 清理一下测试单」就用它（默认找 AI助手今天建的单）；只取消一单用 cancel_order。",
                    schema(bcProps), true,
                    args -> {
                        Integer org = args.get("caseFromOrgId") == null ? null : intArg(args, "caseFromOrgId", 0);
                        OrderBatchCancel.Plan plan = batchCancel.plan(new OrderBatchCancel.Params(
                                stringList(args.get("caseIds")), strArg(args, "source", "agent"),
                                strArg(args, "beginDate", null), strArg(args, "endDate", null), org,
                                boolArg(args, "includeRunning", false), strArg(args, "reason", null),
                                strArg(args, "subReason", null), strArg(args, "remark", null)));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> batchCancel.run(plan));
                    }));
        }

        list.add(new AgentTool("retract_order",
                "收回订单（写操作，需用户确认）：把订单从救援公司收回（平台订单详情的「收回」），订单回到「未派单」，"
                        + "当前救援任务一起取消、技师放出来；已派单 / 已签收 / 已调度 / 技师已到达（救援中）都能收。"
                        + "用户说「重来 / 收回 / 拿回来」时用它；用户说「取消订单」用 cancel_order。收回后平台约 50 秒后可能又自动派给别家，"
                        + "要接着跑直接 simulate_order（会先改派）。会顺手停掉本系统这单还在跑的模拟任务。",
                schema(Map.of(
                        "caseId", str("订单号或外部单号"),
                        "reason", str("收回原因编号或名称：1 联系不上服务商，2 服务商要价高，3 服务商时效差，4 服务商不具备服务能力，"
                                + "5 客户地址有误，99 其他（默认）"),
                        "remark", str("备注，不给自动写一句")), "caseId"), true,
                args -> {
                    OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.RETRACT, requireCaseId(args, "caseId"),
                            strArg(args, "reason", null), strArg(args, "remark", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> closing.run(plan));
                }));

        list.add(new AgentTool("task_control",
                "暂停 / 继续 / 停止一个 GPS 模拟任务（写操作，需用户确认）。停止后不能继续。",
                schema(Map.of(
                        "taskId", str("任务号 TASK_xxx 或 workId"),
                        "action", enumOf("pause 暂停，resume 继续，stop 停止", "pause", "resume", "stop")),
                        "taskId", "action"), true,
                args -> {
                    String id = requireStr(args, "taskId");
                    String action = requireStr(args, "action");
                    TaskService.TaskStatus st = taskService.getStatus(id);
                    String state = String.valueOf(st.getState());
                    String verb = switch (action) {
                        case "pause" -> "暂停";
                        case "resume" -> "继续";
                        case "stop" -> "停止";
                        default -> throw new IllegalArgumentException("action 只能是 pause / resume / stop");
                    };
                    boolean ok = switch (action) {
                        case "pause" -> "running".equals(state);
                        case "resume" -> "paused".equals(state);
                        default -> "running".equals(state) || "paused".equals(state);
                    };
                    if (!ok) throw new IllegalStateException("任务 " + st.getTaskId() + " 当前是 " + state + "，不能" + verb);
                    String summary = verb + "任务 " + st.getTaskId() + "（订单 " + st.getCaseId() + "，进度 " + st.getProgress()
                            + "%，签收/到达/开始/完成：" + mark(st.isSigned()) + mark(st.isArrived()) + mark(st.isStarted())
                            + mark(st.isCompleted()) + "）" + ("stop".equals(action) ? "。停止后不能继续，平台订单停在当前状态" : "");
                    String taskId = st.getTaskId();
                    return new PendingActions.Proposal(verb + "任务 " + taskId, summary, () -> {
                        switch (action) {
                            case "pause" -> taskService.pause(taskId);
                            case "resume" -> taskService.resume(taskId);
                            default -> taskService.stop(taskId);
                        }
                        return pick(mapper.convertValue(taskService.getStatus(taskId), Map.class), TASK_FIELDS);
                    });
                }));

        Map<String, Object> batchProps = new LinkedHashMap<>();
        batchProps.put("caseIds", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "要模拟的订单号或外部单号，2~" + BatchSimulation.MAX_ORDERS + " 个"));
        batchProps.put("techs", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "用哪几位技师：hu 胡伟、chen 陈（App 账号），也可以写 1057 别的技师姓名（技师王 / 岳京礼 / 张林林…，"
                        + "步骤由客服账号代点），或别的救援公司的 App 技师（达达 / 黄万 / 测试技师 / ddd，单子派到他那家）。"
                        + "不填 = 1057 所有绑了车、本系统手上没任务的技师一起分（hu / chen 之外的由客服代点）"));
        batchProps.put("speedKmh", number("GPS 模拟车速 km/h，默认 60"));
        batchProps.put("intervalSeconds", integer("上报间隔秒，默认 10（5~120）"));
        batchProps.put("autoTechnicianFlow", bool("是否自动走 签收→到达→开始→完成，默认 true"));
        batchProps.put("uploadPhotos", bool("救援过程中是否分步上传照片，默认 true"));
        batchProps.put("randomDestKm", number("没有目的地的单随机终点的驾车里程 km，默认 5；用户指定公里数用 maxRouteKm"));
        batchProps.put("maxRouteKm", number("每单" + "只跑前 N km（用户说「跑 3 公里 / 只跑 N 公里 / 路线短一点」时填）：有目的地的单轨迹在 N km 处截断、技师流程压在这段里走完，平台上的目的地不改；没目的地的单直接按 N km 找随机终点。不填 = 跑全程"));
        batchProps.put("rescueOrgId", integer("未派单的单派给哪家救援机构，默认 1057"));
        batchProps.put("stopAfter", enumOf("每单走到哪一步就停，取值同 simulate_order；停在中途时每位技师只能分到一单",
                "dispatched", "signed", "arrived", "started", "completed"));
        batchProps.put("settle", bool("每单跑完后是否自动走核算链（settle_order 的逻辑，后台等核算记录生成、一次走一单），默认 false；"
                + "用户说「跑完结算 / 跑完把核算走完」时设 true"));
        batchProps.put("settleStopAt", enumOf("自动结算走到哪一步，同 settle_order 的 stopAt，默认 settled",
                "submitted", "audited", "confirmed", "settled"));
        list.add(new AgentTool("simulate_orders",
                "批量模拟多单（写操作，需用户确认）：每位技师一条队列，一单跑完再启动他的下一单，各位技师并行；"
                        + "已调度的单只给派单技师，其余轮流分。确认后在后台跑，立刻返回批次号，用 batch_status 看进度。"
                        + "只有一单时用 simulate_order。",
                schema(batchProps, "caseIds"), true,
                args -> {
                    List<String> ids = stringList(args.get("caseIds")).stream().map(this::resolveCaseId).toList();
                    List<String> techs = stringList(args.get("techs"));
                    BatchSimulation.Params params = new BatchSimulation.Params(ids, techs,
                            args.get("rescueOrgId") == null ? null : intArg(args, "rescueOrgId", 1057),
                            clamp(numArg(args, "speedKmh", 60), 10, 120),
                            (int) clamp(intArg(args, "intervalSeconds", 10), 5, 120),
                            clamp(numArg(args, "randomDestKm", 5), 0.5, 50),
                            boolArg(args, "autoTechnicianFlow", true),
                            boolArg(args, "uploadPhotos", true),
                            OrderSimulation.normalizeStop(strArg(args, "stopAfter", null)),
                            boolArg(args, "settle", false) || args.get("settleStopAt") != null
                                    ? OrderSettlement.normalizeStop(strArg(args, "settleStopAt", null)) : null,
                            maxRouteKm(args));
                    BatchSimulation.Plan plan = batches.plan(params);
                    return new PendingActions.Proposal(plan.title(), plan.summary(),
                            () -> batches.start(plan, AgentController.currentUser()));
                }));

        list.add(new AgentTool("action_history",
                "AI助手写操作的记录（建单 / 模拟 / 报备 / 任务控制）：谁、什么时候、确认执行了什么、结果如何，最新的在前。"
                        + "keyword 可填订单号查某单做过什么；status 可选 done 成功 / partial 跑完但有用例没通过 / failed 失败 / cancelled 取消 / expired 过期 / pending 待确认。",
                schema(Map.of(
                        "keyword", str("关键词，一般是订单号"),
                        "tool", str("只看某个工具，如 simulate_order / create_orders / submit_report"),
                        "status", enumOf("状态", "done", "partial", "failed", "cancelled", "expired", "pending"),
                        "limit", integer("条数，默认 10，最多 30"))), false,
                args -> {
                    Map<String, Object> page = actionLog.list(null, strArg(args, "tool", null), strArg(args, "status", null),
                            strArg(args, "keyword", null), 1, (int) clamp(intArg(args, "limit", 10), 1, 30));
                    Object rows = page.get("rows");
                    List<Map<String, Object>> out = new ArrayList<>();
                    if (rows instanceof List<?> l) {
                        for (Object o : l) {
                            if (!(o instanceof Map<?, ?> r)) continue;
                            Map<String, Object> m = new LinkedHashMap<>();
                            for (String k : List.of("createdAt", "owner", "tool", "title", "status", "durationMs", "error")) {
                                m.put(k, r.get(k));
                            }
                            String result = r.get("result") == null ? null : String.valueOf(r.get("result"));
                            m.put("result", result != null && result.length() > 300 ? result.substring(0, 300) + "…" : result);
                            out.add(m);
                        }
                    }
                    Map<String, Object> res = new LinkedHashMap<>();
                    res.put("total", page.get("total"));
                    res.put("rows", out);
                    if (Boolean.FALSE.equals(page.get("persistent"))) res.put("note", "操作记录表不可用，只有日志");
                    return res;
                }));

        list.add(new AgentTool("tech_busy",
                "查技师在平台上被哪几单占着（平台规定一人同时只能一个执行中任务，签收新单失败「技师已经有执行中的任务」时用它查原因）。"
                        + "默认按技师绑定的车实时查（不到 1 秒）；用户要「全面扫描 / 查得全一点」时带 deep=true，按报案日期扫最近 days 天（十来秒）。"
                        + "不传 tech 查全部技师。",
                schema(Map.of(
                        "tech", str("hu 胡伟 / chen 陈 / 技师姓名或编号（如 技师王），不传查救援公司 1057 全部绑了车的技师"),
                        "deep", bool("全面扫描：扫最近 days 天报案的在途订单，能查到调度时没带车的单，慢"),
                        "days", integer("deep 时扫最近几天报案的单，默认 14，最多 60"))), false,
                args -> techBusy.check(strArg(args, "tech", null), intArg(args, "days", 14), boolArg(args, "deep", false))));

        list.add(new AgentTool("batch_status",
                "批量模拟的进度：每单分给谁、等待 / 启动中 / 模拟中 / 已跑完 / 失败 / 跳过，以及签收到完成走到哪。不传批次号看最近一批。",
                schema(Map.of("batchId", str("批次号 BATCH_xxx，可省略"))), false,
                args -> batches.status(strArg(args, "batchId", null))));

        Map<String, Object> reportProps = new LinkedHashMap<>();
        reportProps.put("caseId", str("订单号或外部单号"));
        reportProps.put("scene", str("报备场景：平台场景全名或关键词（如「客户等不及」「架小轮」）；匹配到多个会返回候选"));
        reportProps.put("scenes", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "一次报多条时的多个场景（全名或关键词），每个至少报一次；只报一条用 scene"));
        reportProps.put("count", integer("报几条，1~" + ReportFiling.MAX_BATCH + "；没给场景时从这单适用的场景里随机挑这么多条"
                + "（场景不够时轮流重复），给了 scenes 时比它多才轮流补"));
        reportProps.put("category", str("分类名（可选，场景重名时用来区分，如「订单取消」；随机挑时只在这个分类里挑）"));
        reportProps.put("remark", str("报备内容 / 描述（文本说明、补贴类用），不传就自动写一句"));
        reportProps.put("bookTime", str("预约时间类场景的时间，格式 yyyy-MM-dd HH:mm；不传随机 1~24 小时后"));
        reportProps.put("amount", number("补贴类场景的金额（元），不传随机 50~300"));
        reportProps.put("mile", number("补贴类场景的预估里程 km，不传随机"));
        reportProps.put("subType", str("补贴子类型编号或名称（如「路桥费承担」），不传随机"));
        list.add(new AgentTool("submit_report",
                "给订单提交真实的问题报备到平台（写操作，需用户确认）。场景按订单来源客户 + 服务类型取平台配置，"
                        + "录入值按场景的录入类型（文本说明 / 预约时间 / 补贴 / 无录入）定；没给的值随机，全部写在确认说明里。"
                        + "订单必须已派给救援公司 1057（报备账号所属）。"
                        + "一条：给 scene。多条（同一单）一次调用、一张确认卡：scenes 列多个场景，或给 count 条数让它随机挑场景"
                        + "（「随机报 3 条」）；不要为多条报备分多次调用。",
                schema(reportProps, "caseId"), true,
                args -> {
                    List<String> names = new ArrayList<>(stringList(args.get("scenes")));
                    String one = strArg(args, "scene", null);
                    if (one != null && !names.contains(one)) names.add(0, one);
                    int count = intArg(args, "count", 0);
                    ReportFiling.Params params = new ReportFiling.Params(
                            requireCaseId(args, "caseId"),
                            names.size() == 1 ? names.get(0) : null,
                            strArg(args, "category", null),
                            strArg(args, "remark", null),
                            strArg(args, "bookTime", null),
                            args.get("amount") == null ? null : numArg(args, "amount", 0),
                            args.get("mile") == null ? null : numArg(args, "mile", 0),
                            strArg(args, "subType", null));
                    if (names.size() == 1 && count <= 1 || names.isEmpty() && count <= 0) {
                        ReportFiling.Plan plan = reportFiling.plan(params);
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> reportFiling.run(plan));
                    }
                    ReportFiling.Batch batch = reportFiling.planMany(params, names, count);
                    return new PendingActions.Proposal(batch.title(), batch.summary(), () -> reportFiling.runMany(batch));
                }));

        Map<String, Object> createProps = new LinkedHashMap<>();
        createProps.put("city", str("地市名，如 南京 / 苏州 / 杭州；直辖市也行。省份不行"));
        createProps.put("count", integer("建几单，1~" + OrderCreation.MAX_COUNT + "，默认 1"));
        createProps.put("rescueCategory", integer("救援项目编号（也可传名称）：1 拖车，2 换胎，3 搭电，8 送油，4 困境救援，"
                + "16 充气，23 新能源车充电 … 默认 1 拖车"));
        createProps.put("rescueType", integer("0 事故，1 故障，默认 1"));
        createProps.put("caseFromOrgId", integer("订单来源机构（客户）编号，不说就用默认来源"));
        createProps.put("withDestination", bool("是否带目的地；不传按项目决定（拖车/吊车/牵引类带，搭电/换胎等不带）"));
        createProps.put("mileageKm", number("带目的地时救援点到目的地的驾车里程 km，默认 5（模拟时就跑这一段）"));
        createProps.put("spreadKm", number("救援地址在地市中心多少 km 内随机，默认 10"));
        createProps.put("malfunctionDesc", str("故障描述，不传按项目给默认（搭电「电瓶亏电，启动不了」、换胎「轮胎爆了…」等）"));
        createProps.put("bookRescueTime", str("可选：预约救援时间 yyyy-MM-dd HH:mm 或 yyyy-MM-dd HH:mm:ss（必须晚于当前时间，下单时携带）"));
        createProps.put("additionalOrderFlag", integer("可选：补单标识，0 正常单（默认），1 补单/附加单"));
        createProps.put("then", enumOf("建完接着做什么，和建单合成一张确认卡：dispatch 派单（用户说「建 N 单并派单」）；"
                + "simulate 派单 + 启动模拟（用户说「建 N 单跑一下 / 建完模拟 / 跑完」）。用户只说建单就不要填", CreateThen.DISPATCH, CreateThen.SIMULATE));
        createProps.put("company", str("配合 then：派给哪家救援公司，编号或名称（simulate 时只能填编号）；不说就不填"));
        createProps.put("technicians", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "配合 then：用哪位 / 哪几位技师（如 胡伟）；不说就不填，模拟时自动挑空闲的"));
        createProps.put("maxRouteKm", number("配合 then=simulate：只跑前 N km，同 simulate_order"));
        createProps.put("stopAfter", enumOf("配合 then=simulate：走到哪一步就停，同 simulate_order",
                "dispatched", "signed", "arrived", "started", "completed"));
        list.add(new AgentTool("create_orders",
                "在平台上新建测试订单（写操作，需用户确认）：在指定地市随机生成真实地址，拖吊类按里程生成目的地，"
                        + "车牌/车主/电话随机，可选携带预约时间 bookRescueTime。调用后只生成预览并返回待确认说明，用户确认后才逐单提交；订单建了删不掉。"
                        + "建完还要派单或模拟就填 then，一次做完。",
                schema(createProps, "city"), true,
                args -> {
                    Object rawCategory = args.get("rescueCategory");
                    Integer category = rawCategory == null ? Integer.valueOf(1) : OrderMock.categoryOf(rawCategory);
                    if (category == null) throw new IllegalArgumentException("不认识的救援项目「" + rawCategory + "」");
                    OrderCreation.Params params = new OrderCreation.Params(
                            requireStr(args, "city"),
                            intArg(args, "count", 1),
                            intArg(args, "rescueType", 1),
                            category,
                            args.get("caseFromOrgId") == null ? null : intArg(args, "caseFromOrgId", 0),
                            args.get("withDestination") == null ? null : boolArg(args, "withDestination", true),
                            clamp(numArg(args, "mileageKm", 5), 1, 100),
                            clamp(numArg(args, "spreadKm", 10), 1, 30),
                            strArg(args, "malfunctionDesc", null),
                            strArg(args, "bookRescueTime", null),
                            args.get("additionalOrderFlag") == null ? 0 : intArg(args, "additionalOrderFlag", 0));
                    CreateThen then = CreateThen.of(strArg(args, "then", null), strArg(args, "company", null),
                            stringList(args.get("technicians")), maxRouteKm(args),
                            OrderSimulation.normalizeStop(strArg(args, "stopAfter", null)), params.count());
                    checkThen(then, params.count());
                    OrderCreation.Plan plan = creation.plan(params);
                    if (then == null) return new PendingActions.Proposal(plan.title(), plan.summary(), () -> creation.run(plan));
                    return new PendingActions.Proposal(plan.title() + then.title(),
                            plan.summary() + then.summary(params.count(), taskService.isAutoOnDuty()),
                            () -> then.run(creation.run(plan), (tool, toolArgs) -> propose(list, tool, toolArgs)));
                }));

        if (insurer != null) {
            list.add(new AgentTool("urge_order",
                    "客户催单（写操作，需用户确认）：用保险公司催单接口（appApi/insurer/insurerUrge）以订单来源机构的身份催一张平台订单，"
                            + "催单内容（liaisonContent）会推给坐席。用户说「催单 / 催一下这单 / 模拟客户催单」时用它；"
                            + "小鹏工单的催单用 xpeng_urge；坐席响应客户催单异常用 respond_order。",
                    schema(Map.of(
                            "caseId", str("订单号或外部单号"),
                            "content", str("催单内容，默认「" + OrderInsurer.DEFAULT_CONTENT + "」，最长 200 字")), "caseId"), true,
                    args -> {
                        OrderInsurer.UrgePlan plan = insurer.planUrge(requireCaseId(args, "caseId"), strArg(args, "content", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> insurer.runUrge(plan));
                    }));
            list.add(new AgentTool("evaluate_order",
                    "客户评价（写操作，需用户确认）：用保险公司评价接口（appApi/insurer/evaluationRescue）以订单来源机构的身份给已完成 / 空驶的订单打分，"
                            + "分值原样提交，提交后回查平台显示的评价档位。用户说「评价 / 打分 / 给这单评 N 分」时用它。"
                            + "分值没有默认值：用户这句话里没说具体分数时不要调用，先问用户打几分，绝不自己编（好评 / 差评也要先问具体分值）。",
                    schema(Map.of(
                            "caseId", str("订单号或外部单号"),
                            "score", integer("评价分值（evaluationScore），必须是用户明确说出的数字，原样传；实测 1 在平台显示为「不满意」")), "caseId", "score"), true,
                    args -> {
                        OrderInsurer.EvaluatePlan plan = insurer.planEvaluate(requireCaseId(args, "caseId"), args.get("score"));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> insurer.runEvaluate(plan));
                    }));
        }

        Map<String, Object> catProps = new LinkedHashMap<>();
        catProps.put("caseId", str("订单号"));
        catProps.put("rescueCategory", str("目标服务项目编号或名称，如 1 / 拖车 / 2 / 换胎 / 3 / 搭电 / 10 / 加小轮"));
        catProps.put("projectUnit", str("可选（任务级事故单）：项目单位代码"));
        catProps.put("dragFloorNum", integer("可选（地库牵引/地库+加小轮）：地库层数"));
        catProps.put("wheelGroupNum", integer("可选（加小轮类项目）：小轮组数，默认 1"));
        list.add(new AgentTool("update_rescue_category",
                "修改订单或救援任务的服务项目（写操作，需用户确认）：订单在未派单/已派单/供应商已签收（0/10/20，签收中无需退回）走订单级修改，"
                        + "已调度且技师未签收（任务状态 22）走任务级修改；使用客服账号执行并按平台配置同步上游。",
                schema(catProps, "caseId", "rescueCategory"), true,
                args -> {
                    OrderOperations.CategoryPlan plan = operations.planCategory(
                            requireCaseId(args, "caseId"),
                            args.get("rescueCategory"),
                            strArg(args, "projectUnit", null),
                            args.get("dragFloorNum") == null ? null : intArg(args, "dragFloorNum", 0),
                            args.get("wheelGroupNum") == null ? null : intArg(args, "wheelGroupNum", 1));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> operations.runCategory(plan));
                }));

        Map<String, Object> arriveProps = new LinkedHashMap<>();
        arriveProps.put("caseId", str("订单号或外部单号"));
        arriveProps.put("mode", enumOf("到达方式：auto 自动选择（默认，优先调度端提前到达，否则客服介入），dispatcher 供应商调度端到达，cs 客服介入到达",
                "auto", "dispatcher", "cs"));
        arriveProps.put("handleTime", str("可选：到达时间 yyyy-MM-dd HH:mm 或 yyyy-MM-dd HH:mm:ss，默认当前北京时间"));
        list.add(new AgentTool("arrive_order",
                "调度端或客服提前操作抵达（写操作，需用户确认）：调度端提前点到达（rms/jis/dispatcherArrive）或客服介入到达（rms/jisArrive），"
                        + "平台自动回传师傅信息并通知上游，后续师傅在 H5 再操作到达不会重复同步。人保系案件会先自动上传一张现场照（图库随机），3 秒后再到达。",
                schema(arriveProps, "caseId"), true,
                args -> {
                    OrderOperations.ArrivePlan plan = operations.planArrive(
                            requireCaseId(args, "caseId"),
                            strArg(args, "mode", "auto"),
                            strArg(args, "handleTime", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> operations.runArrive(plan));
                }));

        Map<String, Object> bookProps = new LinkedHashMap<>();
        bookProps.put("caseId", str("订单号或外部单号"));
        bookProps.put("bookRescueTime", str("预约救援时间 yyyy-MM-dd HH:mm 或 yyyy-MM-dd HH:mm:ss，必须晚于当前时间"));
        bookProps.put("mode", enumOf("操作身份：cs 坐席客服（默认），supplier 供应商调度", "cs", "supplier"));
        list.add(new AgentTool("update_book_time",
                "转预约 / 修改预约时间（写操作，需用户确认）：调用 order/updateBookRescueTime，默认使用坐席客服账号（mode=cs），"
                        + "仅用户明确要求供应商转预约时传 mode=supplier；仅故障单且订单允许变更预约（isSupportChangeBookRescue=1）时可用；"
                        + "若渠道不支持修改预约时间会直接拦截并提示改用下单携带或 submit_report 报备。",
                schema(bookProps, "caseId", "bookRescueTime"), true,
                args -> {
                    OrderOperations.BookTimePlan plan = operations.planBookTime(
                            requireCaseId(args, "caseId"),
                            requireStr(args, "bookRescueTime"),
                            strArg(args, "mode", "cs"));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> operations.runBookTime(plan));
                }));

        Map<String, Object> addRescueProps = new LinkedHashMap<>();
        addRescueProps.put("caseId", str("订单号或外部单号"));
        addRescueProps.put("targetType", enumOf("追加目标：company 救援公司（默认），technician 技师", "company", "technician"));
        addRescueProps.put("company", str("可选（targetType=company 时）：救援公司编号或名称，不填默认原单救援公司"));
        list.add(new AgentTool("add_rescue_case",
                "追加救援（写操作，需用户确认）：调用 rms/additionRescueProcess，仅平台开放追加救援按钮（showAddRescueButton=1）的订单可用；"
                        + "未开放时请改用 submit_report 报备 + reorder_case 按原单重下。",
                schema(addRescueProps, "caseId"), true,
                args -> {
                    OrderOperations.AddRescuePlan plan = operations.planAddRescue(
                            requireCaseId(args, "caseId"),
                            strArg(args, "targetType", "company"),
                            strArg(args, "company", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> operations.runAddRescue(plan));
                }));

        Map<String, Object> reorderProps = new LinkedHashMap<>();
        reorderProps.put("sourceCaseId", str("原订单号或外部单号"));
        reorderProps.put("rescueCategory", str("新单服务项目编号或名称（如 1 拖车、10 加小轮、4 困境救援）；不传沿用原单项目"));
        reorderProps.put("rescueType", integer("可选：0 事故，1 故障；不传沿用原单"));
        reorderProps.put("bookRescueTime", str("可选：新单预约时间 yyyy-MM-dd HH:mm[:ss]"));
        reorderProps.put("additionalOrder", bool("是否标记为补单/附加单（additionalOrderFlag=1），默认 true"));
        reorderProps.put("malfunctionDesc", str("可选：故障描述，不传按新项目给默认"));
        list.add(new AgentTool("reorder_case",
                "按原订单复制重新下单（写操作，需用户确认）：用于新增/补加附加服务项目时已下发订单无法接口新增项目、需要重新下单的场景；"
                        + "自动复制原单来源机构、车主、车牌、救援地址与目的地，换上新服务项目和补单标识。提交前需确认已向迪迪报备同意。",
                schema(reorderProps, "sourceCaseId"), true,
                args -> {
                    OrderCreation.Plan plan = creation.planReorder(
                            requireCaseId(args, "sourceCaseId"),
                            args.get("rescueCategory"),
                            args.get("rescueType") == null ? null : intArg(args, "rescueType", 1),
                            strArg(args, "bookRescueTime", null),
                            boolArg(args, "additionalOrder", true),
                            strArg(args, "malfunctionDesc", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> creation.run(plan));
                }));

        Map<String, Object> addrProps = new LinkedHashMap<>();
        addrProps.put("caseId", str("订单号或外部单号"));
        addrProps.put("target", enumOf("修改目标：rescue 救援地点/报案地址（默认），destination 拖车目的地", "rescue", "destination"));
        addrProps.put("address", str("新地址（中文地址，如「南京市鼓楼区中山北路100号」；不传经纬度时由高德自动解析坐标与区县编码）"));
        addrProps.put("lon", str("可选：经度（高德 GCJ-02），不传由 address 自动地理编码"));
        addrProps.put("lat", str("可选：纬度（高德 GCJ-02），不传由 address 自动地理编码"));
        addrProps.put("city", str("可选：所在城市提示（如 南京），帮助高德更准确解析路名；不传默认用原单所在城市"));
        list.add(new AgentTool("update_address",
                "修改订单的救援地点或拖车目的地（写操作，需用户确认）：提供中文地址即可由高德自动解析坐标与区县编码。"
                        + "修改救援地点（target=rescue）仅支持未派单/已派单/供应商已签收/已调度未签收（0/10/20/22），调用 order/updateRescueBaseInfo；"
                        + "修改目的地（target=destination）调用 rms/updateRescueBaseDestAddressForWeb。",
                schema(addrProps, "caseId"), true,
                args -> {
                    OrderOperations.AddressPlan plan = operations.planAddress(
                            requireCaseId(args, "caseId"),
                            strArg(args, "target", "rescue"),
                            strArg(args, "address", null),
                            strArg(args, "lon", null),
                            strArg(args, "lat", null),
                            strArg(args, "city", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> operations.runAddress(plan));
                }));

        Map<String, Object> auditProps = new LinkedHashMap<>();
        auditProps.put("caseId", str("订单号或外部单号"));
        auditProps.put("remark", str("可选：审核提交备注，默认「轨迹、操作、照片无异常」"));
        list.add(new AgentTool("audit_order",
                "执行订单核算审核一条龙流程（写操作，需用户确认）：自动以 admin@1000 登录检查核算信息与附件照片，"
                        + "无核算信息直接拒绝；附件为空时自动从服务器 photo/ 图库补传必传照片；"
                        + "将收入与支出核算状态均改为「待审核（0）」；核算绑定给当前账号（lockMethod=0）；最后提交审核（agentCommit）。",
                schema(auditProps, "caseId"), true,
                args -> {
                    OrderAudit.Plan plan = audit.plan(requireCaseId(args, "caseId"), strArg(args, "remark", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> audit.run(plan));
                }));

        if (settlement != null) {
            Map<String, Object> settleProps = new LinkedHashMap<>();
            settleProps.put("caseId", str("订单号或外部单号（订单要已完成 36 或空驶 38）"));
            settleProps.put("stopAt", str("可选：走到哪一步停 submitted（供应商提交后）/ audited（平台审核后）/ confirmed（客户确认后）/ settled（两边都结算，默认）"));
            settleProps.put("remark", str("可选：提交时的备注，默认「【AI助手】核算链测试」"));
            list.add(new AgentTool("settle_order",
                    "按真实角色走完整核算链（写操作，需用户确认）：供应商核算员提交支出 → 平台核算员审核提交 → 客户核算员确认 → "
                            + "平台结算支出 → 客户结算收入，每一步用那个角色自己的账号，从订单当前核算状态接着走（被退回后也能接着走）；可用 stopAt 停在中间。"
                            + "订单还在模拟（有在跑的模拟任务）或刚完成、核算记录还没生成时，确认后在后台等着，就绪自动执行——"
                            + "所以「建单 → 跑单 → 结算」可以在 simulate_order 之后紧接着调用。"
                            + "和 audit_order 不同：不强改核算状态。用户说「走核算」「结算这单」「核算全流程」时用这个。",
                    schema(settleProps, "caseId"), true,
                    args -> {
                        OrderSettlement.Plan plan = settlement.plan(requireCaseId(args, "caseId"),
                                strArg(args, "stopAt", null), strArg(args, "remark", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> settlement.run(plan));
                    }));
        }

        if (settlement != null) {
            Map<String, Object> batchSettleProps = new LinkedHashMap<>();
            batchSettleProps.put("caseIds", Map.of("type", "array", "items", Map.of("type", "string"),
                    "description", "要走核算的订单号或外部单号，1~" + OrderSettlement.MAX_BATCH + " 个"));
            batchSettleProps.put("stopAt", str("可选：同 settle_order，默认 settled"));
            batchSettleProps.put("remark", str("可选：提交时的备注"));
            list.add(new AgentTool("settle_orders",
                    "批量走核算链（写操作，需用户确认）：每单按 settle_order 预检，走不了的列为跳过；确认后全部排进后台、一次走一单，"
                            + "还在模拟 / 核算记录没生成的单照样等着，每单结果各记一条操作记录。多单结算用这个；"
                            + "要先找单可以用 list_orders。",
                    schema(batchSettleProps, "caseIds"), true,
                    args -> {
                        List<String> ids = stringList(args.get("caseIds")).stream().map(this::resolveCaseId).toList();
                        OrderSettlement.BatchPlan plan = settlement.planBatch(ids, strArg(args, "stopAt", null), strArg(args, "remark", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(),
                                () -> settlement.runBatch(plan, AgentController.currentUser()));
                    }));

            Map<String, Object> cancelProps = new LinkedHashMap<>();
            cancelProps.put("caseId", str("要撤销的订单号或外部单号；撤销全部时不填、传 all=true"));
            cancelProps.put("all", bool("撤销后台排着的全部结算"));
            list.add(new AgentTool("cancel_settle",
                    "撤销后台排队的核算（写操作，需用户确认）：settle_order / settle_orders / 批量模拟跑完自动结算排进后台、还没走完的单，"
                            + "撤销后剩下的步骤不再走（已走的不回退）。用户说「别结算了 / 取消排队的结算」时用这个。",
                    schema(cancelProps), true,
                    args -> {
                        String id = args.get("caseId") == null || String.valueOf(args.get("caseId")).isBlank()
                                ? null : requireCaseId(args, "caseId");
                        if (id == null && !boolArg(args, "all", false)) {
                            throw new IllegalArgumentException("要撤哪一单？给 caseId，或 all=true 撤销全部");
                        }
                        OrderSettlement.CancelPlan plan = settlement.planCancel(id);
                        return new PendingActions.Proposal(plan.title(), plan.summary(),
                                () -> settlement.runCancel(plan, AgentController.currentUser()));
                    }));

            list.add(new AgentTool("query_cost",
                    "查订单的核算情况：支出 / 收入核算状态（-1 待提交、0 待审核、1 待确认、2 待结算、3 已结算、9 不结算）、金额、"
                            + "绑定的核算员、是否被退回过、异常说明，以及后台结算的情况（还在排队 / 刚结束的结果）。",
                    schema(Map.of("caseId", str("订单号或外部单号")), "caseId"), false,
                    args -> compact(settlement.costInfo(requireCaseId(args, "caseId")))));
        }

        if (costAdjust != null) {
            Map<String, Object> backProps = new LinkedHashMap<>();
            backProps.put("caseId", str("订单号或外部单号"));
            backProps.put("by", str("可选：platform（平台核算员退回给救援公司，要支出待审核 0）/ customer（客户核算员退回给平台，要收入待确认 1 或待结算 2）；不传按当前状态自动选"));
            backProps.put("reason", str("可选：退回类型，编号或名称（平台字典 COST_BACK_REASON，如 5/无救援照片、6/照片不规范、11/其它），默认 11 其它"));
            backProps.put("remark", str("可选：备注，默认「【AI助手】核算测试」"));
            list.add(new AgentTool("return_cost",
                    "核算退回（写操作，需用户确认）：平台退回 → 支出、收入都回到待提交（-1），等救援公司重新提交；"
                            + "客户退回 → 收入回到待审核（0），支出不动。用对应角色自己的账号。退回后可用 settle_order 接着走。",
                    schema(backProps, "caseId"), true,
                    args -> {
                        OrderCostAdjust.ReturnPlan plan = costAdjust.planReturn(requireCaseId(args, "caseId"),
                                strArg(args, "by", null), strArg(args, "reason", null), strArg(args, "remark", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> costAdjust.runReturn(plan));
                    }));

            Map<String, Object> skipProps = new LinkedHashMap<>();
            skipProps.put("caseId", str("订单号或外部单号"));
            skipProps.put("scope", str("可选：expense（只救援公司 / 支出）/ income（只保险公司 / 收入）/ both（两边，默认）；支出还没提交时只能由救援公司标，两边一起改"));
            skipProps.put("reason", str("可选：不结算原因，编号或名称（平台字典 NO_ACCOUNT_REASON，如 11/无救援核心照片、2/多次救援、7/其他），默认 7 其他"));
            skipProps.put("remark", str("可选：备注，默认「【AI助手】核算测试」"));
            list.add(new AgentTool("skip_cost",
                    "核算标不结算（写操作，需用户确认）：支出待提交（-1）时由救援公司核算员标，两边都变不结算（9）；"
                            + "支出待审核（0）/ 待结算（2）时由平台核算员标，可只标支出（收入推到待结算）、只标收入（支出推到待结算）或两边。",
                    schema(skipProps, "caseId"), true,
                    args -> {
                        OrderCostAdjust.SkipPlan plan = costAdjust.planSkip(requireCaseId(args, "caseId"),
                                strArg(args, "scope", null), strArg(args, "reason", null), strArg(args, "remark", null));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> costAdjust.runSkip(plan));
                    }));
        }

        list.add(new AgentTool("list_duty_records",
                "查询订单已有的值班记录，以及当前坐席账号对该订单可用的值班记录类型列表（caseId 支持平台单号或外部单号）。",
                schema(Map.of("caseId", str("订单号或外部单号")), "caseId"), false,
                args -> compact(duty.listDutyInfo(requireCaseId(args, "caseId")))));

        Map<String, Object> dutyProps = new LinkedHashMap<>();
        dutyProps.put("caseId", str("订单号或外部单号"));
        dutyProps.put("remarkType", str("值班记录类型编号或名称（如 8/沟通、3/补贴、1 等，实时按平台 getRemarkType 匹配）；不传默认选「沟通（8）」"));
        dutyProps.put("remark", str("值班记录描述内容（必填，≤1000 字；补贴类型可省略，自动填「补贴X元」）"));
        dutyProps.put("secondRemarkType", str("可选：子类型编号或名称（仅 remarkType 为 1 / 12 / 13 时生效）"));
        dutyProps.put("allowanceSubType", str("可选（仅补贴 remarkType=3）：补贴子类型编号或名称"));
        dutyProps.put("allowanceCost", number("可选（仅补贴 remarkType=3）：补贴金额（元）；子类型为 21 路况补贴时传公里数"));
        dutyProps.put("estimatedMileage", number("可选（仅补贴 remarkType=3）：预估里程（公里，>0），用于限价校验及子类型 2「增加全程一半公里数」"));
        dutyProps.put("allowanceItems", Map.of(
                "type", "array",
                "description", "可选（仅补贴 remarkType=3 需要多条补贴子类型时）：每项含 subType（编号或名称）、cost（金额）、mileage（可选公里数）",
                "items", Map.of("type", "object")));
        list.add(new AgentTool("add_duty_record",
                "坐席新增值班记录（写操作，需用户确认）：自动以坐席客服账号（kefugm@1000）实时获取该单可用值班类型并提交到 oms/caseDuty/addCaseDutyInfo。"
                        + "支持普通沟通/备注、带子类型的记录（1/12/13）以及补贴记录（3，含补贴子类型与议价限价参考）；不支持本地传图/录音。",
                schema(dutyProps, "caseId"), true,
                args -> {
                    List<OrderDuty.AllowanceInput> allowances = parseAllowanceInputs(args);
                    Double estMileage = args.get("estimatedMileage") == null ? null : numArg(args, "estimatedMileage", 0);
                    OrderDuty.Plan plan = duty.plan(new OrderDuty.Params(
                            requireCaseId(args, "caseId"),
                            args.get("remarkType"),
                            strArg(args, "remark", null),
                            args.get("secondRemarkType"),
                            estMileage,
                            allowances));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> duty.run(plan));
                }));

        list.add(new AgentTool("list_abnormals",
                "查询订单的异常任务列表（待响应与已处理异常的 abnormalType、异常说明、产生时间、分配客服、recordId），caseId 支持平台单号或外部单号。",
                schema(Map.of("caseId", str("订单号或外部单号")), "caseId"), false,
                args -> compact(respond.listAbnormals(requireCaseId(args, "caseId")))));

        Map<String, Object> respondProps = new LinkedHashMap<>();
        respondProps.put("caseId", str("订单号或外部单号"));
        respondProps.put("abnormalType", str("可选：要响应的异常类型编号或名称关键词（如 20、未派单、催单、电话）；订单仅 1 条待响应异常时可省略"));
        respondProps.put("recordId", str("可选：指定异常记录 recordId"));
        respondProps.put("remark", str("响应描述内容（不传默认「已联系核实，正常跟进处理」）"));
        respondProps.put("remarkType", str("可选（普通异常联动值班记录类型）：编号或名称，不传默认「沟通（8）」"));
        respondProps.put("secondRemarkType", str("可选：值班记录子类型（仅 remarkType 为 1/12/13 时有效）"));
        respondProps.put("processDesc", str("可选：处理说明（≤250 字）"));
        respondProps.put("closeAbnormalMinutes", integer("可选：关闭异常提醒分钟数，默认 0（不关闭）"));
        respondProps.put("responseResults", enumOf("可选（仅电话异常 55）：已接通（默认）或 未接通", "已接通", "未接通"));
        respondProps.put("destAddress", str("可选（仅事故无目的地异常 29 必填）：拖车目的地中文地址，由高德自动解析坐标"));
        respondProps.put("respondAll", bool("订单有多条待响应异常时是否一次性全部响应，默认 false"));
        list.add(new AgentTool("respond_order",
                "坐席响应订单异常（写操作，需用户确认）：以坐席客服账号（kefugm@1000）查询订单待响应异常并执行响应。"
                        + "普通异常自动调用 cdms/customerService/addResponse + oms/caseDuty/addCaseDutyInfo 补写值班记录；"
                        + "电话(55)/大灾(60)/代驾无代步车(61)/搭电完成(66)/代驾完成(67)/预约到达(68) 自动走 cdms/commonAbnormal/updateCommonAbnormalInfo。",
                schema(respondProps, "caseId"), true,
                args -> {
                    OrderRespond.Plan plan = respond.plan(new OrderRespond.Params(
                            requireCaseId(args, "caseId"),
                            args.get("abnormalType"),
                            strArg(args, "recordId", null),
                            strArg(args, "remark", null),
                            args.get("remarkType"),
                            args.get("secondRemarkType"),
                            strArg(args, "processDesc", null),
                            args.get("closeAbnormalMinutes") == null ? null : intArg(args, "closeAbnormalMinutes", 0),
                            strArg(args, "responseResults", null),
                            strArg(args, "destAddress", null),
                            boolArg(args, "respondAll", false)));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> respond.run(plan));
                }));

        return list;
    }

    /** 模型有时把数组传成 "a,b" 字符串，两种都收 */
    /**
     * 没点名技师、默认挑的那位在平台上被别的单占着（本系统查不到的那种）：换一位本地和平台上都空着的技师，
     * 先胡伟 / 陈，再救援公司里其他技师（客服代点）。点名了、已调度的单、只派单 / 不走技师流程的都不换。
     */
    OrderSimulation.Plan swapBusyTech(OrderSimulation.Plan plan) {
        OrderSimulation.Params p = plan.params();
        if (p.tech() != null || !plan.needDispatch() || !p.autoTechnicianFlow() || p.dispatchOnly()) return plan;
        java.util.Set<String> group = simulation.sameGroup(plan.order(), p.caseId());
        if (blockers(plan.tech().jisId(), p.caseId()).stream().allMatch(h -> group.contains(h.caseId()))) return plan;
        for (OrderSimulation.Tech t : freeTechs(plan, java.util.Set.of(plan.tech().jisId())).toList()) {
            OrderSimulation.Plan swapped = simulation.check(p.withTech(t.key())).withRoute(plan.route());
            TechBusy.Holding h = blockers(plan.tech().jisId(), p.caseId()).get(0);
            swapped.warnings().add(0, plan.tech().name() + " 在平台上被 " + h.caseId() + " 占着，自动换成 " + t.name());
            return swapped;
        }
        return plan; // 都被占：照常走下面的拦截，报出原因
    }

    /** 同公司里能接这单的其他技师：没试过、没被平台禁止接单、本系统和平台上都没活（按需逐个查，用几个查几个） */
    private java.util.stream.Stream<OrderSimulation.Tech> freeTechs(OrderSimulation.Plan plan, java.util.Set<String> tried) {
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
                free = freeTechs(plan, java.util.Set.of(e.tech.jisId())).limit(3).map(OrderSimulation.Tech::name).toList();
            } catch (RuntimeException ignored) {
                // 查不到人选不影响报原来的错
            }
            throw new IllegalStateException(e.getMessage() + (free.isEmpty() ? "（同公司没有查到别的空闲技师）"
                    : "。你点名了 " + e.tech.name() + "，没有自动换人；同公司现在空闲的：" + String.join("、", free) + "，要换就说换谁"), e);
        }
    }

    /** 建单前能查的先查：公司名、技师名、是不是已有批量在跑——订单建了删不掉，别建完才发现后一步做不了 */
    private void checkThen(CreateThen then, int count) {
        if (then == null) return;
        if (!then.simulate()) {
            if (then.company() != null) dispatch.resolveCompany(then.company());
            return;
        }
        if (count > 1) batches.requireIdle();
        for (String t : then.technicians()) simulation.techOf(t.trim());
    }

    /** 直接调本类里另一个写工具做预检，拿到它的待执行操作 */
    private static PendingActions.Proposal propose(List<AgentTool> tools, String name, Map<String, Object> args) {
        AgentTool tool = tools.stream().filter(t -> t.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalStateException("没有工具 " + name));
        return (PendingActions.Proposal) tool.handler().apply(args);
    }

    private List<TechBusy.Holding> blockers(String jisId, String caseId) {
        return techBusy.blockingFor(jisId, 14).stream().filter(h -> !h.caseId().equals(caseId)).toList();
    }

    static List<String> stringList(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof Collection<?> c) {
            for (Object o : c) if (o != null && !String.valueOf(o).isBlank()) out.add(String.valueOf(o).trim());
        } else if (v != null) {
            for (String part : String.valueOf(v).split("[,，\\s]+")) if (!part.isBlank()) out.add(part.trim());
        }
        return out;
    }

    static List<OrderDuty.AllowanceInput> parseAllowanceInputs(Map<String, Object> args) {
        List<OrderDuty.AllowanceInput> out = new ArrayList<>();
        Object rawItems = args.get("allowanceItems");
        if (rawItems instanceof Collection<?> col) {
            for (Object item : col) {
                if (!(item instanceof Map<?, ?> m)) continue;
                Object sub = m.get("subType") != null ? m.get("subType") : m.get("type");
                Double cost = optDouble(m.get("cost"));
                Double mileage = optDouble(m.get("mileage"));
                out.add(new OrderDuty.AllowanceInput(sub, cost, mileage));
            }
        }
        if (out.isEmpty() && args.get("allowanceSubType") != null) {
            out.add(new OrderDuty.AllowanceInput(
                    args.get("allowanceSubType"),
                    optDouble(args.get("allowanceCost")),
                    optDouble(args.get("estimatedMileage"))));
        }
        return out;
    }

    private static Double optDouble(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.doubleValue();
        try {
            String s = String.valueOf(v).trim();
            return s.isEmpty() ? null : Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String mark(boolean b) {
        return b ? "✓" : "·";
    }

    // ── 参数 / 结果小工具 ─────────────────────────────────────────

    static Map<String, Object> schema(Map<String, Object> props, String... required) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", props);
        if (required.length > 0) s.put("required", List.of(required));
        return s;
    }

    static Map<String, Object> str(String desc) {
        return Map.of("type", "string", "description", desc);
    }

    static Map<String, Object> integer(String desc) {
        return Map.of("type", "integer", "description", desc);
    }

    static Map<String, Object> number(String desc) {
        return Map.of("type", "number", "description", desc);
    }

    static Map<String, Object> bool(String desc) {
        return Map.of("type", "boolean", "description", desc);
    }

    static Map<String, Object> enumOf(String desc, String... values) {
        return Map.of("type", "string", "description", desc, "enum", List.of(values));
    }

    static double numArg(Map<String, Object> args, String key, double dft) {
        Object v = args.get(key);
        if (v instanceof Number n) return n.doubleValue();
        if (v != null) {
            try {
                return Double.parseDouble(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
                // 按默认值走
            }
        }
        return dft;
    }

    static boolean boolArg(Map<String, Object> args, String key, boolean dft) {
        Object v = args.get(key);
        if (v instanceof Boolean b) return b;
        if (v != null) {
            String s = String.valueOf(v).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        return dft;
    }

    static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    /** 模拟只跑前 N km：不填 / ≤ 0 = 全程（0），否则夹在 0.5~100 */
    static double maxRouteKm(Map<String, Object> args) {
        double v = numArg(args, "maxRouteKm", 0);
        return v <= 0 ? 0 : clamp(v, 0.5, 100);
    }

    /** controller 的 ApiResponse 拆壳：非 200 抛异常，消息就是平台/后端给的中文原因 */
    static <T> T unwrap(ApiResponse<T> resp) {
        if (resp == null) throw new IllegalStateException("无响应");
        if (resp.getCode() != 200) throw new IllegalStateException(resp.getMsg());
        return resp.getData();
    }

    static String requireStr(Map<String, Object> args, String key) {
        String v = strArg(args, key, null);
        if (v == null) throw new IllegalArgumentException("缺少参数 " + key);
        return v;
    }

    /** 读取订单号参数：既支持 13 位平台 caseId，也支持外部单号/报案号（如 HGDD2612010001），自动反查解析 */
    String requireCaseId(Map<String, Object> args, String key) {
        return resolveCaseId(requireStr(args, key));
    }

    String resolveCaseId(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.matches("\\d{6,20}")) return s;
        Object data = unwrap(orders.queryCaseIdListByKey(s));
        List<Object> rows = rowsOf(data);
        List<String> hits = new ArrayList<>();
        List<String> details = new ArrayList<>();
        for (Object o : rows) {
            if (o instanceof Map<?, ?> m) {
                String id = m.get("caseId") == null ? "" : String.valueOf(m.get("caseId")).trim();
                if (!id.isEmpty() && !hits.contains(id)) {
                    hits.add(id);
                    String st = m.get("caseStatusName") == null ? "" : String.valueOf(m.get("caseStatusName"));
                    String veh = m.get("vehNo") == null ? "" : String.valueOf(m.get("vehNo"));
                    details.add(id + (st.isEmpty() && veh.isEmpty() ? "" : "（" + (veh + " " + st).trim() + "）"));
                }
            }
        }
        if (hits.isEmpty()) {
            throw new IllegalArgumentException("按「" + s + "」在平台上查不到对应订单");
        }
        if (hits.size() > 1) {
            throw new IllegalArgumentException("「" + s + "」匹配到 " + hits.size() + " 张订单，请指定要操作的订单号："
                    + String.join("、", details.subList(0, Math.min(8, details.size()))));
        }
        return hits.get(0);
    }

    static String strArg(Map<String, Object> args, String key, String dft) {
        Object v = args.get(key);
        if (v == null) return dft;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? dft : s;
    }

    static int intArg(Map<String, Object> args, String key, int dft) {
        Object v = args.get(key);
        if (v instanceof Number n) return n.intValue();
        if (v != null) {
            try {
                return Integer.parseInt(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
                // 模型偶尔给 "第一页" 这种，按默认值走
            }
        }
        return dft;
    }

    /** 平台订单列表有时是数组，有时包在 list/records/rows 里（与 OrderQueryView 的兼容逻辑一致） */
    public static List<Object> rowsOf(Object data) {
        if (data instanceof List<?> l) return new ArrayList<>(l);
        if (data instanceof Map<?, ?> m) {
            for (String k : List.of("list", "records", "rows", "data")) {
                if (m.get(k) instanceof List<?> l) return new ArrayList<>(l);
            }
        }
        return new ArrayList<>();
    }

    static Object pick(Object row, List<String> fields) {
        if (!(row instanceof Map<?, ?> m)) return row;
        Map<String, Object> out = new LinkedHashMap<>();
        for (String f : fields) {
            Object v = m.get(f);
            if (!isEmpty(v)) out.put(f, v);
        }
        return out;
    }

    /** 递归去掉 null / 空串 / 空集合 */
    static Object compact(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                Object c = compact(e.getValue());
                if (!isEmpty(c)) out.put(String.valueOf(e.getKey()), c);
            }
            return out;
        }
        if (v instanceof Collection<?> c) {
            List<Object> out = new ArrayList<>();
            for (Object o : c) {
                Object x = compact(o);
                if (!isEmpty(x)) out.add(x);
            }
            return out;
        }
        return v;
    }

    private static boolean isEmpty(Object v) {
        return v == null
                || (v instanceof String s && s.isEmpty())
                || (v instanceof Map<?, ?> m && m.isEmpty())
                || (v instanceof Collection<?> c && c.isEmpty());
    }
}
