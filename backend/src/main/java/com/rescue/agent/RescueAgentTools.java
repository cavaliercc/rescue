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
 * 第一阶段的工具：全部只读。直接调现有 controller / service 的 Java 方法（不绕 HTTP），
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
    private final ObjectMapper mapper;

    public RescueAgentTools(ExternalOrderController orders,
                            ExternalAuthController auth,
                            TaskService taskService,
                            ReportController reports,
                            ProblemReportCfgController reportCfg,
                            ReportSimulationService reportSimulation,
                            ObjectMapper mapper) {
        this.orders = orders;
        this.auth = auth;
        this.taskService = taskService;
        this.reports = reports;
        this.reportCfg = reportCfg;
        this.reportSimulation = reportSimulation;
        this.mapper = mapper;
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
                    String today = LocalDate.now().toString();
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

        return list;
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
