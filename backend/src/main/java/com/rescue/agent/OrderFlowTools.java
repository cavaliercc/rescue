package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.ToolSupport.bool;
import static com.rescue.agent.ToolSupport.boolArg;
import static com.rescue.agent.ToolSupport.enumOf;
import static com.rescue.agent.ToolSupport.intArg;
import static com.rescue.agent.ToolSupport.integer;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;
import static com.rescue.agent.ToolSupport.stringList;

/** 订单流转：派单、撤回任务、空驶、取消（单张 / 批量）、收回 */
class OrderFlowTools extends ToolFamily {

    private final OrderDispatch dispatch;
    private final OrderClosing closing;
    private final OrderBatchCancel batchCancel;
    private final SupplierReturn supplierReturn;

    OrderFlowTools(ExternalOrderController orders, OrderDispatch dispatch, OrderClosing closing, OrderBatchCancel batchCancel,
                   SupplierReturn supplierReturn) {
        super(orders);
        this.dispatch = dispatch;
        this.closing = closing;
        this.batchCancel = batchCancel;
        this.supplierReturn = supplierReturn;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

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

        if (supplierReturn != null) {
            list.add(new AgentTool("supplier_return",
                    "供应商拒绝 / 退回订单（写操作，需用户确认）：以救援公司自己的调度账号把派给它的单推回平台。已派单、还没签收的是「拒绝」，"
                            + "已签收、还没调度的是「退回」，按订单状态自动判断；已调度但技师没到达的先撤回技师再退回，不要另外调 cancel_task。"
                            + "用户说「供应商 / 某公司 拒绝、拒单、退单、退回这单」时用它；坐席把单收回用 retract_order，核算退回用 return_cost。"
                            + "多单一次调用、一张确认卡：caseIds 列出全部单号。退回后不自动改派，要换一家再用 dispatch_order。",
                    schema(Map.of(
                            "caseId", str("订单号或外部单号（一单时用）"),
                            "caseIds", Map.of("type", "array", "items", Map.of("type", "string"),
                                    "description", "多单时的全部单号，最多 " + SupplierReturn.MAX_BATCH + " 单"),
                            "rejectOnly", bool("用户明说「拒绝 / 拒单 / 不接」时填 true：已经签收、拒绝不了就报出来，不改成退回；其它说法不填"),
                            "company", str("用户点名的救援公司编号或名称（如 1057），只用来核对单在不在它手里；没点名不填"),
                            "reason", str("原因编号或名称（平台字典），用户没说就不填，默认「其它」：1 车主取消，2 联系不上车主，3 无法施救，4 其它，5 不在服务区域内，6 无救援车或无技师，7 空驶里程太长，8 没有地库车，9 没有落地平板"),
                            "remark", str("备注，用户没说就不填"))), true,
                    args -> {
                        List<String> ids = new ArrayList<>();
                        for (String raw : stringList(args.get("caseIds"))) ids.add(resolveCaseId(raw));
                        if (args.get("caseId") != null) ids.add(0, requireCaseId(args, "caseId"));
                        ids = ids.stream().distinct().toList();
                        boolean rejectOnly = boolArg(args, "rejectOnly", false);
                        String company = strArg(args, "company", null);
                        String reason = strArg(args, "reason", null);
                        String remark = strArg(args, "remark", null);
                        if (ids.size() > 1) {
                            SupplierReturn.Batch batch = supplierReturn.planMany(ids, rejectOnly, company, reason, remark);
                            return new PendingActions.Proposal(batch.title(), batch.summary(), () -> supplierReturn.runMany(batch));
                        }
                        SupplierReturn.Plan plan = supplierReturn.plan(ids.isEmpty() ? requireCaseId(args, "caseId") : ids.get(0),
                                rejectOnly, company, reason, remark);
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> supplierReturn.run(plan));
                    }));
        }

        return list;
    }
}
