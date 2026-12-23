package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.ToolSupport.bool;
import static com.rescue.agent.ToolSupport.boolArg;
import static com.rescue.agent.ToolSupport.compact;
import static com.rescue.agent.ToolSupport.enumOf;
import static com.rescue.agent.ToolSupport.intArg;
import static com.rescue.agent.ToolSupport.integer;
import static com.rescue.agent.ToolSupport.numArg;
import static com.rescue.agent.ToolSupport.number;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;

/** 坐席值班记录，和异常响应 */
class DutyTools extends ToolFamily {

    private final OrderDuty duty;
    private final OrderRespond respond;

    DutyTools(ExternalOrderController orders, OrderDuty duty, OrderRespond respond) {
        super(orders);
        this.duty = duty;
        this.respond = respond;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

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
}
