package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.ToolSupport.bool;
import static com.rescue.agent.ToolSupport.boolArg;
import static com.rescue.agent.ToolSupport.intArg;
import static com.rescue.agent.ToolSupport.integer;
import static com.rescue.agent.ToolSupport.requireStr;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;
import static com.rescue.agent.ToolSupport.stringList;

/** 小鹏多项目拆单：下单 / 核对 / 变更 / 取消 / 催单，和测试用例的自动执行。没配小鹏的那部分不注册 */
class XpengTools extends ToolFamily {

    private final XpengOrders xpeng;
    private final XpengCaseRunner xpengRunner;

    XpengTools(ExternalOrderController orders, XpengOrders xpeng, XpengCaseRunner xpengRunner) {
        super(orders);
        this.xpeng = xpeng;
        this.xpengRunner = xpengRunner;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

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

        return list;
    }
}
