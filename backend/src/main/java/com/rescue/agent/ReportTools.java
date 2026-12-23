package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.ToolSupport.intArg;
import static com.rescue.agent.ToolSupport.integer;
import static com.rescue.agent.ToolSupport.numArg;
import static com.rescue.agent.ToolSupport.number;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;
import static com.rescue.agent.ToolSupport.stringList;

/** 给已有订单提交报备 */
class ReportTools extends ToolFamily {

    private final ReportFiling reportFiling;

    ReportTools(ExternalOrderController orders, ReportFiling reportFiling) {
        super(orders);
        this.reportFiling = reportFiling;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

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

        return list;
    }
}
