package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;

import java.util.ArrayList;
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
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;

/** H5 通道模拟：先发短信验证码，再启动。没有 {@link OrderH5} 就不注册 */
class H5Tools extends ToolFamily {

    private final OrderH5 h5;

    H5Tools(ExternalOrderController orders, OrderH5 h5) {
        super(orders);
        this.h5 = h5;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

        if (h5 != null) {
            list.add(new AgentTool("h5_prepare",
                    "H5 模拟第一步（写操作，需用户确认）：让技师走「技师 H5 页面」那条路（线下技师，不是 App）。没派单先派给救援机构 → "
                            + "改派成线下技师（executeFlag=3）→ 生成技师 H5 链接 → 给技师手机发短信验证码。签收要真实验证码，"
                            + "所以发完码要等用户把收到的码告诉你，再调 h5_start。30 分钟内再调一次只重发验证码。"
                            + "用户说「走 H5 / 用 H5 跑 / H5 模拟 / 线下技师」时用它，不要用 simulate_order。",
                    schema(Map.of(
                            "caseId", str("订单号或外部单号"),
                            "phone", str("技师手机号（收验证码的），默认 18912979138"),
                            "jisName", str("线下技师姓名，默认「H5测试技师」"),
                            "rescueOrgId", integer("未派单时派给哪家救援机构，默认 1057")), "caseId"), true,
                    args -> {
                        OrderH5.PreparePlan plan = h5.planPrepare(requireCaseId(args, "caseId"), strArg(args, "phone", null),
                                strArg(args, "jisName", null),
                                args.get("rescueOrgId") == null ? null : intArg(args, "rescueOrgId", 1057));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> h5.runPrepare(plan));
                    }));
            list.add(new AgentTool("h5_start",
                    "H5 模拟第二步（写操作，需用户确认）：用户把 h5_prepare 发出的短信验证码告诉你后调用。规划路线（没目的地就随机终点）→ "
                            + "以 H5 通道启动模拟：校验验证码 → 签收 → GPS 上报 → 到达 / 开始 / 完成自动走，照片按 H5 清单分步传。"
                            + "验证码错了 / 过期会报错并停掉任务，让用户 h5_prepare 重发。H5 任务不支持续跑（resume_order）。",
                    schema(Map.of(
                            "caseId", str("订单号或外部单号"),
                            "verifyCode", str("用户收到的短信验证码（4~8 位数字）"),
                            "speedKmh", integer("车速 km/h，默认 60（10~120）"),
                            "intervalSeconds", integer("GPS 上报间隔秒，默认 10（5~120）"),
                            "randomDestKm", number("订单没有目的地时随机终点的驾车里程 km，默认 5；用户指定公里数用 maxRouteKm"),
                            "maxRouteKm", number("只跑前 N km（用户说「跑 3 公里 / 只跑 N 公里 / 路线短一点」时填）：有目的地的单轨迹在 N km 处截断、技师流程压在这段里走完，平台上的目的地不改；没目的地的单直接按 N km 找随机终点。不填 = 跑全程"),
                            "uploadPhotos", bool("是否按 H5 清单分步传照片，默认 true"),
                            "stopAfter", enumOf("走到哪一步就停，默认 completed 走完", "signed", "arrived", "started", "completed")),
                            "caseId", "verifyCode"), true,
                    args -> {
                        OrderH5.StartPlan plan = h5.planStart(requireCaseId(args, "caseId"), strArg(args, "verifyCode", null),
                                (int) clamp(intArg(args, "speedKmh", 60), 10, 120),
                                (int) clamp(intArg(args, "intervalSeconds", 10), 5, 120),
                                clamp(numArg(args, "randomDestKm", 5), 0.5, 50),
                                maxRouteKm(args),
                                boolArg(args, "uploadPhotos", true),
                                OrderSimulation.normalizeStop(strArg(args, "stopAfter", null)));
                        return new PendingActions.Proposal(plan.title(), plan.summary(), () -> h5.runStart(plan));
                    }));
        }

        return list;
    }
}
