package com.rescue.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.ProblemReportCfgController;
import com.rescue.controller.ReportController;
import com.rescue.service.ReportSimulationService;
import com.rescue.service.TaskService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.ToolSupport.bool;
import static com.rescue.agent.ToolSupport.boolArg;
import static com.rescue.agent.ToolSupport.compact;
import static com.rescue.agent.ToolSupport.intArg;
import static com.rescue.agent.ToolSupport.integer;
import static com.rescue.agent.ToolSupport.pick;
import static com.rescue.agent.ToolSupport.requireStr;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;
import static com.rescue.agent.ToolSupport.stringList;
import static com.rescue.agent.ToolSupport.unwrap;

/** 只读查询：平台连通、订单、模拟任务、客户、报备场景和报备记录 */
class QueryTools extends ToolFamily {

    /** 订单列表每行只留这些，整行太长（一页 20 单就能把上下文吃满） */
    private static final List<String> ORDER_ROW_FIELDS = List.of(
            "caseId", "caseStatus", "caseStatusName", "caseReptTime", "caseFromOrgId", "caseFromOrgName",
            "rescueType", "rescueCategory", "rescueCategoryName", "rescueCityName", "rescueAddress",
            "expdestAddress", "vehNo", "userName");

    static final List<String> TASK_FIELDS = List.of(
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
    private final OrderCheck check;
    private final ObjectMapper mapper;

    QueryTools(ExternalOrderController orders, ExternalAuthController auth, TaskService taskService, ReportController reports,
               ProblemReportCfgController reportCfg, ReportSimulationService reportSimulation, OrderCheck check,
               ObjectMapper mapper) {
        super(orders);
        this.orders = orders;
        this.auth = auth;
        this.taskService = taskService;
        this.reports = reports;
        this.reportCfg = reportCfg;
        this.reportSimulation = reportSimulation;
        this.check = check;
        this.mapper = mapper;
    }

    @Override
    List<AgentTool> tools() {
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

        return list;
    }
}
