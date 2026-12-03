package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.TaskService;
import com.rescue.util.ExternalRetCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

/**
 * 完整核算链（{@code settle_order}）：每一步用那个角色自己的账号，照平台前端 v3.0 case-account-info 的按钮走。
 *
 * <p>核算状态（收入 / 支出各一个）：-1 待提交、0 待审核、1 待确认、2 待结算、3 已结算、9 不结算。
 * 2026-12-03 在 2612032700021（来源 1016、派 1057、搭电）上逐步实测：</p>
 * <ol>
 *   <li>供应商核算员（200103，hesuan123@1057）{@code oms/rescueOrgCost/rescueOrgCommit}（multipart）：-1/-1 → 0/0；</li>
 *   <li>平台核算员（100111）先 {@code oms/lockCase} 绑定，再 {@code oms/agentCost/agentCommit}（multipart）——<b>一次只推一侧</b>：
 *       第一次支出 0→1，第二次收入 0→1（这时平台回「待提交/待确认不容许绑定操作」，不绑也能提交）；</li>
 *   <li>客户核算员（3005，hesuan@1016）{@code oms/insurerCost/insurerConfirm}：收入、支出一起 → 2 待结算；</li>
 *   <li>平台核算员绑定后 {@code oms/agentCost/agentAccount}：支出 → 3；</li>
 *   <li>客户核算员 {@code oms/insurerCost/insurerPay}：收入 → 3。</li>
 * </ol>
 * <p>和 {@link OrderAudit}（audit_order）的区别：那条用管理员账号把状态强改回待审核再提交，这条不改状态、按角色一步步推。</p>
 */
@Slf4j
@Component
public class OrderSettlement {

    public enum Step {
        PROVIDER_COMMIT("供应商核算员提交支出", "submitted"),
        PLATFORM_COMMIT("平台核算员审核提交（支出、收入各一次）", "audited"),
        CUSTOMER_CONFIRM("客户核算员确认", "confirmed"),
        PLATFORM_SETTLE("平台核算员结算支出", null),
        CUSTOMER_PAY("客户核算员结算收入", "settled");

        final String label;
        final String stopKey;

        Step(String label, String stopKey) {
            this.label = label;
            this.stopKey = stopKey;
        }
    }

    static final Map<String, String> STOP_LABEL = Map.of(
            "submitted", "供应商提交后", "audited", "平台审核后", "confirmed", "客户确认后", "settled", "两边都结算");

    static final String DEFAULT_REMARK = "【AI助手】核算链测试";

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final ExternalAuthController auth;
    private final CostAccounts accounts;
    private final RestTemplate http;
    private final String baseUrl;

    private TaskService taskService;
    private TaskScheduler scheduler;
    private ActionLog actionLog = ActionLog.NOOP;
    private SettleWaitStore store;
    /** 后台等着结算的单：caseId → 等待器 */
    private final Map<String, Waiter> waiting = new ConcurrentHashMap<>();
    /** 后台等待：每隔多久看一次、最长等多久（单测改小） */
    Duration pollEvery = Duration.ofSeconds(30);
    Duration maxWait = Duration.ofMinutes(45);
    /** 已经能走的单（批量核算）多久看一次锁空没空 */
    Duration readyEvery = Duration.ofSeconds(5);
    /** 模拟任务不在跑、订单又没完成，再宽限这么久（任务刚结束时平台状态可能还没跟上） */
    Duration idleGrace = Duration.ofSeconds(90);

    @Autowired(required = false)
    void setTaskService(TaskService taskService) {
        this.taskService = taskService;
    }

    @Autowired(required = false)
    void setScheduler(TaskScheduler scheduler) {
        this.scheduler = scheduler;
    }

    @Autowired(required = false)
    void setStore(SettleWaitStore store) {
        this.store = store;
    }

    @Autowired(required = false)
    void setActionLog(ActionLog actionLog) {
        this.actionLog = actionLog == null ? ActionLog.NOOP : actionLog;
    }

    /** 核算记录还没生成（订单刚完成时平台要算一会儿） */
    static class CostNotReady extends IllegalStateException {
        CostNotReady(String msg) {
            super(msg);
        }
    }

    @Autowired
    public OrderSettlement(ExternalOrderController orders, ExternalCaller caller, ExternalAuthController auth,
                           CostAccounts accounts, RestTemplate http,
                           @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.orders = orders;
        this.caller = caller;
        this.auth = auth;
        this.accounts = accounts;
        this.http = http;
        this.baseUrl = baseUrl;
    }

    /** 一侧的核算状态 */
    record Side(Integer status, String name) {
        int code() {
            return status == null ? Integer.MIN_VALUE : status;
        }

        /** 这一侧要核算：没有记录（自费事故单没有收入）或不结算（9）都不算 */
        boolean on() {
            return status != null && status != 9;
        }

        String text() {
            if (status == null) return "无";
            return (name == null || name.isBlank() ? "未知" : name) + "（" + status + "）";
        }
    }

    record Cost(Side expense, Side income, Object expenseTotal, Object incomeTotal, Object incomeBase,
                String costAcctId, int isSendRepair, String dealer, String completedCity) {
    }

    public record Plan(String caseId, String statusName, long supplierOrgId, String supplierOrgName,
                       long customerOrgId, Cost cost, List<Step> steps, String stopAt,
                       PlatformAccounts.Pick platform, CostAccounts.Account supplier, CostAccounts.Account customer,
                       String remark, String waitFor) {

        /** 是否要先在后台等（订单还在跑 / 核算记录还没生成） */
        public boolean deferred() {
            return waitFor != null;
        }

        public String title() {
            return "核算全流程 " + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "；救援公司 " + supplierOrgName + "（" + supplierOrgId
                    + "）；来源客户 " + customerOrgId + "）");
            if (deferred()) {
                lines.add("· 现在：" + waitFor + "。确认后在后台等（每 30 秒看一次，最长 45 分钟），就绪后按当时的实际核算状态自动走下面的步骤，"
                        + "结果记在「操作记录」里，也可以问「" + caseId + " 核算到哪了」");
            } else {
                lines.add("· 当前核算状态：支出 " + cost.expense().text() + " " + cost.expenseTotal() + " 元；收入 "
                        + cost.income().text() + " " + cost.incomeTotal() + " 元");
            }
            int n = 1;
            for (Step s : steps) {
                String who = switch (s) {
                    case PROVIDER_COMMIT -> supplier.label();
                    case CUSTOMER_CONFIRM, CUSTOMER_PAY -> customer.label();
                    case PLATFORM_COMMIT, PLATFORM_SETTLE -> platform.loginName();
                };
                lines.add("· " + n++ + ". " + s.label + "：" + who);
            }
            if (platform != null && platform.note() != null) lines.add("· 平台账号：" + platform.note());
            lines.add("· 停在：" + STOP_LABEL.get(stopAt) + "；备注：" + remark);
            lines.add("· 每一步用该角色自己的账号，不强改状态；结算后平台上改不回来");
            return String.join("\n", lines);
        }
    }

    // ── 预检 ────────────────────────────────────────────────────

    public Plan plan(String caseId, String stopArg, String remarkArg) {
        return plan(caseId, stopArg, remarkArg, true);
    }

    /** {@code mayWait=false}：后台等待到点后重新预检用，这时必须已经能直接执行 */
    Plan plan(String caseId, String stopArg, String remarkArg, boolean mayWait) {
        if (mayWait && waiting.containsKey(caseId)) {
            throw new IllegalStateException("订单 " + caseId + " 已经在后台等着走核算了（" + waiting.get(caseId).state + "），不用重复提交");
        }
        String stopAt = stopArg == null || stopArg.isBlank() ? "settled" : stopArg.trim().toLowerCase();
        if (!STOP_LABEL.containsKey(stopAt)) {
            throw new IllegalArgumentException("stopAt 只能是 submitted / audited / confirmed / settled，收到：" + stopArg);
        }
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        int status = OrderSimulation.statusOf(order);
        String waitFor = null;
        if (status == 40) throw new IllegalStateException("订单 " + caseId + " 已取消，没有核算");
        if (status != 36 && status != 38) {
            List<String> running = taskService == null ? List.of() : taskService.activeTaskIds(caseId, null);
            if (!mayWait || running.isEmpty() || scheduler == null) {
                throw new IllegalStateException("订单 " + caseId + " 是「" + statusName + "」，完成（36）或空驶（38）后才有核算记录"
                        + (mayWait && running.isEmpty() ? "；这单也没有在跑的模拟任务，不会自己完成" : ""));
            }
            waitFor = "订单还是「" + statusName + "」，模拟任务 " + String.join("、", running) + " 在跑，等它跑完、核算记录生成";
        }
        Integer toOrg = OrderSimulation.intOrNull(order.get("caseToOrgId"));
        Integer fromOrg = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
        if (toOrg == null || fromOrg == null) throw new IllegalStateException("订单 " + caseId + " 缺救援公司或来源客户");

        PlatformAccounts.Pick platform = PlatformAccounts.pick(auth, PlatformAccounts.audit(),
                ExternalAuthController.Account.ADMIN, ExternalAuthController.Account.CS);
        Cost cost = FRESH;
        if (waitFor == null) {
            try {
                cost = readCost(caseId, platform.account());
            } catch (CostNotReady e) {
                if (!mayWait || scheduler == null) throw e;
                waitFor = "订单已「" + statusName + "」，核算记录还没生成（平台要算一两分钟）";
            }
        }
        List<Step> steps = stepsFor(cost, stopAt);
        if (steps.isEmpty()) {
            throw new IllegalStateException("订单 " + caseId + " 的核算已经到「" + STOP_LABEL.get(stopAt) + "」了（支出 "
                    + cost.expense().text() + "，收入 " + cost.income().text() + "），不用再走");
        }

        CostAccounts.Account supplier = null;
        CostAccounts.Account customer = null;
        if (steps.contains(Step.PROVIDER_COMMIT)) {
            supplier = accounts.find(toOrg, CostAccounts.PROVIDER_HESUAN);
            if (supplier == null) throw missing("救援公司 " + toOrg + "（" + OrderSimulation.str(order.get("caseToOrgName")) + "）的供应商核算员", CostAccounts.PROVIDER_HESUAN);
        }
        if (steps.contains(Step.CUSTOMER_CONFIRM) || steps.contains(Step.CUSTOMER_PAY)) {
            customer = accounts.find(fromOrg, CostAccounts.CUSTOMER_HESUAN);
            if (customer == null) throw missing("来源客户 " + fromOrg + " 的客户核算员", CostAccounts.CUSTOMER_HESUAN);
        }
        String remark = remarkArg == null || remarkArg.isBlank() ? DEFAULT_REMARK : remarkArg.trim();
        return new Plan(caseId, statusName, toOrg, OrderSimulation.str(order.get("caseToOrgName")), fromOrg, cost, steps,
                stopAt, platform, supplier, customer, remark, waitFor);
    }

    /** 批量模拟预检：跑完要走核算到 stopAt，这对救援公司 / 来源客户的账号得配齐；缺了抛异常 */
    public void requireAccounts(long toOrg, long fromOrg, String stopAt) {
        List<Step> steps = stepsFor(FRESH, stopAt);
        PlatformAccounts.pick(auth, PlatformAccounts.audit(), ExternalAuthController.Account.ADMIN, ExternalAuthController.Account.CS);
        if (steps.contains(Step.PROVIDER_COMMIT) && accounts.find(toOrg, CostAccounts.PROVIDER_HESUAN) == null) {
            throw missing("救援公司 " + toOrg + " 的供应商核算员", CostAccounts.PROVIDER_HESUAN);
        }
        if ((steps.contains(Step.CUSTOMER_CONFIRM) || steps.contains(Step.CUSTOMER_PAY))
                && accounts.find(fromOrg, CostAccounts.CUSTOMER_HESUAN) == null) {
            throw missing("来源客户 " + fromOrg + " 的客户核算员", CostAccounts.CUSTOMER_HESUAN);
        }
    }

    /** 规范 stopAt：空 = settled；不认识抛异常 */
    public static String normalizeStop(String arg) {
        String stopAt = arg == null || arg.isBlank() ? "settled" : arg.trim().toLowerCase();
        if (!STOP_LABEL.containsKey(stopAt)) {
            throw new IllegalArgumentException("stopAt 只能是 submitted / audited / confirmed / settled，收到：" + arg);
        }
        return stopAt;
    }

    /** 还没核算记录时按「刚完成、两边都待提交」排步骤 */
    static final Cost FRESH = new Cost(new Side(-1, "待提交"), new Side(-1, "待提交"), null, null, null, "", 0, "", "");

    IllegalStateException missing(String who, String module) {
        List<String> names = accounts.loginNames();
        return new IllegalStateException("没有" + who + "账号（平台角色模块 " + module + "），在 .env 的 EXTERNAL_RESCUE_COST_ACCOUNTS 里加上"
                + "（账号:密码;账号:密码，机构和角色登录后自动识别）" + (names.isEmpty() ? "；现在一个都没配" : "；现在配了 " + names));
    }

    /** 从当前状态算出还要走哪几步（到 stopAt 为止）；状态不在正常链路上（被退回等）就拒 */
    static List<Step> stepsFor(Cost cost, String stopAt) {
        int e = cost.expense().code();
        int i = cost.income().code();
        for (Side s : List.of(cost.expense(), cost.income())) {
            int c = s.code();
            if (s.status() != null && c != 9 && (c < -1 || c > 3)) {
                throw new IllegalStateException("核算状态「" + s.text() + "」不在正常链路上（申诉等），请到平台处理，或用 audit_order 改回待审核");
            }
        }
        List<Step> cut = new ArrayList<>();
        for (Step s : Step.values()) {
            if (needed(s, cost)) cut.add(s);
            if (stopAt.equals(s.stopKey)) break;
        }
        return cut;
    }

    /** 按当前状态这一步还要不要走（9 不结算的一侧不算）；执行时每步前再判断一次——平台可能自己跳步（空驶单审核后直接到待结算） */
    static boolean needed(Step s, Cost cost) {
        int e = cost.expense().code();
        int i = cost.income().code();
        boolean eOn = cost.expense().on();
        boolean iOn = cost.income().on();
        return switch (s) {
            case PROVIDER_COMMIT -> eOn && e == -1 || iOn && i == -1;
            case PLATFORM_COMMIT -> eOn && e <= 0 || iOn && i <= 0;
            case CUSTOMER_CONFIRM -> iOn && i <= 1;
            case PLATFORM_SETTLE -> eOn && e <= 2;
            case CUSTOMER_PAY -> iOn && i <= 2;
        };
    }

    // ── 执行 ────────────────────────────────────────────────────

    public Map<String, Object> run(Plan plan) {
        if (plan.deferred()) return schedule(plan, AgentController.currentUser());
        List<String> done = new ArrayList<>();
        ExternalAuthController.Account pa = plan.platform().account();
        String acct = PlatformAccounts.acctId(auth, pa);
        String myAcctId = acct == null ? "" : acct;
        try {
            for (Step s : plan.steps()) {
                final Cost c = readCost(plan.caseId(), pa);
                if (!needed(s, c)) {
                    done.add("· " + s.label + "：不用走（现在支出 " + c.expense().text() + "，收入 " + c.income().text() + "），跳过");
                    log.info("[agent] 核算链 {} {} 跳过：支出 {} 收入 {}", plan.caseId(), s, c.expense().code(), c.income().code());
                    continue;
                }
                switch (s) {
                    case PROVIDER_COMMIT -> {
                        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
                        form.add("caseId", plan.caseId());
                        form.add("attachmentDesc", plan.remark());
                        form.add("executeFlag", "");
                        check(accounts.call(plan.supplier(), "供应商提交核算",
                                t -> postMultipart("/api/oms/rescueOrgCost/rescueOrgCommit", form, t, "供应商提交核算")));
                    }
                    case PLATFORM_COMMIT -> {
                        // agentCommit 多数时候一次只推一侧（先支出后收入），有时两侧一起；每次提交后重读，
                        // 看着提交完了再隔 1.5 s 复读一次（防读到瞬时状态），最多提交三次
                        Cost now = c;
                        int commits = 0;
                        while (true) {
                            if (!needsCommit(now)) {
                                pause(1500);
                                Cost again = readCost(plan.caseId(), pa);
                                if (!needsCommit(again)) break;
                                log.info("[agent] 核算链 {} 复读发现还没审核完：支出 {} 收入 {}", plan.caseId(),
                                        again.expense().code(), again.income().code());
                                now = again;
                            }
                            if (commits == 3) {
                                throw new IllegalStateException("提交三次还没审核完（支出 " + now.expense().text() + "，收入 " + now.income().text() + "）");
                            }
                            if (!myAcctId.equals(now.costAcctId())) tryLock(plan.caseId(), pa, myAcctId);
                            MultiValueMap<String, Object> form = commitForm(plan, now);
                            check(PlatformAccounts.call(caller, pa, "平台审核提交",
                                    t -> postMultipart("/api/oms/agentCost/agentCommit", form, t, "平台审核提交")));
                            commits++;
                            Cost after = readCost(plan.caseId(), pa);
                            if (sameStatus(after, now)) {
                                pause(1500);
                                after = readCost(plan.caseId(), pa);
                            }
                            log.info("[agent] 核算链 {} agentCommit 第 {} 次：支出 {}→{} 收入 {}→{}", plan.caseId(), commits,
                                    now.expense().code(), after.expense().code(), now.income().code(), after.income().code());
                            if (sameStatus(after, now)) {
                                throw new IllegalStateException("平台回成功但核算状态没变（支出 " + after.expense().text()
                                        + "，收入 " + after.income().text() + "）");
                            }
                            now = after;
                        }
                    }
                    case CUSTOMER_CONFIRM -> {
                        if (c.income().code() != 1) {
                            throw new IllegalStateException("收入是「" + c.income().text() + "」，客户确认要等「待确认（1）」");
                        }
                        Map<String, Object> body = new LinkedHashMap<>();
                        body.put("caseId", plan.caseId());
                        body.put("totalCost", c.incomeBase() == null ? 0 : c.incomeBase());
                        check(accounts.call(plan.customer(), "客户确认",
                                t -> postJson("/api/oms/insurerCost/insurerConfirm", body, t, "客户确认")));
                    }
                    case PLATFORM_SETTLE -> {
                        if (c.expense().code() != 2) {
                            throw new IllegalStateException("支出是「" + c.expense().text() + "」，平台结算要等「待结算（2）」");
                        }
                        if (!myAcctId.equals(c.costAcctId())) tryLock(plan.caseId(), pa, myAcctId);
                        check(PlatformAccounts.call(caller, pa, "平台结算支出",
                                t -> postJson("/api/oms/agentCost/agentAccount", Map.of("caseId", plan.caseId()), t, "平台结算支出")));
                    }
                    case CUSTOMER_PAY -> {
                        if (c.income().code() != 2) {
                            throw new IllegalStateException("收入是「" + c.income().text() + "」，客户结算要等「待结算（2）」");
                        }
                        Map<String, Object> body = new LinkedHashMap<>();
                        body.put("caseId", plan.caseId());
                        body.put("incomeBaseCost", c.incomeBase() == null ? 0 : c.incomeBase());
                        check(accounts.call(plan.customer(), "客户结算",
                                t -> postJson("/api/oms/insurerCost/insurerPay", body, t, "客户结算")));
                    }
                }
                Cost after = readCost(plan.caseId(), pa);
                done.add("✓ " + s.label + " → 支出 " + after.expense().text() + "，收入 " + after.income().text());
                log.info("[agent] 核算链 {} {} 完成：支出 {} 收入 {}", plan.caseId(), s, after.expense().code(), after.income().code());
            }
        } catch (RuntimeException e) {
            String prefix = done.isEmpty() ? "" : "已完成：" + String.join("；", done) + "。";
            throw new IllegalStateException(prefix + "失败：" + e.getMessage(), e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("done", done);
        return out;
    }

    // ── 后台等待 ────────────────────────────────────────────────

    /** 单条 settle_order 要等：确认后排进后台 */
    Map<String, Object> schedule(Plan plan, String owner) {
        enqueue(rowOf(plan, owner), pollEvery);
        log.info("[agent] 核算链 {} 排到后台等待（{}），发起人 {}", plan.caseId(), plan.waitFor(), owner);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("scheduled", true);
        out.put("done", List.of("已排上后台：" + plan.waitFor() + "；就绪后自动走到「" + STOP_LABEL.get(plan.stopAt())
                + "」，最长等 " + maxWait.toMinutes() + " 分钟，结果记在操作记录里"));
        return out;
    }

    private static SettleWaitStore.Row rowOf(Plan plan, String owner) {
        return new SettleWaitStore.Row(plan.caseId(), owner, plan.stopAt(), plan.remark(), plan.waitFor(), plan.summary(),
                plan.platform().account().name(), Instant.now());
    }

    /**
     * 批量模拟里一单跑完：排进后台等核算记录生成再走（批量预检时已核过账号）。
     * 返回给批次看的说明；排不上抛异常。
     */
    public String enqueueAfterSimulation(String caseId, String stopAt, String owner, String why) {
        PlatformAccounts.Pick p = PlatformAccounts.pick(auth, PlatformAccounts.audit(),
                ExternalAuthController.Account.ADMIN, ExternalAuthController.Account.CS);
        String summary = why + "，跑完自动走核算到「" + STOP_LABEL.get(stopAt) + "」";
        enqueue(new SettleWaitStore.Row(caseId, owner, stopAt, DEFAULT_REMARK, "等核算记录生成", summary,
                p.account().name(), Instant.now()), pollEvery);
        return "已排上后台结算（到「" + STOP_LABEL.get(stopAt) + "」）";
    }

    /** 排进后台：firstDelay 后第一次看、之后同样间隔；同一单只能排一个；落库以便重启后接着等 */
    void enqueue(SettleWaitStore.Row row, Duration every) {
        if (scheduler == null) throw new IllegalStateException("后台调度不可用，等订单完成、核算记录生成后再走");
        Waiter w = new Waiter(row);
        if (waiting.putIfAbsent(row.caseId(), w) != null) {
            throw new IllegalStateException("订单 " + row.caseId() + " 已经在后台等着走核算了");
        }
        if (store != null) store.save(row);
        w.future = scheduler.scheduleWithFixedDelay(w, Instant.now().plus(every), every);
    }

    /** 后端起来后：读回没等完的单，接着等（开始时间沿用原来的，最长等待照旧算） */
    @EventListener(ApplicationReadyEvent.class)
    public void resumeSaved() {
        if (store == null || scheduler == null) return;
        for (SettleWaitStore.Row r : store.all()) {
            if (waiting.containsKey(r.caseId())) continue;
            Waiter w = new Waiter(r);
            waiting.put(r.caseId(), w);
            w.future = scheduler.scheduleWithFixedDelay(w, Instant.now().plus(pollEvery), pollEvery);
            log.info("[agent] 核算链 {} 后端重启后接着在后台等（发起人 {}）", r.caseId(), r.owner());
        }
    }

    /** 后台等着的单（query_cost 用） */
    public String waitingState(String caseId) {
        Waiter w = waiting.get(caseId);
        return w == null ? null : w.state;
    }

    /** 最近结束的后台结算：caseId → 结果一句话（内存里，最多留 200 条） */
    private final Map<String, String> recentOutcome = new ConcurrentHashMap<>();

    /** 这单后台结算的情况：还在等 / 结束的结果（内存里没有就查操作记录，重启后也在）；都没有返回 null */
    public String settleStatus(String caseId) {
        String w = waitingState(caseId);
        if (w != null) return "后台等：" + w;
        String mem = recentOutcome.get(caseId);
        if (mem != null) return mem;
        for (ActionLog.Background b : actionLog.background(null, caseId, null, 5)) {
            if (!"settle_order".equals(b.tool())) continue;
            String outcome = outcomeLabel(b.status()) + "：" + b.text();
            remember(caseId, outcome);
            return outcome;
        }
        return null;
    }

    static String outcomeLabel(String status) {
        return switch (status) {
            case "done" -> "完成";
            case "cancelled" -> "撤销";
            default -> "失败";
        };
    }

    private void remember(String caseId, String outcome) {
        if (recentOutcome.size() >= 200) recentOutcome.keySet().stream().findFirst().ifPresent(recentOutcome::remove);
        recentOutcome.put(caseId, outcome);
    }

    // ── 撤销 ────────────────────────────────────────────────────

    public record CancelPlan(Map<String, String> targets) {
        public String title() {
            return targets.size() == 1 ? "撤销后台结算 " + targets.keySet().iterator().next() : "撤销后台结算 " + targets.size() + " 单";
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("撤销后台排队的核算（还没走的步骤都不走了，已经走完的步骤不会回退）：");
            targets.forEach((id, st) -> lines.add("· " + id + "：" + st));
            lines.add("· 正在执行的那一单会等它这一轮走完再撤（那时它可能已经结束，就不用撤了）");
            return String.join("\n", lines);
        }
    }

    /** caseId 为空 = 全部 */
    public CancelPlan planCancel(String caseId) {
        if (waiting.isEmpty()) throw new IllegalStateException("后台没有在排队的结算");
        Map<String, String> targets = new LinkedHashMap<>();
        if (caseId == null || caseId.isBlank()) {
            waiting.forEach((id, w) -> targets.put(id, w.state));
        } else {
            Waiter w = waiting.get(caseId);
            if (w == null) {
                String last = settleStatus(caseId);
                throw new IllegalStateException("订单 " + caseId + " 不在后台排队" + (last == null ? "" : "（已经结束：" + last + "）")
                        + "；现在排着的：" + String.join("、", waiting.keySet()));
            }
            targets.put(caseId, w.state);
        }
        return new CancelPlan(targets);
    }

    public Map<String, Object> runCancel(CancelPlan plan, String who) {
        List<String> done = new ArrayList<>();
        execLock.lock(); // 拿到锁 = 没有哪一单正在执行
        try {
            for (String id : plan.targets().keySet()) {
                Waiter w = waiting.get(id);
                if (w == null) {
                    String last = settleStatus(id);
                    done.add("· " + id + "：已经结束了（" + (last == null ? "看操作记录" : last) + "），不用撤");
                    continue;
                }
                w.finish("cancelled", null, "被 " + who + " 撤销，剩下的核算步骤没走");
                done.add("✓ " + id + "：已撤销");
            }
        } finally {
            execLock.unlock();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("done", done);
        return out;
    }

    /** 后台一次只走一单的核算（同一批账号并发操作平台容易互相打架）；拿不到锁这一轮就跳过，不发请求 */
    final java.util.concurrent.locks.ReentrantLock execLock = new java.util.concurrent.locks.ReentrantLock();

    final class Waiter implements Runnable {
        final SettleWaitStore.Row row;
        volatile String state;
        volatile ScheduledFuture<?> future;
        Instant idleSince;
        boolean finished;

        Waiter(SettleWaitStore.Row row) {
            this.row = row;
            this.state = row.why() == null || row.why().isBlank() ? "排队中" : row.why();
        }

        ExternalAuthController.Account account() {
            try {
                return ExternalAuthController.Account.valueOf(row.account());
            } catch (RuntimeException e) {
                return ExternalAuthController.Account.ADMIN;
            }
        }

        @Override
        public void run() {
            if (!execLock.tryLock()) return;
            try {
                step();
            } finally {
                execLock.unlock();
            }
        }

        private void step() {
            if (finished) return;
            try {
                String notReady = notReady(this);
                if (notReady == null) {
                    state = "正在执行";
                    Plan fresh = plan(row.caseId(), row.stopAt(), row.remark(), false);
                    finish("done", OrderSettlement.this.run(fresh), null);
                } else if (Duration.between(row.createdAt(), Instant.now()).compareTo(maxWait) > 0) {
                    finish("failed", null, "等了 " + maxWait.toMinutes() + " 分钟还没就绪（" + notReady + "），没走核算");
                } else {
                    state = notReady;
                }
            } catch (RuntimeException e) {
                finish("failed", null, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        }

        void finish(String status, Object result, String error) {
            finished = true;
            ScheduledFuture<?> f = future;
            if (f != null) f.cancel(false);
            waiting.remove(row.caseId(), this);
            if (store != null) store.delete(row.caseId());
            long ms = Duration.between(row.createdAt(), Instant.now()).toMillis();
            String label = outcomeLabel(status);
            log.info("[agent] 核算链 {} 后台{}：{}", row.caseId(), label, error == null ? result : error);
            remember(row.caseId(), label + "：" + (error != null ? error : lastLine(result)));
            PendingActions.Pending p = new PendingActions.Pending(UUID.randomUUID().toString(), row.owner(), "settle_order",
                    new PendingActions.Proposal("核算全流程 " + row.caseId() + "（后台等待后执行）",
                            row.summary() == null ? "" : row.summary(), () -> null),
                    row.createdAt(), "{\"caseId\":\"" + row.caseId() + "\",\"stopAt\":\"" + row.stopAt() + "\"}");
            actionLog.proposed(p);
            actionLog.finished(p.id(), status, result, error, ms);
        }
    }

    @SuppressWarnings("unchecked")
    private static String lastLine(Object result) {
        if (result instanceof Map<?, ?> m && m.get("done") instanceof List<?> l && !l.isEmpty()) {
            return String.valueOf(l.get(l.size() - 1)).replaceFirst("^✓ ", "");
        }
        return String.valueOf(result);
    }

    /** null = 可以走了；否则是还在等什么。订单取消 / 模拟任务停了订单又没完成 → 抛异常结束等待 */
    private String notReady(Waiter w) {
        String caseId = w.row.caseId();
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        int status = OrderSimulation.statusOf(order);
        String name = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 40) throw new IllegalStateException("订单已取消，没走核算");
        if (status != 36 && status != 38) {
            List<String> running = taskService == null ? List.of() : taskService.activeTaskIds(caseId, null);
            if (!running.isEmpty()) {
                w.idleSince = null;
                return "订单还是「" + name + "」，模拟任务 " + String.join("、", running) + " 在跑";
            }
            if (w.idleSince == null) w.idleSince = Instant.now();
            if (Duration.between(w.idleSince, Instant.now()).compareTo(idleGrace) > 0) {
                throw new IllegalStateException("模拟任务已经不在跑了，订单还是「" + name + "」，没走核算");
            }
            return "模拟任务刚结束，订单还是「" + name + "」";
        }
        try {
            readCost(caseId, w.account());
            return null;
        } catch (CostNotReady e) {
            return "订单已「" + name + "」，核算记录还没生成";
        }
    }

    // ── 批量 ────────────────────────────────────────────────────

    static final int MAX_BATCH = 30;

    public record BatchPlan(List<Plan> plans, List<String> skipped, String stopAt) {
        public String title() {
            return "批量核算 " + plans.size() + " 单";
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("批量走核算 " + plans.size() + " 单，到「" + STOP_LABEL.get(stopAt) + "」。确认后排进后台，一次只走一单（约 15 秒一单），"
                    + "每单结果各记一条操作记录，进度可以用 query_cost 查");
            java.util.Set<String> who = new java.util.LinkedHashSet<>();
            for (Plan p : plans) {
                String now = p.deferred() ? "等：" + p.waitFor()
                        : "支出 " + p.cost().expense().text() + "，收入 " + p.cost().income().text();
                lines.add("· " + p.caseId() + "：" + now + "；" + p.steps().size() + " 步");
                if (p.supplier() != null) who.add("供应商核算员 " + p.supplier().label());
                who.add("平台核算员 " + p.platform().loginName());
                if (p.customer() != null) who.add("客户核算员 " + p.customer().label());
            }
            lines.add("· 用到的账号：" + String.join("；", who));
            for (String s : skipped) lines.add("⚠ 跳过 " + s);
            lines.add("· 每一步用该角色自己的账号，不强改状态；结算后平台上改不回来");
            return String.join("\n", lines);
        }
    }

    public BatchPlan planBatch(List<String> caseIds, String stopArg, String remarkArg) {
        List<String> ids = new ArrayList<>(new java.util.LinkedHashSet<>(caseIds == null ? List.of() : caseIds));
        ids.removeIf(s -> s == null || s.isBlank());
        if (ids.isEmpty()) throw new IllegalArgumentException("没给订单号");
        if (ids.size() > MAX_BATCH) throw new IllegalArgumentException("一次最多 " + MAX_BATCH + " 单（收到 " + ids.size() + "）");
        String stopAt = stopArg == null || stopArg.isBlank() ? "settled" : stopArg.trim().toLowerCase();
        if (!STOP_LABEL.containsKey(stopAt)) {
            throw new IllegalArgumentException("stopAt 只能是 submitted / audited / confirmed / settled，收到：" + stopArg);
        }
        if (scheduler == null) throw new IllegalStateException("后台调度不可用，批量核算请逐单用 settle_order");
        List<Plan> plans = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String id : ids) {
            try {
                plans.add(plan(id, stopAt, remarkArg, true));
            } catch (RuntimeException e) {
                skipped.add(id + "：" + e.getMessage());
            }
        }
        if (plans.isEmpty()) throw new IllegalStateException("这些单都走不了：\n" + String.join("\n", skipped));
        return new BatchPlan(plans, skipped, stopAt);
    }

    public Map<String, Object> runBatch(BatchPlan bp, String owner) {
        List<String> done = new ArrayList<>();
        int queued = 0;
        for (Plan p : bp.plans()) {
            try {
                enqueue(rowOf(p, owner), p.deferred() ? pollEvery : readyEvery);
                queued++;
                done.add("· " + p.caseId() + (p.deferred() ? "：后台等（" + p.waitFor() + "）" : "：已排队"));
            } catch (RuntimeException e) {
                done.add("✗ " + p.caseId() + "：" + e.getMessage());
            }
        }
        log.info("[agent] 批量核算 {} 单排进后台，发起人 {}", queued, owner);
        done.add(0, "已排进后台 " + queued + " 单，一次走一单，结果各记一条操作记录");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("queued", queued);
        out.put("done", done);
        return out;
    }

    // ── 查询 ────────────────────────────────────────────────────

    /** query_cost：订单状态 + 两侧核算状态 / 金额 / 绑定人 / 退回标记，以及后台是否在等 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> costInfo(String caseId) {
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", caseId);
        out.put("caseStatusName", order.get("caseStatusName"));
        out.put("supplierOrg", order.get("caseToOrgId"));
        out.put("customerOrg", order.get("caseFromOrgId"));
        String w = settleStatus(caseId);
        if (w != null) out.put("backgroundSettle", w);
        ApiResponse<Map<String, Object>> r = PlatformAccounts.call(caller, ExternalAuthController.Account.ADMIN, "查询核算信息",
                t -> postJson("/api/oms/commonCost/consoleCostInfo", Map.of("caseId", caseId), t, "查询核算信息"));
        if (r == null || r.getCode() != 200 || !(r.getData().get("detail") instanceof Map<?, ?> raw)) {
            out.put("cost", r == null ? "无响应" : r.getCode() == 200 ? "还没有核算记录" : r.getMsg());
            return out;
        }
        Map<String, Object> d = (Map<String, Object>) raw;
        if (d.get("expenseStatus") == null && d.get("incomeStatus") == null) {
            out.put("cost", "核算记录还没生成");
            return out;
        }
        out.put("expense", d.get("expenseStatus") == null ? "无支出核算"
                : name(d, "expense") + "（" + d.get("expenseStatus") + "）" + d.get("expenseTotalCost") + " 元");
        out.put("income", d.get("incomeStatus") == null ? "无收入核算（如自费事故单）"
                : name(d, "income") + "（" + d.get("incomeStatus") + "）" + d.get("incomeTotalCost") + " 元");
        out.put("profit", d.get("profit"));
        out.put("boundTo", d.get("costRealName"));
        Object back = d.get("backFlag");
        if (back != null && "1".equals(String.valueOf(back))) out.put("returned", "被平台退回过");
        out.put("abnormal", d.get("abnormalDesc"));
        return out;
    }

    private static boolean sameStatus(Cost a, Cost b) {
        return a.expense().code() == b.expense().code() && a.income().code() == b.income().code();
    }

    /** 测试里置 0 */
    long pauseScale = 1;

    private void pause(long ms) {
        try {
            Thread.sleep(ms * pauseScale);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean needsCommit(Cost c) {
        return needed(Step.PLATFORM_COMMIT, c);
    }

    private MultiValueMap<String, Object> commitForm(Plan plan, Cost c) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("caseId", plan.caseId());
        form.add("attachmentDesc", plan.remark());
        form.add("isSendRepair", String.valueOf(c.isSendRepair()));
        if (c.isSendRepair() == 1) {
            form.add("sendRepairCarDealer", c.dealer());
            form.add("completedAddrCityCode", c.completedCity());
        }
        form.add("executeFlag", "");
        return form;
    }

    /** 平台核算员绑定这单；「待提交/待确认不容许绑定」之类的拒绝不算错（实测不绑也能提交） */
    void tryLock(String caseId, ExternalAuthController.Account pa, String acctId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", caseId);
        body.put("acctId", acctId);
        body.put("lockMethod", "0");
        ApiResponse<Map<String, Object>> r = PlatformAccounts.call(caller, pa, "核算绑定",
                t -> postJson("/api/oms/lockCase", body, t, "核算绑定"));
        if (r == null || r.getCode() != 200) log.info("[agent] 核算绑定 {} 没成：{}", caseId, r == null ? "无响应" : r.getMsg());
    }

    static void check(ApiResponse<?> r) {
        if (r == null || r.getCode() != 200) throw new IllegalStateException(r == null ? "无响应" : r.getMsg());
    }

    @SuppressWarnings("unchecked")
    Cost readCost(String caseId, ExternalAuthController.Account pa) {
        ApiResponse<Map<String, Object>> r = PlatformAccounts.call(caller, pa, "查询核算信息",
                t -> postJson("/api/oms/commonCost/consoleCostInfo", Map.of("caseId", caseId), t, "查询核算信息"));
        if (r == null || r.getCode() != 200) {
            String msg = r == null ? "查询核算信息无响应" : r.getMsg();
            if (msg != null && (msg.contains("尚未产生核算记录") || msg.contains("未同步完成"))) {
                throw new CostNotReady("订单 " + caseId + " 的核算记录还没生成（订单刚完成时平台要算一会儿）");
            }
            throw new IllegalStateException(msg);
        }
        Object detail = r.getData().get("detail");
        if (!(detail instanceof Map<?, ?> raw)) throw new CostNotReady("订单 " + caseId + " 还没有核算记录");
        Map<String, Object> d = (Map<String, Object>) raw;
        Side expense = new Side(OrderSimulation.intOrNull(d.get("expenseStatus")), name(d, "expense"));
        Side income = new Side(OrderSimulation.intOrNull(d.get("incomeStatus")), name(d, "income"));
        if (expense.status() == null && income.status() == null) {
            throw new CostNotReady("订单 " + caseId + " 的核算记录还没生成（订单刚完成时平台要算一会儿，过一两分钟再试）");
        }
        Integer repair = OrderSimulation.intOrNull(d.get("isSendRepair"));
        return new Cost(expense, income, d.get("expenseTotalCost"), d.get("incomeTotalCost"), d.get("incomeBaseCost"),
                OrderSimulation.str(d.get("costAcctId")), repair != null && repair == 1 ? 1 : 0,
                OrderSimulation.str(d.get("sendRepairCarDealer")), OrderSimulation.str(d.get("completedAddrCityCode")));
    }

    static String name(Map<String, Object> d, String side) {
        String n = OrderSimulation.str(d.get(side + "StatusName"));
        return n.isBlank() ? OrderSimulation.str(d.get(side + "StatusDesc")) : n;
    }

    // ── HTTP ────────────────────────────────────────────────────

    @SuppressWarnings({"unchecked", "rawtypes"})
    ApiResponse<Map<String, Object>> postJson(String path, Object body, String token, String label) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
        return checkResp(resp.getBody(), label);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    ApiResponse<Map<String, Object>> postMultipart(String path, MultiValueMap<String, Object> body, String token, String label) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
        return checkResp(resp.getBody(), label);
    }

    @SuppressWarnings("unchecked")
    private static ApiResponse<Map<String, Object>> checkResp(Map<?, ?> body, String label) {
        if (body == null) return ApiResponse.fail(label + "：外部接口无响应");
        if (!ExternalRetCode.isSuccess(body.get("retCode"))) {
            return ApiResponse.fail(label + "失败：[" + body.get("retCode") + "] " + body.get("retMsg"));
        }
        return ApiResponse.ok((Map<String, Object>) body);
    }
}
