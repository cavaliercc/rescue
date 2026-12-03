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
    /** 后台等着结算的单：caseId → 等待器 */
    private final Map<String, Waiter> waiting = new ConcurrentHashMap<>();
    /** 后台等待：每隔多久看一次、最长等多久（单测改小） */
    Duration pollEvery = Duration.ofSeconds(30);
    Duration maxWait = Duration.ofMinutes(45);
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

        String text() {
            return (name == null || name.isBlank() ? "未知" : name) + (status == null ? "" : "（" + status + "）");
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
            if (c != 9 && (c < -1 || c > 3)) {
                throw new IllegalStateException("核算状态「" + s.text() + "」不在正常链路上（申诉等），请到平台处理，或用 audit_order 改回待审核");
            }
        }
        boolean eOn = e != 9;
        boolean iOn = i != 9;
        List<Step> out = new ArrayList<>();
        if (eOn && e == -1 || iOn && i == -1) out.add(Step.PROVIDER_COMMIT);
        if (eOn && e <= 0 || iOn && i <= 0) out.add(Step.PLATFORM_COMMIT);
        if (iOn && i <= 1) out.add(Step.CUSTOMER_CONFIRM);
        if (eOn && e <= 2) out.add(Step.PLATFORM_SETTLE);
        if (iOn && i <= 2) out.add(Step.CUSTOMER_PAY);
        List<Step> cut = new ArrayList<>();
        for (Step s : Step.values()) {
            if (out.contains(s)) cut.add(s);
            if (stopAt.equals(s.stopKey)) break;
        }
        return cut;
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
                switch (s) {
                    case PROVIDER_COMMIT -> {
                        if (c.expense().code() != -1 && c.income().code() != -1) {
                            done.add("· 供应商提交：已提交过，跳过");
                            continue;
                        }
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

    Map<String, Object> schedule(Plan plan, String owner) {
        if (scheduler == null) throw new IllegalStateException("后台调度不可用，等订单完成、核算记录生成后再走");
        Waiter w = new Waiter(plan, owner);
        if (waiting.putIfAbsent(plan.caseId(), w) != null) {
            throw new IllegalStateException("订单 " + plan.caseId() + " 已经在后台等着走核算了");
        }
        w.future = scheduler.scheduleWithFixedDelay(w, Instant.now().plus(pollEvery), pollEvery);
        log.info("[agent] 核算链 {} 排到后台等待（{}），发起人 {}", plan.caseId(), plan.waitFor(), owner);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("scheduled", true);
        out.put("done", List.of("已排上后台：" + plan.waitFor() + "；就绪后自动走到「" + STOP_LABEL.get(plan.stopAt())
                + "」，最长等 " + maxWait.toMinutes() + " 分钟，结果记在操作记录里"));
        return out;
    }

    /** 后台等着的单（query_cost 用） */
    public String waitingState(String caseId) {
        Waiter w = waiting.get(caseId);
        return w == null ? null : w.state;
    }

    final class Waiter implements Runnable {
        final Plan plan;
        final String owner;
        final Instant started = Instant.now();
        volatile String state;
        volatile ScheduledFuture<?> future;
        Instant idleSince;
        boolean finished;

        Waiter(Plan plan, String owner) {
            this.plan = plan;
            this.owner = owner;
            this.state = plan.waitFor();
        }

        @Override
        public synchronized void run() {
            if (finished) return;
            try {
                String notReady = notReady(this);
                if (notReady == null) {
                    state = "正在执行";
                    Plan fresh = plan(plan.caseId(), plan.stopAt(), plan.remark(), false);
                    finish("done", OrderSettlement.this.run(fresh), null);
                } else if (Duration.between(started, Instant.now()).compareTo(maxWait) > 0) {
                    finish("failed", null, "等了 " + maxWait.toMinutes() + " 分钟还没就绪（" + notReady + "），没走核算");
                } else {
                    state = notReady;
                }
            } catch (RuntimeException e) {
                finish("failed", null, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        }

        private void finish(String status, Object result, String error) {
            finished = true;
            ScheduledFuture<?> f = future;
            if (f != null) f.cancel(false);
            waiting.remove(plan.caseId(), this);
            long ms = Duration.between(started, Instant.now()).toMillis();
            log.info("[agent] 核算链 {} 后台{}：{}", plan.caseId(), "done".equals(status) ? "完成" : "失败",
                    error == null ? result : error);
            PendingActions.Pending p = new PendingActions.Pending(UUID.randomUUID().toString(), owner, "settle_order",
                    new PendingActions.Proposal(plan.title() + "（后台等待后执行）", plan.summary(), () -> null),
                    started, "{\"caseId\":\"" + plan.caseId() + "\",\"stopAt\":\"" + plan.stopAt() + "\"}");
            actionLog.proposed(p);
            actionLog.finished(p.id(), status, result, error, ms);
        }
    }

    /** null = 可以走了；否则是还在等什么。订单取消 / 模拟任务停了订单又没完成 → 抛异常结束等待 */
    private String notReady(Waiter w) {
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(w.plan.caseId()), "查订单");
        int status = OrderSimulation.statusOf(order);
        String name = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 40) throw new IllegalStateException("订单已取消，没走核算");
        if (status != 36 && status != 38) {
            List<String> running = taskService == null ? List.of() : taskService.activeTaskIds(w.plan.caseId(), null);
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
            readCost(w.plan.caseId(), w.plan.platform().account());
            return null;
        } catch (CostNotReady e) {
            return "订单已「" + name + "」，核算记录还没生成";
        }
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
        String w = waitingState(caseId);
        if (w != null) out.put("backgroundSettle", "后台在等着走核算：" + w);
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
        out.put("expense", name(d, "expense") + "（" + d.get("expenseStatus") + "）" + d.get("expenseTotalCost") + " 元");
        out.put("income", name(d, "income") + "（" + d.get("incomeStatus") + "）" + d.get("incomeTotalCost") + " 元");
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
        int e = c.expense().code();
        int i = c.income().code();
        return e != 9 && e <= 0 || i != 9 && i <= 0;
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
