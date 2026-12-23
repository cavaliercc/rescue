package com.rescue.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import static com.rescue.agent.ToolSupport.pick;
import static com.rescue.agent.ToolSupport.requireStr;
import static com.rescue.agent.ToolSupport.schema;
import static com.rescue.agent.ToolSupport.str;
import static com.rescue.agent.ToolSupport.strArg;
import static com.rescue.agent.ToolSupport.stringList;

/** 任务与批次：暂停 / 继续 / 停止、批量模拟及进度、操作记录、技师占用 */
class TaskTools extends ToolFamily {

    private final TaskService taskService;
    private final BatchSimulation batches;
    private final ActionLog actionLog;
    private final TechBusy techBusy;
    private final ObjectMapper mapper;

    TaskTools(ExternalOrderController orders, TaskService taskService, BatchSimulation batches, ActionLog actionLog,
              TechBusy techBusy, ObjectMapper mapper) {
        super(orders);
        this.taskService = taskService;
        this.batches = batches;
        this.actionLog = actionLog;
        this.techBusy = techBusy;
        this.mapper = mapper;
    }

    @Override
    List<AgentTool> tools() {
        List<AgentTool> list = new ArrayList<>();

        list.add(new AgentTool("task_control",
                "暂停 / 继续 / 停止一个 GPS 模拟任务（写操作，需用户确认）。停止后不能继续。",
                schema(Map.of(
                        "taskId", str("任务号 TASK_xxx 或 workId"),
                        "action", enumOf("pause 暂停，resume 继续，stop 停止", "pause", "resume", "stop")),
                        "taskId", "action"), true,
                args -> {
                    String id = requireStr(args, "taskId");
                    String action = requireStr(args, "action");
                    TaskService.TaskStatus st = taskService.getStatus(id);
                    String state = String.valueOf(st.getState());
                    String verb = switch (action) {
                        case "pause" -> "暂停";
                        case "resume" -> "继续";
                        case "stop" -> "停止";
                        default -> throw new IllegalArgumentException("action 只能是 pause / resume / stop");
                    };
                    boolean ok = switch (action) {
                        case "pause" -> "running".equals(state);
                        case "resume" -> "paused".equals(state);
                        default -> "running".equals(state) || "paused".equals(state);
                    };
                    if (!ok) throw new IllegalStateException("任务 " + st.getTaskId() + " 当前是 " + state + "，不能" + verb);
                    String summary = verb + "任务 " + st.getTaskId() + "（订单 " + st.getCaseId() + "，进度 " + st.getProgress()
                            + "%，签收/到达/开始/完成：" + mark(st.isSigned()) + mark(st.isArrived()) + mark(st.isStarted())
                            + mark(st.isCompleted()) + "）" + ("stop".equals(action) ? "。停止后不能继续，平台订单停在当前状态" : "");
                    String taskId = st.getTaskId();
                    return new PendingActions.Proposal(verb + "任务 " + taskId, summary, () -> {
                        switch (action) {
                            case "pause" -> taskService.pause(taskId);
                            case "resume" -> taskService.resume(taskId);
                            default -> taskService.stop(taskId);
                        }
                        return pick(mapper.convertValue(taskService.getStatus(taskId), Map.class), QueryTools.TASK_FIELDS);
                    });
                }));

        Map<String, Object> batchProps = new LinkedHashMap<>();
        batchProps.put("caseIds", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "要模拟的订单号或外部单号，2~" + BatchSimulation.MAX_ORDERS + " 个"));
        batchProps.put("techs", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "用哪几位技师：hu 胡伟、chen 陈（App 账号），也可以写 1057 别的技师姓名（技师王 / 岳京礼 / 张林林…，"
                        + "步骤由客服账号代点），或别的救援公司的 App 技师（达达 / 黄万 / 测试技师 / ddd，单子派到他那家）。"
                        + "不填 = 1057 所有绑了车、本系统手上没任务的技师一起分（hu / chen 之外的由客服代点）"));
        batchProps.put("speedKmh", number("GPS 模拟车速 km/h，默认 60"));
        batchProps.put("intervalSeconds", integer("上报间隔秒，默认 10（5~120）"));
        batchProps.put("autoTechnicianFlow", bool("是否自动走 签收→到达→开始→完成，默认 true"));
        batchProps.put("uploadPhotos", bool("救援过程中是否分步上传照片，默认 true"));
        batchProps.put("randomDestKm", number("没有目的地的单随机终点的驾车里程 km，默认 5；用户指定公里数用 maxRouteKm"));
        batchProps.put("maxRouteKm", number("每单" + "只跑前 N km（用户说「跑 3 公里 / 只跑 N 公里 / 路线短一点」时填）：有目的地的单轨迹在 N km 处截断、技师流程压在这段里走完，平台上的目的地不改；没目的地的单直接按 N km 找随机终点。不填 = 跑全程"));
        batchProps.put("rescueOrgId", integer("未派单的单派给哪家救援机构，默认 1057"));
        batchProps.put("stopAfter", enumOf("每单走到哪一步就停，取值同 simulate_order；停在中途时每位技师只能分到一单",
                "dispatched", "signed", "arrived", "started", "completed"));
        batchProps.put("settle", bool("每单跑完后是否自动走核算链（settle_order 的逻辑，后台等核算记录生成、一次走一单），默认 false；"
                + "用户说「跑完结算 / 跑完把核算走完」时设 true"));
        batchProps.put("settleStopAt", enumOf("自动结算走到哪一步，同 settle_order 的 stopAt，默认 settled",
                "submitted", "audited", "confirmed", "settled"));
        list.add(new AgentTool("simulate_orders",
                "批量模拟多单（写操作，需用户确认）：每位技师一条队列，一单跑完再启动他的下一单，各位技师并行；"
                        + "已调度的单只给派单技师，其余轮流分。确认后在后台跑，立刻返回批次号，用 batch_status 看进度。"
                        + "只有一单时用 simulate_order。",
                schema(batchProps, "caseIds"), true,
                args -> {
                    List<String> ids = stringList(args.get("caseIds")).stream().map(this::resolveCaseId).toList();
                    List<String> techs = stringList(args.get("techs"));
                    BatchSimulation.Params params = new BatchSimulation.Params(ids, techs,
                            args.get("rescueOrgId") == null ? null : intArg(args, "rescueOrgId", 1057),
                            clamp(numArg(args, "speedKmh", 60), 10, 120),
                            (int) clamp(intArg(args, "intervalSeconds", 10), 5, 120),
                            clamp(numArg(args, "randomDestKm", 5), 0.5, 50),
                            boolArg(args, "autoTechnicianFlow", true),
                            boolArg(args, "uploadPhotos", true),
                            OrderSimulation.normalizeStop(strArg(args, "stopAfter", null)),
                            boolArg(args, "settle", false) || args.get("settleStopAt") != null
                                    ? OrderSettlement.normalizeStop(strArg(args, "settleStopAt", null)) : null,
                            maxRouteKm(args));
                    BatchSimulation.Plan plan = batches.plan(params);
                    return new PendingActions.Proposal(plan.title(), plan.summary(),
                            () -> batches.start(plan, AgentController.currentUser()));
                }));

        list.add(new AgentTool("action_history",
                "AI助手写操作的记录（建单 / 模拟 / 报备 / 任务控制）：谁、什么时候、确认执行了什么、结果如何，最新的在前。"
                        + "keyword 可填订单号查某单做过什么；status 可选 done 成功 / partial 跑完但有用例没通过 / failed 失败 / cancelled 取消 / expired 过期 / pending 待确认。",
                schema(Map.of(
                        "keyword", str("关键词，一般是订单号"),
                        "tool", str("只看某个工具，如 simulate_order / create_orders / submit_report"),
                        "status", enumOf("状态", "done", "partial", "failed", "cancelled", "expired", "pending"),
                        "limit", integer("条数，默认 10，最多 30"))), false,
                args -> {
                    Map<String, Object> page = actionLog.list(null, strArg(args, "tool", null), strArg(args, "status", null),
                            strArg(args, "keyword", null), 1, (int) clamp(intArg(args, "limit", 10), 1, 30));
                    Object rows = page.get("rows");
                    List<Map<String, Object>> out = new ArrayList<>();
                    if (rows instanceof List<?> l) {
                        for (Object o : l) {
                            if (!(o instanceof Map<?, ?> r)) continue;
                            Map<String, Object> m = new LinkedHashMap<>();
                            for (String k : List.of("createdAt", "owner", "tool", "title", "status", "durationMs", "error")) {
                                m.put(k, r.get(k));
                            }
                            String result = r.get("result") == null ? null : String.valueOf(r.get("result"));
                            m.put("result", result != null && result.length() > 300 ? result.substring(0, 300) + "…" : result);
                            out.add(m);
                        }
                    }
                    Map<String, Object> res = new LinkedHashMap<>();
                    res.put("total", page.get("total"));
                    res.put("rows", out);
                    if (Boolean.FALSE.equals(page.get("persistent"))) res.put("note", "操作记录表不可用，只有日志");
                    return res;
                }));

        list.add(new AgentTool("tech_busy",
                "查技师在平台上被哪几单占着（平台规定一人同时只能一个执行中任务，签收新单失败「技师已经有执行中的任务」时用它查原因）。"
                        + "默认按技师绑定的车实时查（不到 1 秒）；用户要「全面扫描 / 查得全一点」时带 deep=true，按报案日期扫最近 days 天（十来秒）。"
                        + "不传 tech 查全部技师。",
                schema(Map.of(
                        "tech", str("hu 胡伟 / chen 陈 / 技师姓名或编号（如 技师王），不传查救援公司 1057 全部绑了车的技师"),
                        "deep", bool("全面扫描：扫最近 days 天报案的在途订单，能查到调度时没带车的单，慢"),
                        "days", integer("deep 时扫最近几天报案的单，默认 14，最多 60"))), false,
                args -> techBusy.check(strArg(args, "tech", null), intArg(args, "days", 14), boolArg(args, "deep", false))));

        list.add(new AgentTool("batch_status",
                "批量模拟的进度：每单分给谁、等待 / 启动中 / 模拟中 / 已跑完 / 失败 / 跳过，以及签收到完成走到哪。不传批次号看最近一批。",
                schema(Map.of("batchId", str("批次号 BATCH_xxx，可省略"))), false,
                args -> batches.status(strArg(args, "batchId", null))));

        return list;
    }

    private static String mark(boolean b) {
        return b ? "✓" : "·";
    }
}
