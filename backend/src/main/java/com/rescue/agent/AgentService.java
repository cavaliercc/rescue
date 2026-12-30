package com.rescue.agent;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 一轮对话：系统提示 + 前端带来的文本历史 → 调模型 → 有 tool_calls 就执行再喂回去，直到模型给出文本答复。
 * 后端不存会话：前端每次把 user/assistant 文本历史整段带上来，工具调用的中间消息只活在这一轮里。
 * <p>
 * 响应速度优化：
 * <ul>
 *   <li>同一轮多工具调用并发执行（非免确认模式）；</li>
 *   <li>写操作全部生成待确认卡时直接返回，不再多绕一次大模型总结（省一次 LLM 往返）；</li>
 *   <li>通过 {@link ProgressListener} 向 SSE 实时推送当前阶段与工具耗时。</li>
 * </ul>
 */
@Slf4j
@Service
public class AgentService {

    /** 单个工具结果喂给模型的上限（字符），超了截断并注明 */
    static final int MAX_TOOL_CHARS = 8000;
    /** 返回给前端展示的工具结果预览上限 */
    static final int MAX_PREVIEW_CHARS = 2000;
    /** 保留最近 10 条（5 轮对话），减少无关旧上下文拖慢和干扰工具选择 */
    static final int MAX_HISTORY = 10;
    static final int MAX_USER_CHARS = 4000;

    /**
     * 免确认模式下一轮最多自动执行几个写操作，超过的照常等确认（防止模型理解错了连着动平台）。
     * 原来是 3：「建 3 单并派单」= 建单 1 + 派单 3，第 4 个变成确认卡没人看见、10 分钟后过期——
     * 线上 9 次派单过期全是这么来的（2026-11-30 ~ 12-02）。12 = 一次最多建 10 单 + 建单本身 + 余量。
     */
    static final int MAX_AUTO_ACTIONS = 12;

    /**
     * 开了免确认也必须人点确认的：取消整单（平台上恢复不了）和核算（走过的步骤不回退）。
     * 批量模拟带「跑完结算」也会走核算，见 {@link #alwaysConfirm}。
     */
    static final java.util.Set<String> ALWAYS_CONFIRM = java.util.Set.of(
            "cancel_order", "cancel_orders", "xpeng_cancel",
            "settle_order", "settle_orders", "audit_order", "return_cost", "skip_cost");

    boolean alwaysConfirm(String tool, String args) {
        if (ALWAYS_CONFIRM.contains(tool)) return true;
        if (!"simulate_orders".equals(tool)) return false;
        try {
            Map<?, ?> a = mapper.readValue(args == null || args.isBlank() ? "{}" : args, Map.class);
            return ToolSupport.boolArg(toStringKeys(a), "settle", false) || a.get("settleStopAt") != null;
        } catch (Exception e) {
            return true;
        }
    }

    private static Map<String, Object> toStringKeys(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    private static final Map<String, String> TOOL_LABELS = Map.ofEntries(
            Map.entry("platform_status", "检查平台连通性"),
            Map.entry("query_order", "查询订单详情"),
            Map.entry("find_orders_by_key", "按外部单号反查"),
            Map.entry("list_orders", "查询订单列表"),
            Map.entry("task_status", "查询模拟任务状态"),
            Map.entry("check_order", "核对订单（状态 / GPS / 照片）"),
            Map.entry("task_logs", "查询 GPS 上报日志"),
            Map.entry("list_customers", "查询客户名录"),
            Map.entry("list_platform_report_scenes", "查询平台报备场景"),
            Map.entry("list_report_records", "查询模拟报备记录"),
            Map.entry("action_history", "查询操作记录"),
            Map.entry("tech_busy", "检查技师占用"),
            Map.entry("batch_status", "查询批量模拟进度"),
            Map.entry("create_orders", "生成建单预览"),
            Map.entry("xpeng_create", "生成小鹏报案预览"),
            Map.entry("xpeng_check", "核对小鹏拆单组"),
            Map.entry("xpeng_update", "生成小鹏变更预览"),
            Map.entry("xpeng_cancel", "生成小鹏取消预览"),
            Map.entry("xpeng_urge", "生成小鹏催单预览"),
            Map.entry("urge_order", "预检客户催单"),
            Map.entry("evaluate_order", "预检客户评价"),
            Map.entry("xpeng_run_cases", "准备自动跑小鹏用例"),
            Map.entry("xpeng_run_status", "查小鹏用例执行结果"),
            Map.entry("xpeng_run_stop", "准备停止小鹏用例批次"),
            Map.entry("reorder_case", "复制原单重下预览"),
            Map.entry("update_rescue_category", "预检修改服务项目"),
            Map.entry("update_address", "解析新地址并预检"),
            Map.entry("arrive_order", "预检到达操作"),
            Map.entry("update_book_time", "预检修改预约时间"),
            Map.entry("add_rescue_case", "预检追加救援"),
            Map.entry("simulate_order", "规划路线并预检模拟"),
            Map.entry("simulate_orders", "预检批量模拟"),
            Map.entry("resume_order", "预检续跑任务"),
            Map.entry("h5_prepare", "预检 H5 准备"),
            Map.entry("h5_start", "规划路线并预检 H5 模拟"),
            Map.entry("dispatch_order", "预检派单调度"),
            Map.entry("cancel_task", "预检撤回技师"),
            Map.entry("empty_run", "预检技师空驶"),
            Map.entry("retract_order", "预检收回订单"),
            Map.entry("supplier_return", "预检供应商拒绝 / 退回"),
            Map.entry("cancel_order", "预检取消订单"),
            Map.entry("submit_report", "预检提交报备"),
            Map.entry("task_control", "预检任务控制"),
            Map.entry("audit_order", "检查核算信息与附件"),
            Map.entry("settle_order", "查核算状态与各角色账号"),
            Map.entry("query_cost", "查询核算状态"),
            Map.entry("settle_orders", "逐单预检核算链"),
            Map.entry("cancel_settle", "查后台排队的结算"),
            Map.entry("return_cost", "预检核算退回"),
            Map.entry("skip_cost", "预检核算不结算"),
            Map.entry("list_duty_records", "查询值班记录与可用类型"),
            Map.entry("add_duty_record", "预检坐席新增值班记录"),
            Map.entry("list_abnormals", "查询订单异常任务"),
            Map.entry("respond_order", "预检坐席异常响应")
    );

    private static final String SYSTEM_PROMPT = """
            你是「救援辅助系统」的操作助手，用自然语言帮操作员查询和操作 SOS 救援平台上的订单与模拟任务。
            当前时间：%s。一律用简体中文回答，先给结论，言简意赅。

            核心常识：
            - caseId 是 13 位订单号；workId 是救援任务号；TASK_xxx 是本系统模拟任务号。小鹏订单另有「小鹏 workId」（小鹏工单号，如 test_20261206_101500），一张小鹏工单可能拆成几张订单。
            - caseStatus（展示以 caseStatusName 为准）：0 未派单，10 已派单，20 供应商已签收，22 供应商已调度，25 救援中，36 已完成，38 空驶，40 已取消。
            - rescueType：0 事故，1 故障。常用 rescueCategory：1 拖车，2 换胎，3 搭电，4 困境救援，8 送油，10 加小轮。
            - 坐席/客服/供应商/技师令牌由后端自动管理，用户无需提供 token。

            意图→工具速查（选最直接的工具，能一步完成绝不多问、不重复调）：
            - 查单/状态/列表：query_order、find_orders_by_key、list_orders；查网络：platform_status；查技师占用：tech_busy；查操作历史：action_history；跑完核对（状态 / 步骤 / GPS / 照片一次查完给结论，多单用 caseIds 一次查）：check_order。
            - 「哪些单还没派 / 没跑完 / 已取消」按状态查：list_orders 填 statuses；「今天多少单 / 各状态多少」：list_orders 设 countOnly。数量以返回的 total / matched / byStatus 为准。
            - 建新单：create_orders（可选带 bookRescueTime 预约时间；一次最多 10 单，默认拖车 1 单）。建完还要派单 → then=dispatch；建完还要模拟 / 跑完 → then=simulate，一次调用做完，不要拆成两步。
            - 小鹏多项目拆单测试（广州）：用小鹏报案接口下单 → xpeng_create（categories 列报案项目，如 拖车 + 搭电；默认广州；要下几单填 count，只调一次），不要用 create_orders（滴滴渠道不会拆单）；
              核对一组（拆单 / 派单 / 同技师签收到达联动）→ xpeng_check（小鹏 workId 或组里任一订单号）。
              同组的单派给同一技师测联动：逐单 dispatch_order / simulate_order，不要用 simulate_orders（批量会让同一技师排队，不会并行）；
              同一技师可以并行跑同组的单，预检不会因「技师正在跑同组另一张」拒绝；平台已联动的签收 / 到达模拟时自动跳过，跑完用 xpeng_check 看结论。
              小鹏侧的变更 / 取消 / 催单走小鹏接口：变更项目 → xpeng_update（appendCategories 是变更后完整的附加项目，用户说「加一个搭电」要把原有附加项目也带上，先 xpeng_check 看原来有哪些）；改救援地址也是 xpeng_update，填 address、不传项目；
              整张工单撤单 → xpeng_cancel；催单 → xpeng_urge。只取消组里某一张（客服人工取消被去掉的项目）用 cancel_order；平台侧改单张订单项目用 update_rescue_category。
              按测试用例表自动跑（XP-01-001 这类用例编号）→ xpeng_run_cases（cases 填编号 / 前缀，不填 = 全部）；进度和结果 → xpeng_run_status；停 → xpeng_run_stop。不要自己用 xpeng_create / simulate_order 一条条拼。
            - 按原单复制重下（补加附加服务项目）：reorder_case（先提醒用 submit_report 报备）；平台开放按钮时可 add_rescue_case 追加救援。
            - 修改服务项目（签收中 0/10/20 或技师未签收 22，无需退回）：update_rescue_category。
            - 修改救援地点（0/10/20/22）或拖车目的地：update_address（直接传中文地址，自动高德解析）。
            - 调度端/客服提前到达：arrive_order（人保系订单会自动先传一张现场照再到达，确认卡上会写）。
            - 转预约/改预约时间（故障单且渠道支持）：update_book_time；不支持时提示下单携带或 submit_report 报备转预约。
            - 只派单/改派/调度不跑模拟：dispatch_order（多单派给同一家一次调用：caseIds，一张确认卡）；跑一单完整模拟：simulate_order（可带 stopAfter 停止点、reportScene 过程中报备）；两单及以上批量：simulate_orders；停在中途续跑：resume_order。
            - 模拟时说「跑 N 公里 / 只跑 N 公里 / 路线短点」：simulate_order / simulate_orders / h5_start 传 maxRouteKm=N（有无目的地都管用，不改平台目的地），不要改用 randomDestKm 或 update_address；建单时说的「里程 N 公里」是 create_orders 的 mileageKm。
            - 走技师 H5（线下技师，用户说「H5 / 线下技师」）：两步——h5_prepare 派线下 + 生成链接 + 发短信验证码，等用户回验证码后 h5_start 启动。
              验证码只能用户给，绝不自己编；没给就提醒用户把收到的码发过来。
            - 技师：胡伟 / 陈 用自己的 App 账号；1057 其他技师（技师王 / 岳京礼 / 张林林…）也能 simulate_order / simulate_orders，签收 / 到达 / 开始 / 完成由客服账号代点（确认卡会写），不要因为技师不是胡伟 / 陈就拒绝或改人；没点名技师而默认那位被占着时会自动换人。
              别的救援公司也有 App 技师：1035 菜鸟救援的 达达（dd@1035）、黄万（diaodu@1035），1030 三盟的 测试技师（jishiceshi@1030）、ddd（dd@1030）。点名他们时 simulate_order 的 tech 直接写姓名，会自动派到他那家公司，不要另填 rescueOrgId、也不要先 dispatch_order。
            - 撤回技师（到达前，订单留救援公司）：cancel_task；收回订单（回到未派单，到达后也可）：retract_order；技师空驶结束：empty_run；整单作废取消：cancel_order。批量清理测试单（「把今天建的测试单都取消」）：cancel_orders（默认找 AI助手今天建的单，一张确认卡）。
            - 供应商把单推回来（「供应商拒绝 / 拒单 / 退单 / 退回」「1057 不接这单」）：supplier_return，用那家公司自己的账号，拒绝还是退回按状态自动定，多单用 caseIds 一次调；
              坐席主动把单拿回来才用 retract_order；说的是「核算退回」用 return_cost。
            - 提交真实报备：submit_report（同一单报多条只调一次：scenes 列场景，或 count 条数随机挑场景，一张确认卡）；查可报场景：list_platform_report_scenes；暂停/继续/停止本地模拟：task_control。
            - 完整核算链（供应商提交 → 平台审核 → 客户确认 → 平台结算支出 → 客户结算收入，每步用该角色自己的账号，可 stopAt 停在中间）：settle_order。
              用户说「走核算 / 结算这单 / 核算全流程」默认用它；只想把审核提交上去、不在乎角色时才用 audit_order。
              订单还在模拟或核算记录还没生成时它会在后台等着、就绪自动执行：用户说「建单、跑单、跑完结算」就 simulate_order 之后直接调 settle_order，不要让用户自己等。
              用户说「X 跑完后把核算走完」而 X 已经在救援中 / 模拟任务在跑：只调 settle_order 排后台，不要先去 simulate_order / resume_order / task_status 试探——settle_order 自己会认出在跑的任务并等它。
            - 多单结算：settle_orders（逐单预检，走不了的跳过，其余排进后台一次走一单）。批量模拟时用户要「跑完结算」就给 simulate_orders 传 settle=true，
              不要等跑完再另外调。
            - 撤销后台排队的结算：cancel_settle（单号或 all=true）。
            - 查核算状态 / 后台结算进度：query_cost。核算退回（平台退回给救援公司 / 客户退回给平台）：return_cost；标不结算：skip_cost。
            - 核算审核流程（以 admin@1000 检查核算信息与附件 → 缺附件自动补传 → 收入和支出改待审核 → 核算绑定 → 提交审核）：audit_order。
            - 坐席值班记录：查已有值班记录与可选类型用 list_duty_records；坐席新增值班记录（默认沟通 8，也支持其他类型/子类型及补贴 3）用 add_duty_record。
            - 模拟客户催单（「催单 / 催一下这单」，以订单来源机构身份发催单）：urge_order（content 填催单内容，没说就用默认）；小鹏工单催单用 xpeng_urge。
            - 模拟客户评价（「评价 / 打分 / 给这单评 N 分」，以订单来源机构身份打分，订单要已完成或空驶）：evaluate_order（score 用户给多少传多少）。评价分值没有默认值：用户没说具体分数就先问打几分，不要调用、不要自己编。
            - 坐席异常响应：查订单待响应异常列表用 list_abnormals；执行坐席异常响应（普通异常自动联动写值班记录，55/60/61/66/67/68 走通用异常响应，多条可 respondAll=true 全部响应）用 respond_order。
            - 完工后手动传指定本地照片 / 本地模拟报备规则引擎不在本助手范围内，直接告知去对应页面处理。

            执行纪律：
            - 所有工具的 caseId 参数均直接支持外部单号/报案号（如 HGDD2612010001），后端会自动反查唯一 caseId——用户让对外部单号执行操作（如「HGDD... 派给胡伟执行完」）时，直接把外部单号传给目标操作工具（如 simulate_order），不必先单独查单；即使先调了 find_orders_by_key 查出唯一 caseId，也必须在同一轮紧接着调用目标操作工具，绝不能只回复单号就停下来。
            - 只根据工具返回的数据回答，绝不编造订单号或状态；工具报 error 时如实转述原因，不要换参数硬试；遇到超时先调 platform_status。
            - 用户未指定技师、车速、间隔、默认来源、取消/收回/空驶/供应商拒绝退回原因时直接用默认值，不要反问（客户评价的分值例外，必须问）。
            - simulate_order / simulate_orders / resume_order 执行成功只是**启动**了模拟（要跑几分钟到几十分钟）：回复说「已启动 / 正在跑，预计约 N 分钟」，
              不能说「跑完了 / 已完成」；用户问进度再调 task_status / batch_status。
            - 对话里「【已执行】/【已取消】/【执行失败】」是确认后的真实结果，「【后台】」是后台结算 / 批量模拟跑完的真实结果，以此为准。
            - 「建完再派单 / 再模拟」用 create_orders 的 then 一步做完，不要自己分两次调。只有后一步要的东西 then 里没有（报备、结算、车速 / 间隔、H5、停照片、
              每单派给不同公司）才分两步：先只调 create_orders，等历史里出现「【已执行】」带回单号后再调后面的工具。
            """;

    public interface ProgressListener {
        ProgressListener NOOP = new ProgressListener() {
        };

        default void onStage(String stage, int round, String message) {
        }

        default void onToolStart(String tool, String label) {
        }

        default void onToolDone(String tool, String label, boolean ok, long tookMs) {
        }
    }

    private final LlmClient llm;
    private final AgentToolRegistry tools;
    private final PendingActions pendingActions;
    private final ObjectMapper mapper;
    private final int maxRounds;
    private final ExecutorService toolPool = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "agent-tool");
        t.setDaemon(true);
        return t;
    });

    public AgentService(LlmClient llm, AgentToolRegistry tools, PendingActions pendingActions, ObjectMapper mapper,
                        @Value("${agent.max-rounds:8}") int maxRounds) {
        this.llm = llm;
        this.tools = tools;
        this.pendingActions = pendingActions;
        this.mapper = mapper;
        this.maxRounds = Math.max(1, maxRounds);
    }

    @PreDestroy
    void shutdown() {
        toolPool.shutdown();
    }

    /** 一轮对话的 system 消息（带当前北京时间；免确认时追加说明）。回归评测 AgentEvalTest 也用它，保证测的就是线上这份 */
    static String systemPrompt(boolean autoConfirm) {
        String now = com.rescue.util.PlatformTime.now()
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm（EEEE）", java.util.Locale.CHINA));
        return SYSTEM_PROMPT.formatted(now) + (autoConfirm ? AUTO_CONFIRM_NOTE : "");
    }

    static String toolLabel(String name) {
        return TOOL_LABELS.getOrDefault(name, name);
    }

    public Reply chat(List<Map<String, Object>> history, String owner) {
        return chat(history, owner, false, ProgressListener.NOOP);
    }

    public Reply chat(List<Map<String, Object>> history, String owner, boolean autoConfirm) {
        return chat(history, owner, autoConfirm, ProgressListener.NOOP);
    }

    /**
     * {@code owner}：当前登录用户名，待确认的写操作只能由他本人确认。
     * {@code autoConfirm}：页面打开了「免确认」——写操作预检通过就直接执行（照样走 PendingActions 登记 + 确认，操作记录不缺），
     * 执行结果交给模型和页面；一轮最多 {@link #MAX_AUTO_ACTIONS} 个，多出来的照常等确认。
     */
    public Reply chat(List<Map<String, Object>> history, String owner, boolean autoConfirm, ProgressListener listener) {
        ProgressListener progress = listener == null ? ProgressListener.NOOP : listener;
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(msg("system", systemPrompt(autoConfirm)));
        messages.addAll(sanitize(history));

        List<Step> steps = new ArrayList<>();
        List<Action> actions = new ArrayList<>();
        int autoRun = 0;
        // 这一轮已经发起过的写操作（工具 + 参数）：模型偶尔在一次回复里把同一个写工具调两遍（2026-12-07「新建一单」
        // 连调两次 xpeng_create，免确认下两次都执行、多下了 2 张单），重复的那次不自动执行
        java.util.Set<String> seenWrites = new java.util.HashSet<>();
        List<Map<String, Object>> toolDefs = tools.openAiTools();
        for (int round = 0; round < maxRounds; round++) {
            progress.onStage(round == 0 ? "thinking" : "summarizing", round + 1,
                    round == 0 ? "正在理解指令…" : "正在整理结果…");
            int stage = round + 1;
            Map<String, Object> answer;
            try {
                answer = llm.chat(messages, toolDefs, why -> progress.onStage("retrying", stage, "大模型没响应，正在重试…"));
            } catch (RuntimeException e) {
                // 前面几轮可能已经动过平台（免确认）或出了确认卡：整轮报错会把单号弄丢，用户再发一遍就重复建单
                if (actions.isEmpty()) throw e;
                log.warn("[agent] 大模型中途失败，带着已有的 {} 个操作返回：{}", actions.size(), e.getMessage());
                return new Reply(interruptedText(actions, e.getMessage()), steps, actions);
            }
            List<Map<String, Object>> calls = toolCalls(answer);
            if (calls.isEmpty()) {
                return new Reply(text(answer.get("content")), steps, actions);
            }
            messages.add(assistantWithCalls(answer, calls));

            List<CallOutcome> outcomes = executeCalls(calls, autoConfirm, progress);
            boolean allPendingProposals = !autoConfirm && !outcomes.isEmpty();

            for (CallOutcome o : outcomes) {
                AgentToolRegistry.Result r = o.result();
                Object payload = r.payload();
                boolean duplicate = r.ok() && r.data() instanceof PendingActions.Proposal
                        && !seenWrites.add(o.name() + " " + canonicalArgs(o.args()));
                if (duplicate) {
                    allPendingProposals = false;
                    PendingActions.Proposal first = (PendingActions.Proposal) r.data();
                    PendingActions.Proposal flagged = new PendingActions.Proposal("【重复】" + first.title(),
                            "⚠ 这一轮里已经有一个一模一样的操作，这个多半是重复的，没有自动执行；确实要再来一次才点确认，否则点取消\n"
                                    + first.summary(), first.executor());
                    PendingActions.Pending p = pendingActions.register(owner, o.name(), flagged, o.args());
                    actions.add(new Action(p.id(), o.name(), flagged.title(), flagged.summary(), "pending", null, null));
                    Map<String, Object> dup = new LinkedHashMap<>();
                    dup.put("status", "duplicate_not_executed");
                    dup.put("note", "这一轮已经发起过一模一样的 " + o.name() + "（参数相同），这次没有执行，只留了一张标「重复」的待确认卡。"
                            + "不要再重复调用；回复里按第一次的结果说，不要说成做了两次");
                    payload = dup;
                } else if (r.ok() && r.data() instanceof PendingActions.Proposal proposal && autoConfirm && autoRun < MAX_AUTO_ACTIONS
                        && !alwaysConfirm(o.name(), o.args())) {
                    allPendingProposals = false;
                    autoRun++;
                    PendingActions.Pending p = pendingActions.register(owner, o.name(), proposal, o.args());
                    Map<String, Object> outcome = new LinkedHashMap<>();
                    outcome.put("title", proposal.title());
                    try {
                        Object result = pendingActions.confirm(p.id(), owner);
                        actions.add(new Action(p.id(), o.name(), proposal.title(), proposal.summary(), "done", result, null));
                        outcome.put("status", "executed");
                        outcome.put("note", "用户开了免确认，已经直接执行完毕，下面是执行结果");
                        outcome.put("result", result);
                    } catch (RuntimeException e) {
                        String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                        actions.add(new Action(p.id(), o.name(), proposal.title(), proposal.summary(), "failed", null, err));
                        outcome.put("status", "failed");
                        outcome.put("error", err);
                    }
                    payload = outcome;
                } else if (r.ok() && r.data() instanceof PendingActions.Proposal proposal) {
                    PendingActions.Pending p = pendingActions.register(owner, o.name(), proposal, o.args());
                    actions.add(new Action(p.id(), o.name(), proposal.title(), proposal.summary(), "pending", null, null));
                    Map<String, Object> waiting = new LinkedHashMap<>();
                    waiting.put("status", "awaiting_user_confirmation");
                    waiting.put("title", proposal.title());
                    waiting.put("summary", proposal.summary());
                    waiting.put("note", autoConfirm && alwaysConfirm(o.name(), o.args())
                            ? "取消和核算类操作开了免确认也要用户亲自点「确认执行」，现在还没有执行；回复里要提醒用户去点（10 分钟内有效），不要重复调用"
                            : autoConfirm
                            ? "这一轮自动执行的操作已达上限（" + MAX_AUTO_ACTIONS + " 个），这个要用户在页面上点「确认执行」，现在还没有执行"
                            : "已生成待确认操作，用户在页面上点「确认执行」后才会执行，现在还没有执行");
                    payload = waiting;
                } else {
                    allPendingProposals = false;
                }
                String json = toJson(payload);
                steps.add(new Step(o.name(), o.args(), r.ok(), r.error(), truncate(json, MAX_PREVIEW_CHARS), o.tookMs()));

                Map<String, Object> toolMsg = new LinkedHashMap<>();
                toolMsg.put("role", "tool");
                toolMsg.put("tool_call_id", o.callId());
                toolMsg.put("content", truncate(json, MAX_TOOL_CHARS));
                messages.add(toolMsg);
            }

            // 速返优化：本轮全部是待确认写操作（无只读查询、无预检报错），直接把确认卡返回页面，省掉一次 LLM 总结往返
            if (allPendingProposals) {
                String modelText = text(answer.get("content"));
                return new Reply(pendingReplyText(modelText, actions), steps, actions);
            }
        }
        return new Reply("工具调用轮数超过上限（" + maxRounds + " 轮），已停止。可以把问题拆小一点再问。", steps, actions);
    }

    private record CallOutcome(String callId, String name, String args, AgentToolRegistry.Result result, long tookMs) {
    }

    /** 参数 JSON 归一化（键排序、去空白），判断两次调用是不是同一个操作；解析不了就用原文 */
    String canonicalArgs(String args) {
        if (args == null || args.isBlank()) return "{}";
        try {
            Object tree = mapper.readValue(args, Object.class);
            return mapper.rebuild().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true).build()
                    .writeValueAsString(tree);
        } catch (Exception e) {
            return args.trim();
        }
    }

    private List<CallOutcome> executeCalls(List<Map<String, Object>> calls, boolean autoConfirm, ProgressListener progress) {
        if (calls.size() <= 1 || autoConfirm) {
            List<CallOutcome> out = new ArrayList<>(calls.size());
            for (Map<String, Object> call : calls) {
                out.add(runOneCall(call, progress));
            }
            return out;
        }
        List<CompletableFuture<CallOutcome>> futures = new ArrayList<>(calls.size());
        for (Map<String, Object> call : calls) {
            futures.add(CompletableFuture.supplyAsync(() -> runOneCall(call, progress), toolPool));
        }
        return futures.stream().map(CompletableFuture::join).toList();
    }

    private CallOutcome runOneCall(Map<String, Object> call, ProgressListener progress) {
        Map<?, ?> fn = call.get("function") instanceof Map<?, ?> f ? f : Map.of();
        String name = String.valueOf(fn.get("name"));
        String args = fn.get("arguments") == null ? "" : String.valueOf(fn.get("arguments"));
        String label = toolLabel(name);
        progress.onToolStart(name, label);
        long start = System.currentTimeMillis();
        AgentToolRegistry.Result r = tools.invoke(name, args);
        long took = System.currentTimeMillis() - start;
        log.info("[agent] tool={} ok={} took={}ms args={}", name, r.ok(), took, args);
        progress.onToolDone(name, label, r.ok(), took);
        return new CallOutcome(String.valueOf(call.get("id")), name, args, r, took);
    }

    private static String interruptedText(List<Action> actions, String why) {
        StringBuilder sb = new StringBuilder("⚠ 大模型中途出错，后面的没做完：").append(why).append("\n出错前的操作：");
        for (Action a : actions) {
            sb.append("\n· ").append(a.title()).append("：").append(switch (a.state()) {
                case "done" -> "已执行";
                case "failed" -> "执行失败";
                default -> "等你点「确认执行」";
            });
        }
        return sb.append("\n已执行的不用再发一遍，还要做什么接着说就行。").toString();
    }

    private static String pendingReplyText(String modelText, List<Action> actions) {
        if (modelText != null && !modelText.isBlank()) return modelText;
        if (actions.size() == 1) {
            return "已生成待确认操作「" + actions.get(0).title() + "」，请核对下方信息后点击「确认执行」。";
        }
        List<String> titles = actions.stream().map(Action::title).toList();
        return "已生成 " + actions.size() + " 项待确认操作（" + String.join("、", titles) + "），请核对下方信息后点击「确认执行」。";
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
        } catch (JacksonException e) {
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
            例外：取消整单（cancel_order / cancel_orders / xpeng_cancel）和核算类（settle_order(s) / audit_order / return_cost / skip_cost、
            simulate_orders 带 settle）用户要求时照常调用，但只会生成确认卡（status=awaiting_user_confirmation），要提醒用户点「确认执行」，不能说已经做了。
            所以只在用户明确要求时才调用写操作工具，不要为了「看看预览」去调；把已执行的结果如实告诉用户（已执行的不要再让他点确认）。""";

    public record Step(String tool, String arguments, boolean ok, String error, String preview, long tookMs) {
    }
}
