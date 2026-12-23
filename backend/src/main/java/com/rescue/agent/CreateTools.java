package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.service.TaskService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.ToolSupport.bool;
import static com.rescue.agent.ToolSupport.boolArg;
import static com.rescue.agent.ToolSupport.clamp;
import static com.rescue.agent.ToolSupport.enumOf;
import static com.rescue.agent.ToolSupport.intArg;
import static com.rescue.agent.ToolSupport.integer;
import static com.rescue.agent.ToolSupport.maxRouteKm;
import static com.rescue.agent.ToolSupport.numArg;
import static com.rescue.agent.ToolSupport.number;
import static com.rescue.agent.ToolSupport.requireStr;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;
import static com.rescue.agent.ToolSupport.stringList;

/** 建测试订单，建完可以接着派单或模拟 */
class CreateTools extends ToolFamily {

    private final TaskService taskService;
    private final OrderCreation creation;
    private final OrderSimulation simulation;
    private final OrderDispatch dispatch;
    private final BatchSimulation batches;
    /** 全部工具（注册完才会用到）：建完接着派单 / 模拟，借的是那两个工具的预检 */
    private final List<AgentTool> all;

    CreateTools(ExternalOrderController orders, TaskService taskService, OrderCreation creation, OrderSimulation simulation,
                OrderDispatch dispatch, BatchSimulation batches, List<AgentTool> all) {
        super(orders);
        this.taskService = taskService;
        this.creation = creation;
        this.simulation = simulation;
        this.dispatch = dispatch;
        this.batches = batches;
        this.all = all;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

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
                            () -> then.run(creation.run(plan), (tool, toolArgs) -> propose(all, tool, toolArgs)));
                }));

        return list;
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

    /** 直接调另一个写工具做预检，拿到它的待执行操作 */
    private static PendingActions.Proposal propose(List<AgentTool> tools, String name, Map<String, Object> args) {
        AgentTool tool = tools.stream().filter(t -> t.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalStateException("没有工具 " + name));
        return (PendingActions.Proposal) tool.handler().apply(args);
    }
}
