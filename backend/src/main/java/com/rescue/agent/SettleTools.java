package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.ToolSupport.bool;
import static com.rescue.agent.ToolSupport.boolArg;
import static com.rescue.agent.ToolSupport.compact;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;
import static com.rescue.agent.ToolSupport.stringList;

/** 核算：提交审核、走完整核算链、撤销、查询、退回、免核算 */
class SettleTools extends ToolFamily {

    private final OrderAudit audit;
    private final OrderSettlement settlement;
    private final OrderCostAdjust costAdjust;

    SettleTools(ExternalOrderController orders, OrderAudit audit, OrderSettlement settlement, OrderCostAdjust costAdjust) {
        super(orders);
        this.audit = audit;
        this.settlement = settlement;
        this.costAdjust = costAdjust;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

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

        return list;
    }
}
