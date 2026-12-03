package com.rescue.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一轮对话：系统提示 + 前端带来的文本历史 → 调模型 → 有 tool_calls 就执行再喂回去，直到模型给出文本答复。
 * 后端不存会话：前端每次把 user/assistant 文本历史整段带上来，工具调用的中间消息只活在这一轮里。
 */
@Slf4j
@Service
public class AgentService {

    /** 单个工具结果喂给模型的上限（字符），超了截断并注明 */
    static final int MAX_TOOL_CHARS = 8000;
    /** 返回给前端展示的工具结果预览上限 */
    static final int MAX_PREVIEW_CHARS = 2000;
    static final int MAX_HISTORY = 20;
    static final int MAX_USER_CHARS = 4000;

    private static final String SYSTEM_PROMPT = """
            你是「救援辅助系统」的操作助手，帮操作员用自然语言查询和操作 SOS 救援平台（测试环境）上的订单与模拟任务。
            当前时间：%s。回答一律用简体中文，简洁，先给结论。

            业务常识：
            - 订单号 caseId 是 13 位数字（如 2611032700003）；救援任务号 workId 来自订单的救援任务；本系统的模拟任务号形如 TASK_<毫秒时间戳>。
            - caseStatus（以 caseStatusName 为准展示）：0 未派单，10 已派单等待救援，20 供应商已签收，22 供应商已调度，36 已完成，40 已取消；其它中间态码值未确认，别猜。
            - rescueType：0 事故，1 故障。救援项目 rescueCategory：1 拖车，2 换胎，3 搭电，其它以订单里的 rescueCategoryName 为准。
            - 模拟任务按路线上报 GPS，开了自动技师流程时在 0%%/25%%/50%%/100%% 依次触发 签收/到达/开始/完成。
            - 坐席令牌由后端自动登录获取，用户不用提供 token。

            规则：
            - 只用工具查到的数据回答，查不到就直说，不要编造订单号、状态或数字。
            - 工具返回 error 时，把原因转述给用户；遇到超时 / 连不上，先调 platform_status 看网络。
            - 写操作（create_orders 建单、simulate_order / simulate_orders 跑模拟、resume_order 续跑、dispatch_order 派单调度、cancel_task 撤回技师、empty_run 空驶、retract_order 收回订单、submit_report 报备、task_control 暂停/继续/停止）不会立刻执行：工具做完预检后返回
              status=awaiting_user_confirmation 和一段说明，页面会给用户显示「确认执行」按钮。你要把说明里的要点
              （建几单、在哪、什么项目；会派单/调度谁、路线、是否自动走技师流程）简要告诉用户，请他点确认；不要说「已执行」，也不要为同一件事重复调用。
              预检返回 error（如订单已完成、技师正忙）就转述原因，不要换参数硬试。
            - 对话里以「【已执行】」「【已取消】」「【执行失败】」开头的是用户确认/取消后系统追加的结果，以它为准。
            - 用户没说用哪位技师时不要追问，simulate_order 会自动挑空闲的；没说速度、间隔等参数就用默认值。
            - 建单用 create_orders（写操作，同样先预览再确认）。没说项目就默认拖车、没说条数就 1 单、没说来源机构就用默认来源，
              这些都会写在确认说明里，不要追问。一次最多 10 单，多了就分几次。
            - 「派给 / 改派给某救援公司」「调度给某技师」但不跑模拟：用 dispatch_order（一张卡可以同时派单 + 调度；技师不限胡伟 / 陈）。
              要接着跑技师流程再 simulate_order：胡伟 / 陈用自己的 App 账号，1057 其他技师（技师王 / 岳京礼 / 张林林…）也能模拟，
              他们没有 App 账号，签收 / 到达 / 开始 / 完成由客服账号代点（确认卡上会写），不要因为技师不是胡伟 / 陈就拒绝或改人。
            - 用户要「只派单 / 派给某技师，先别跑」时也可以用 dispatch_order；simulate_order 的 stopAfter=dispatched 只是它的老写法。要「执行到签收 / 到达 / 开始」时带
              stopAfter=signed / arrived / started（订单会停在那一步，技师在平台上一直挂着这单，记得在回复里提醒）。不说就走完全程。
            - 订单停在中途（之前带停止点跑的、或模拟中途某步失败）要「接着跑 / 继续 / 走完」用 resume_order，不要再 simulate_order。
              不想跑完了：用户说「取消订单」就用 cancel_order（客服账号整单取消，订单变「已取消」）；
              要一次清理多单测试单（「把今天建的测试单都取消」）用 cancel_orders（默认找 AI助手今天建的单，一张确认卡）；
              要重来 / 把订单拿回来用 retract_order（收回，订单回到「未派单」，技师到达后也能收）；
              只想把技师撤回、订单留在救援公司用 cancel_task（技师到达前）；技师空驶结束用 empty_run（订单变「空驶」）。
              用户没说原因就用默认，不要追问。
              被别家签收 / 调度的单要模拟，直接 simulate_order：它会先收回再派给本系统的救援公司，确认卡上会写。
            - 一单用 simulate_order；两单及以上用 simulate_orders 一次批量（后台按技师排队跑，不用一单单问）。
              用户要「建完再模拟」时：先只调 create_orders；等对话里出现「【已执行】」并带回订单号后，再把这些订单号交给 simulate_orders。
            - 批量确认后在后台跑，问进度用 batch_status；要停止批量，告诉用户点进度卡上的「停止批量」（不再启动后面的单，在跑的照常跑完）。
            - 用户要「跑的过程中 / 到达时 / 签收后 报备 X」时，在 simulate_order 上带 reportScene（+ reportAt，默认到达），一张确认卡搞定，
              不要先模拟再单独 submit_report。
            - 报备用 submit_report（写操作，先预览再确认），直接把用户说的场景名 / 关键词交给它；匹配到多个或没有时它会列出候选，
              转给用户挑，不要自己猜。用户只问「能报哪些场景」时用 list_platform_report_scenes（companyId = 订单的 caseFromOrgId）。
              订单还没派给救援公司（或派给了别家）时平台不收报备，工具会说明原因，照实转述。
            - 问「做过哪些操作 / 某单之前做过什么 / 谁确认的」用 action_history（只记写操作，查询类不记）。
            - 问「某技师为什么接不了单 / 被哪单占着 / 技师空不空」用 tech_busy。
            - 「模拟报备」（本系统规则引擎、模拟记录页那套）不在这里做，用户要的话让他去「报备场景配置」页。
            """;

    private final LlmClient llm;
    private final AgentToolRegistry tools;
    private final PendingActions pendingActions;
    private final ObjectMapper mapper;
    private final int maxRounds;

    public AgentService(LlmClient llm, AgentToolRegistry tools, PendingActions pendingActions, ObjectMapper mapper,
                        @Value("${agent.max-rounds:8}") int maxRounds) {
        this.llm = llm;
        this.tools = tools;
        this.pendingActions = pendingActions;
        this.mapper = mapper;
        this.maxRounds = Math.max(1, maxRounds);
    }

    /** 免确认模式下一轮最多自动执行几个写操作，超过的照常等确认（防止模型理解错了连着动平台） */
    static final int MAX_AUTO_ACTIONS = 3;

    public Reply chat(List<Map<String, Object>> history, String owner) {
        return chat(history, owner, false);
    }

    /**
     * {@code owner}：当前登录用户名，待确认的写操作只能由他本人确认。
     * {@code autoConfirm}：页面打开了「免确认」——写操作预检通过就直接执行（照样走 PendingActions 登记 + 确认，操作记录不缺），
     * 执行结果交给模型和页面；一轮最多 {@link #MAX_AUTO_ACTIONS} 个，多出来的照常等确认。
     */
    public Reply chat(List<Map<String, Object>> history, String owner, boolean autoConfirm) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(msg("system", SYSTEM_PROMPT.formatted(
                com.rescue.util.PlatformTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm（EEEE）", java.util.Locale.CHINA)))));
        messages.addAll(sanitize(history));

        List<Step> steps = new ArrayList<>();
        List<Action> actions = new ArrayList<>();
        int autoRun = 0;
        if (autoConfirm) {
            messages.get(0).put("content", messages.get(0).get("content") + AUTO_CONFIRM_NOTE);
        }
        List<Map<String, Object>> toolDefs = tools.openAiTools();
        for (int round = 0; round < maxRounds; round++) {
            Map<String, Object> answer = llm.chat(messages, toolDefs);
            List<Map<String, Object>> calls = toolCalls(answer);
            if (calls.isEmpty()) {
                return new Reply(text(answer.get("content")), steps, actions);
            }
            messages.add(assistantWithCalls(answer, calls));
            for (Map<String, Object> call : calls) {
                Map<?, ?> fn = call.get("function") instanceof Map<?, ?> f ? f : Map.of();
                String name = String.valueOf(fn.get("name"));
                String args = fn.get("arguments") == null ? "" : String.valueOf(fn.get("arguments"));
                long start = System.currentTimeMillis();
                AgentToolRegistry.Result r = tools.invoke(name, args);
                long took = System.currentTimeMillis() - start;
                log.info("[agent] tool={} ok={} took={}ms args={}", name, r.ok(), took, args);
                Object payload = r.payload();
                if (r.ok() && r.data() instanceof PendingActions.Proposal proposal && autoConfirm && autoRun < MAX_AUTO_ACTIONS) {
                    autoRun++;
                    PendingActions.Pending p = pendingActions.register(owner, name, proposal, args);
                    Map<String, Object> outcome = new LinkedHashMap<>();
                    outcome.put("title", proposal.title());
                    try {
                        Object result = pendingActions.confirm(p.id(), owner);
                        actions.add(new Action(p.id(), name, proposal.title(), proposal.summary(), "done", result, null));
                        outcome.put("status", "executed");
                        outcome.put("note", "用户开了免确认，已经直接执行完毕，下面是执行结果");
                        outcome.put("result", result);
                    } catch (RuntimeException e) {
                        String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                        actions.add(new Action(p.id(), name, proposal.title(), proposal.summary(), "failed", null, err));
                        outcome.put("status", "failed");
                        outcome.put("error", err);
                    }
                    payload = outcome;
                } else if (r.ok() && r.data() instanceof PendingActions.Proposal proposal) {
                    PendingActions.Pending p = pendingActions.register(owner, name, proposal, args);
                    actions.add(new Action(p.id(), name, proposal.title(), proposal.summary(), "pending", null, null));
                    Map<String, Object> waiting = new LinkedHashMap<>();
                    waiting.put("status", "awaiting_user_confirmation");
                    waiting.put("title", proposal.title());
                    waiting.put("summary", proposal.summary());
                    waiting.put("note", autoConfirm
                            ? "这一轮自动执行的操作已达上限（" + MAX_AUTO_ACTIONS + " 个），这个要用户在页面上点「确认执行」，现在还没有执行"
                            : "已生成待确认操作，用户在页面上点「确认执行」后才会执行，现在还没有执行");
                    payload = waiting;
                }
                String json = toJson(payload);
                steps.add(new Step(name, args, r.ok(), r.error(), truncate(json, MAX_PREVIEW_CHARS), took));

                Map<String, Object> toolMsg = new LinkedHashMap<>();
                toolMsg.put("role", "tool");
                toolMsg.put("tool_call_id", String.valueOf(call.get("id")));
                toolMsg.put("content", truncate(json, MAX_TOOL_CHARS));
                messages.add(toolMsg);
            }
        }
        return new Reply("工具调用轮数超过上限（" + maxRounds + " 轮），已停止。可以把问题拆小一点再问。", steps, actions);
    }

    /** 只收 user / assistant 的纯文本，截掉过长的单条和过早的历史；最后一条必须是 user */
    static List<Map<String, Object>> sanitize(List<Map<String, Object>> history) {
        if (history == null || history.isEmpty()) throw new AgentException("消息为空");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : history) {
            Object role = m.get("role");
            Object content = m.get("content");
            if (!("user".equals(role) || "assistant".equals(role)) || content == null) continue;
            String c = String.valueOf(content);
            if (c.isBlank()) continue;
            out.add(msg((String) role, truncate(c, MAX_USER_CHARS)));
        }
        if (out.isEmpty() || !"user".equals(out.get(out.size() - 1).get("role"))) {
            throw new AgentException("最后一条消息必须是用户提问");
        }
        if (out.size() > MAX_HISTORY) out = new ArrayList<>(out.subList(out.size() - MAX_HISTORY, out.size()));
        // 截断后若以 assistant 开头，有的兼容服务会拒，丢掉开头的 assistant
        while (!out.isEmpty() && "assistant".equals(out.get(0).get("role"))) out.remove(0);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> toolCalls(Map<String, Object> answer) {
        Object calls = answer.get("tool_calls");
        if (!(calls instanceof List<?> list)) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : list) if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        return out;
    }

    /** 原样回传模型给的 tool_calls（id 要对上），content 为 null 时有的服务要求显式给空串 */
    private static Map<String, Object> assistantWithCalls(Map<String, Object> answer, List<Map<String, Object>> calls) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", "assistant");
        m.put("content", answer.get("content") == null ? "" : answer.get("content"));
        m.put("tool_calls", calls);
        return m;
    }

    private static Map<String, Object> msg(String role, String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    private static String text(Object content) {
        return content == null ? "" : String.valueOf(content).trim();
    }

    private String toJson(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            return String.valueOf(o);
        }
    }

    static String truncate(String s, int max) {
        if (s == null || s.length() <= max) return s;
        return s.substring(0, max) + "…（已截断，原长 " + s.length() + " 字符）";
    }

    public record Reply(String reply, List<Step> steps, List<Action> actions) {
    }

    /**
     * 这一轮的写操作。state：pending 等用户确认（前端渲染「确认执行 / 取消」）；
     * done / failed 免确认模式下已经直接执行了，带 result / error
     */
    public record Action(String id, String tool, String title, String summary, String state, Object result, String error) {
    }

    private static final String AUTO_CONFIRM_NOTE = """

            当前用户开了「免确认」：写操作工具预检通过后会**直接执行**，tool 结果里 status=executed 带执行结果、failed 带原因。
            所以只在用户明确要求时才调用写操作工具，不要为了「看看预览」去调；把执行结果如实告诉用户（不要再让他点确认）。
            一轮最多自动执行 3 个写操作，超出的仍会变成待确认（status=awaiting_user_confirmation）。""";

    /** 这一轮里执行过的一次工具调用，前端折叠展示 */
    public record Step(String tool, String arguments, boolean ok, String error, String preview, long tookMs) {
    }
}
