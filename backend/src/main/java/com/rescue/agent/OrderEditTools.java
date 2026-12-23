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
import static com.rescue.agent.ToolSupport.requireStr;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;

/** 改订单：客户催单 / 评价，改救援项目、预约时间、地址，补到达，加项目，照原单重建 */
class OrderEditTools extends ToolFamily {

    private final OrderInsurer insurer;
    private final OrderOperations operations;
    private final OrderCreation creation;

    OrderEditTools(ExternalOrderController orders, OrderInsurer insurer, OrderOperations operations, OrderCreation creation) {
        super(orders);
        this.insurer = insurer;
        this.operations = operations;
        this.creation = creation;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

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

        return list;
    }
}
