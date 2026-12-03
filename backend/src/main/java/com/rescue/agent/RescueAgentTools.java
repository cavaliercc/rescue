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
            "signed", "arrived", "started", "completed", "uploadPhotos", "photoMessage",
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
        this.mapper = mapper;
    }

    /** 批量取消测试单；单测里可以不设（不设就不注册 cancel_orders） */
    private OrderBatchCancel batchCancel;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setBatchCancel(OrderBatchCancel batchCancel) {
        this.batchCancel = batchCancel;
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
                "按订单号（caseId，13 位数字，如 2611032700003）查一单的详情：状态 caseStatus/caseStatusName、"
                        + "救援类型 rescueType（0 事故 1 故障）、救援项目 rescueCategory、来源机构 caseFromOrgId、"
                        + "救援地址与坐标、目的地；同时查它的救援任务（workId = 救援任务号，dispatchJisId = 已派技师）。",
                schema(Map.of("caseId", str("订单号 caseId")), "caseId"), false,
                args -> {
                    String caseId = requireStr(args, "caseId");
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

        list.add(new AgentTool("list_orders",
                "按报案日期范围分页列出平台订单（每行只含订单号、状态、来源、项目、城市、地址、车牌、车主）。"
                        + "日期格式 yyyy-MM-dd，不给就是今天。",
                schema(Map.of(
                        "beginDate", str("开始日期 yyyy-MM-dd"),
                        "endDate", str("结束日期 yyyy-MM-dd"),
                        "page", integer("页码，从 1 开始，默认 1"),
                        "pageSize", integer("每页条数，默认 20，最多 50"))), false,
                args -> {
                    String today = com.rescue.util.PlatformTime.now().toLocalDate().toString();
                    int page = Math.max(1, intArg(args, "page", 1));
                    int size = Math.min(50, Math.max(1, intArg(args, "pageSize", 20)));
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("beginDate", strArg(args, "beginDate", today));
                    body.put("endDate", strArg(args, "endDate", today));
                    body.put("startRow", (page - 1) * size);
                    body.put("maxSize", size);
                    Object data = unwrap(orders.queryOrderManage(body));
                    List<Object> rows = rowsOf(data);
                    List<Object> slim = new ArrayList<>();
                    for (Object r : rows) slim.add(pick(r, ORDER_ROW_FIELDS));
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("page", page);
                    out.put("pageSize", size);
                    out.put("count", slim.size());
                    out.put("hasMore", slim.size() >= size);
                    out.put("rows", slim);
                    return out;
                }));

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
        simProps.put("caseId", str("订单号 caseId"));
        simProps.put("tech", str("技师：hu=胡伟、chen=陈123456（有 App 账号）；也可以写救援公司 1057 里别的技师姓名（如 技师王、岳京礼、张林林），"
                + "他们没有 App 账号，签收 / 到达 / 开始 / 完成由客服账号代点。不填自动挑空闲的（先胡伟 / 陈，都被占就换别人）。订单已调度给某位技师时只能用他"));
        simProps.put("speedKmh", number("车速 km/h，默认 60（10~120）"));
        simProps.put("intervalSeconds", integer("GPS 上报间隔秒，默认 30（5~120）"));
        simProps.put("autoTechnicianFlow", bool("是否自动走 签收→到达→开始→完成，默认 true"));
        simProps.put("uploadPhotos", bool("救援过程中是否分步上传照片（需自动技师流程），默认 true"));
        simProps.put("randomDestKm", number("订单没有目的地（搭电/换胎等）时随机终点的驾车里程 km，默认 5"));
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
                        + "调用后只做预检并返回待确认说明，用户确认后才执行。",
                schema(simProps, "caseId"), true,
                args -> {
                    OrderSimulation.Params first = new OrderSimulation.Params(
                            requireStr(args, "caseId"),
                            strArg(args, "tech", null),
                            args.get("rescueOrgId") == null ? null : intArg(args, "rescueOrgId", 1057),
                            clamp(numArg(args, "speedKmh", 60), 10, 120),
                            (int) clamp(intArg(args, "intervalSeconds", 30), 5, 120),
                            clamp(numArg(args, "randomDestKm", 5), 0.5, 50),
                            boolArg(args, "autoTechnicianFlow", true),
                            boolArg(args, "uploadPhotos", true),
                            20,
                            OrderSimulation.normalizeStop(strArg(args, "stopAfter", null)));
                    // 技师占用要扫订单，和路线规划同时跑
                    java.util.concurrent.CompletableFuture<Void> scan = first.autoTechnicianFlow() && !first.dispatchOnly()
                            ? techBusy.prefetch(14) : java.util.concurrent.CompletableFuture.completedFuture(null);
                    OrderSimulation.Plan planned = simulation.plan(first);
                    scan.join();
                    OrderSimulation.Plan plan = swapBusyTech(planned);
                    OrderSimulation.Params params = plan.params();
                    // 技师在平台上被别的单占着（本系统可能查不到）：签收必然失败，派单前就拦下
                    if (params.autoTechnicianFlow() && !params.dispatchOnly()) {
                        List<TechBusy.Holding> held = techBusy.blockingFor(plan.tech().jisId(), 14).stream()
                                .filter(h -> !h.caseId().equals(params.caseId())).toList();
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
                    // 执行时用确认卡上那条路线（随机终点不重抽）
                    return new PendingActions.Proposal("模拟订单 " + params.caseId(), summary, () -> {
                        OrderSimulation.Result r = simulation.run(params, plan.route());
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
                        "caseId", str("订单号"),
                        "stopAfter", enumOf("这次走到哪停：signed 签收 / arrived 到达 / started 开始 / completed 完成（默认）",
                                "signed", "arrived", "started", "completed")), "caseId"), true,
                args -> {
                    OrderResume.Plan plan = resume.plan(requireStr(args, "caseId"), strArg(args, "stopAfter", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> resume.run(plan));
                }));

        list.add(new AgentTool("dispatch_order",
                "派单 / 改派给救援公司、调度给技师（写操作，需用户确认），不跑模拟：平台的「人工派单」+「供应商人工调度」。"
                        + "已派给别家（如平台自动派的）可以改派；技师按这家公司在线且绑了车的技师姓名匹配（不限本系统的胡伟 / 陈），车辆一起带上。"
                        + "只说派单不说技师就只派单。已调度的单再给一位技师就是换技师（先撤回再调度，技师到达前才行）。",
                schema(Map.of(
                        "caseId", str("订单号"),
                        "company", str("救援公司编号或名称（如 1057、鑫驰）；不传：未派单的派给本系统默认公司，已派单的保持原公司"),
                        "technician", str("技师姓名（如 胡伟、技师王），不传就只派单")), "caseId"), true,
                args -> {
                    OrderDispatch.Plan plan = dispatch.plan(requireStr(args, "caseId"), strArg(args, "company", null),
                            strArg(args, "technician", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> dispatch.run(plan));
                }));

        list.add(new AgentTool("cancel_task",
                "取消救援任务（写操作，需用户确认）：技师到达之前把已派的技师撤回，订单本身不取消、回到「供应商已签收」，之后可重新派技师 / 重新模拟。"
                        + "技师已到达后平台不让撤回，只能 empty_run。"
                        + "用来放出被一张单占着的技师。要整单取消用 cancel_order。会顺手停掉本系统这单还在跑的模拟任务。",
                schema(Map.of("caseId", str("订单号")), "caseId"), true,
                args -> {
                    OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.CANCEL_TASK, requireStr(args, "caseId"), null, null);
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> closing.run(plan));
                }));

        list.add(new AgentTool("empty_run",
                "技师空驶（写操作，需用户确认）：客服介入把已调度 / 救援中的单标成技师空驶（平台「客服介入 → 空驶」），技师就此结束这单。"
                        + "会顺手停掉本系统这单还在跑的模拟任务。",
                schema(Map.of(
                        "caseId", str("订单号"),
                        "reason", str("空驶原因编号或名称：1 用户取消（默认），2 用户离开，4 联系不上车主，6 车辆信息不符，7 事故车辆，"
                                + "8 被救援车辆在限行路段，9 搭电后车辆启动但无法行驶，10 无施救空间，11 救援不成功，"
                                + "12 工具不充分，13 搭电设备电量不足，5 其他"),
                        "remark", str("备注，不给自动写一句")), "caseId"), true,
                args -> {
                    OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.EMPTY, requireStr(args, "caseId"),
                            strArg(args, "reason", null), strArg(args, "remark", null));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> closing.run(plan));
                }));

        list.add(new AgentTool("cancel_order",
                "取消订单（写操作，需用户确认）：用客服账号在平台上整单取消（订单详情的「取消订单」），订单变「已取消」、这单结束，"
                        + "有救援任务的随订单结束、技师放出来；未派单 / 已派单 / 已调度 / 救援中都能取消，已完成 / 空驶 / 已取消的不行。"
                        + "用户说「取消订单 / 不要了 / 作废」时用它。想重来（订单回到未派单再跑）用 retract_order。"
                        + "会顺手停掉本系统这单还在跑的模拟任务。",
                schema(Map.of(
                        "caseId", str("订单号"),
                        "reason", str("取消原因编号或名称：1 客户自解产生空驶费，2 等待时间长，3 无法施救，4 联系不上客户，"
                                + "5 重复报案（默认），6 费用问题，10 客户位置在管制路段，11 车辆类型无法施救，12 非正常路面无法施救"),
                        "subReason", str("子原因编号或名称（原因 1~5 才有）：1 客户自行解决 / 2 车辆恢复正常 / 3 暂时不需要；"
                                + "7 技师告知到达时间太长 / 8 联系太晚；11 交警管控路段 / 12 车身情况 / 13 非免费救援项目；"
                                + "16 无法接通 / 17 号码有误；20 其他平台重复录单 / 21 误操作（默认）。不给用默认"),
                        "remark", str("备注，不给自动写一句")), "caseId"), true,
                args -> {
                    OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.CANCEL_ORDER, requireStr(args, "caseId"),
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
                        "caseId", str("订单号"),
                        "reason", str("收回原因编号或名称：1 联系不上服务商，2 服务商要价高，3 服务商时效差，4 服务商不具备服务能力，"
                                + "5 客户地址有误，99 其他（默认）"),
                        "remark", str("备注，不给自动写一句")), "caseId"), true,
                args -> {
                    OrderClosing.Plan plan = closing.plan(OrderClosing.Kind.RETRACT, requireStr(args, "caseId"),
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
                "description", "要模拟的订单号，2~" + BatchSimulation.MAX_ORDERS + " 个"));
        batchProps.put("techs", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "用哪几位技师：hu 胡伟、chen 陈（App 账号），也可以写 1057 别的技师姓名（技师王 / 岳京礼 / 张林林…，"
                        + "步骤由客服账号代点）。不填 = 1057 所有绑了车、本系统手上没任务的技师一起分（hu / chen 之外的由客服代点）"));
        batchProps.put("speedKmh", number("GPS 模拟车速 km/h，默认 60"));
        batchProps.put("intervalSeconds", integer("上报间隔秒，默认 30"));
        batchProps.put("autoTechnicianFlow", bool("是否自动走 签收→到达→开始→完成，默认 true"));
        batchProps.put("uploadPhotos", bool("救援过程中是否分步上传照片，默认 true"));
        batchProps.put("randomDestKm", number("没有目的地的单随机终点的驾车里程 km，默认 5"));
        batchProps.put("rescueOrgId", integer("未派单的单派给哪家救援机构，默认 1057"));
        batchProps.put("stopAfter", enumOf("每单走到哪一步就停，取值同 simulate_order；停在中途时每位技师只能分到一单",
                "dispatched", "signed", "arrived", "started", "completed"));
        list.add(new AgentTool("simulate_orders",
                "批量模拟多单（写操作，需用户确认）：每位技师一条队列，一单跑完再启动他的下一单，各位技师并行；"
                        + "已调度的单只给派单技师，其余轮流分。确认后在后台跑，立刻返回批次号，用 batch_status 看进度。"
                        + "只有一单时用 simulate_order。",
                schema(batchProps, "caseIds"), true,
                args -> {
                    List<String> ids = stringList(args.get("caseIds"));
                    List<String> techs = stringList(args.get("techs"));
                    BatchSimulation.Params params = new BatchSimulation.Params(ids, techs,
                            args.get("rescueOrgId") == null ? null : intArg(args, "rescueOrgId", 1057),
                            clamp(numArg(args, "speedKmh", 60), 10, 120),
                            (int) clamp(intArg(args, "intervalSeconds", 30), 5, 120),
                            clamp(numArg(args, "randomDestKm", 5), 0.5, 50),
                            boolArg(args, "autoTechnicianFlow", true),
                            boolArg(args, "uploadPhotos", true),
                            OrderSimulation.normalizeStop(strArg(args, "stopAfter", null)));
                    BatchSimulation.Plan plan = batches.plan(params);
                    return new PendingActions.Proposal(plan.title(), plan.summary(),
                            () -> batches.start(plan, AgentController.currentUser()));
                }));

        list.add(new AgentTool("action_history",
                "AI助手写操作的记录（建单 / 模拟 / 报备 / 任务控制）：谁、什么时候、确认执行了什么、结果如何，最新的在前。"
                        + "keyword 可填订单号查某单做过什么；status 可选 done 成功 / failed 失败 / cancelled 取消 / expired 过期 / pending 待确认。",
                schema(Map.of(
                        "keyword", str("关键词，一般是订单号"),
                        "tool", str("只看某个工具，如 simulate_order / create_orders / submit_report"),
                        "status", enumOf("状态", "done", "failed", "cancelled", "expired", "pending"),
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
        reportProps.put("caseId", str("订单号"));
        reportProps.put("scene", str("报备场景：平台场景全名或关键词（如「客户等不及」「架小轮」）；匹配到多个会返回候选"));
        reportProps.put("category", str("分类名（可选，场景重名时用来区分，如「订单取消」）"));
        reportProps.put("remark", str("报备内容 / 描述（文本说明、补贴类用），不传就自动写一句"));
        reportProps.put("bookTime", str("预约时间类场景的时间，格式 yyyy-MM-dd HH:mm；不传随机 1~24 小时后"));
        reportProps.put("amount", number("补贴类场景的金额（元），不传随机 50~300"));
        reportProps.put("mile", number("补贴类场景的预估里程 km，不传随机"));
        reportProps.put("subType", str("补贴子类型编号或名称（如「路桥费承担」），不传随机"));
        list.add(new AgentTool("submit_report",
                "给订单提交一条真实的问题报备到平台（写操作，需用户确认）。场景按订单来源客户 + 服务类型取平台配置，"
                        + "录入值按场景的录入类型（文本说明 / 预约时间 / 补贴 / 无录入）定；没给的值随机，全部写在确认说明里。"
                        + "订单必须已派给救援公司 1057（报备账号所属）。",
                schema(reportProps, "caseId", "scene"), true,
                args -> {
                    ReportFiling.Plan plan = reportFiling.plan(new ReportFiling.Params(
                            requireStr(args, "caseId"),
                            strArg(args, "scene", null),
                            strArg(args, "category", null),
                            strArg(args, "remark", null),
                            strArg(args, "bookTime", null),
                            args.get("amount") == null ? null : numArg(args, "amount", 0),
                            args.get("mile") == null ? null : numArg(args, "mile", 0),
                            strArg(args, "subType", null)));
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> reportFiling.run(plan));
                }));

        Map<String, Object> createProps = new LinkedHashMap<>();
        createProps.put("city", str("地市名，如 南京 / 苏州 / 杭州；直辖市也行。省份不行"));
        createProps.put("count", integer("建几单，1~" + OrderCreation.MAX_COUNT + "，默认 1"));
        createProps.put("rescueCategory", integer("救援项目编号（也可传名称）：1 拖车，2 换胎，3 搭电，8 送油，4 困境救援，"
                + "16 充气，23 新能源车充电 … 默认 1 拖车"));
        createProps.put("rescueType", integer("0 事故，1 故障，默认 1"));
        createProps.put("caseFromOrgId", integer("订单来源机构（客户）编号，不说就用默认来源"));
        createProps.put("withDestination", bool("是否带目的地；不传按项目决定（拖车/吊车/牵引类带，搭电/换胎等不带）"));
        createProps.put("mileageKm", number("带目的地时救援点到目的地的驾车里程 km，默认 15"));
        createProps.put("spreadKm", number("救援地址在地市中心多少 km 内随机，默认 10"));
        createProps.put("malfunctionDesc", str("故障描述，不传按项目给默认（搭电「电瓶亏电，启动不了」、换胎「轮胎爆了…」等）"));
        list.add(new AgentTool("create_orders",
                "在平台上新建测试订单（写操作，需用户确认）：在指定地市随机生成真实地址，拖吊类按里程生成目的地，"
                        + "车牌/车主/电话随机。调用后只生成预览并返回待确认说明，用户确认后才逐单提交；订单建了删不掉。",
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
                            clamp(numArg(args, "mileageKm", 15), 1, 100),
                            clamp(numArg(args, "spreadKm", 10), 1, 30),
                            strArg(args, "malfunctionDesc", null));
                    OrderCreation.Plan plan = creation.plan(params);
                    return new PendingActions.Proposal(plan.title(), plan.summary(), () -> creation.run(plan));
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
        if (blockers(plan.tech().jisId(), p.caseId()).isEmpty()) return plan;
        for (OrderSimulation.Tech t : simulation.candidates()) {
            if (t.jisId().equals(plan.tech().jisId())) continue;
            if (!taskService.activeTaskIds(null, t.jisId()).isEmpty() || !blockers(t.jisId(), p.caseId()).isEmpty()) continue;
            OrderSimulation.Plan swapped = simulation.check(p.withTech(t.key())).withRoute(plan.route());
            TechBusy.Holding h = blockers(plan.tech().jisId(), p.caseId()).get(0);
            swapped.warnings().add(0, plan.tech().name() + " 在平台上被 " + h.caseId() + " 占着，自动换成 " + t.name());
            return swapped;
        }
        return plan; // 都被占：照常走下面的拦截，报出原因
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
    static List<Object> rowsOf(Object data) {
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
