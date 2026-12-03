package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 核算的两条岔路：退回（{@code return_cost}）和不结算（{@code skip_cost}），语义照 v3.0 case-account-info 的按钮 +
 * return-modal / not-account-modal。2026-12-03 在 2612032700024 上逐个实测（先用 resetCostStatus 摆好状态）：
 * <ul>
 *   <li>平台退回 {@code oms/agentCost/agentBack}（平台核算员，支出 0 才有按钮）：两边都回到 -1 待提交、{@code backFlag=1}，
 *       等救援公司重新提交；</li>
 *   <li>客户退回 {@code oms/insurerCost/insurerBack}（客户核算员，收入 1 / 2）：收入回到 0 待审核，支出不动；</li>
 *   <li>平台不结算 {@code oms/agentCost/agentNonAccount}（平台核算员，支出 0 / 2；{@code unAccountType} 1 救援 / 2 保险 / 3 两边，
 *       另带 isJY / isBX）：从 0/0 起，1 → 支出 9、收入跳到 2；2 → 收入 9、支出跳到 2；3 → 9/9；</li>
 *   <li>救援公司不结算 {@code oms/rescueOrgCost/rescueOrgNonAccount}（供应商核算员，支出 -1）：两边都 9。</li>
 * </ul>
 * 原因字典：退回 {@code COST_BACK_REASON}（默认 11 其它），不结算 {@code NO_ACCOUNT_REASON}（默认 7 其他），{@code oms/getDictItemList}。
 */
@Slf4j
@Component
public class OrderCostAdjust {

    static final String DEFAULT_REMARK = "【AI助手】核算测试";

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final ExternalAuthController auth;
    private final CostAccounts accounts;
    private final OrderSettlement settlement;

    public OrderCostAdjust(ExternalOrderController orders, ExternalCaller caller, ExternalAuthController auth,
                           CostAccounts accounts, OrderSettlement settlement) {
        this.orders = orders;
        this.caller = caller;
        this.auth = auth;
        this.accounts = accounts;
        this.settlement = settlement;
    }

    record Reason(int key, String label) {
        String text() {
            return label + "（" + key + "）";
        }
    }

    /** 订单 + 当前核算状态 */
    record Ctx(String caseId, String statusName, long toOrg, String toOrgName, long fromOrg,
               PlatformAccounts.Pick platform, OrderSettlement.Cost cost) {
        String now() {
            return "支出 " + cost.expense().text() + "，收入 " + cost.income().text();
        }
    }

    // ── 退回 ────────────────────────────────────────────────────

    public record ReturnPlan(String caseId, String statusName, String before, boolean byPlatform,
                             PlatformAccounts.Pick platform, CostAccounts.Account customer, Reason reason, String remark) {
        public String title() {
            return (byPlatform ? "平台退回核算 " : "客户退回核算 ") + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "）· 当前：" + before);
            if (byPlatform) {
                lines.add("· 平台核算员 " + platform.loginName() + " 退回（agentBack）→ 支出、收入都回到「待提交（-1）」，要救援公司重新提交");
                if (platform.note() != null) lines.add("· 平台账号：" + platform.note());
            } else {
                lines.add("· 客户核算员 " + customer.label() + " 退回（insurerBack）→ 收入回到「待审核（0）」，平台重新审核提交；支出不动");
            }
            lines.add("· 退回类型：" + reason.text() + "；备注：" + remark);
            lines.add("· 退回后可以用 settle_order 接着走");
            return String.join("\n", lines);
        }
    }

    public ReturnPlan planReturn(String caseId, String byArg, String reasonArg, String remarkArg) {
        Ctx ctx = ctx(caseId);
        int e = ctx.cost().expense().code();
        int i = ctx.cost().income().code();
        String by = byArg == null ? "" : byArg.trim().toLowerCase();
        boolean platform;
        if (by.isEmpty()) {
            if (e == 0) platform = true;
            else if (i == 1 || i == 2) platform = false;
            else throw new IllegalStateException("订单 " + caseId + " 现在退不了（" + ctx.now() + "）：平台退回要支出「待审核（0）」，"
                    + "客户退回要收入「待确认（1）」或「待结算（2）」");
        } else if (by.startsWith("p") || by.contains("平台")) {
            platform = true;
        } else if (by.startsWith("c") || by.contains("客户") || by.contains("保险")) {
            platform = false;
        } else {
            throw new IllegalArgumentException("by 只能是 platform（平台退回）/ customer（客户退回），收到：" + byArg);
        }
        if (platform && e != 0) {
            throw new IllegalStateException("平台退回要支出「待审核（0）」，订单 " + caseId + " 现在是 " + ctx.now());
        }
        if (!platform && i != 1 && i != 2) {
            throw new IllegalStateException("客户退回要收入「待确认（1）」或「待结算（2）」，订单 " + caseId + " 现在是 " + ctx.now());
        }
        CostAccounts.Account customer = null;
        if (!platform) {
            customer = accounts.find(ctx.fromOrg(), CostAccounts.CUSTOMER_HESUAN);
            if (customer == null) throw settlement.missing("来源客户 " + ctx.fromOrg() + " 的客户核算员", CostAccounts.CUSTOMER_HESUAN);
        }
        Reason reason = reason("COST_BACK_REASON", reasonArg, 11, ctx.platform().account(), "退回类型");
        return new ReturnPlan(caseId, ctx.statusName(), ctx.now(), platform, ctx.platform(), customer, reason, remark(remarkArg));
    }

    public Map<String, Object> runReturn(ReturnPlan plan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", plan.caseId());
        body.put("backReasonType", plan.reason().key());
        body.put("remark", plan.remark());
        ExternalAuthController.Account pa = plan.platform().account();
        if (plan.byPlatform()) {
            lockIfNeeded(plan.caseId(), pa);
            OrderSettlement.check(PlatformAccounts.call(caller, pa, "平台退回",
                    t -> settlement.postJson("/api/oms/agentCost/agentBack", body, t, "平台退回")));
        } else {
            OrderSettlement.check(accounts.call(plan.customer(), "客户退回",
                    t -> settlement.postJson("/api/oms/insurerCost/insurerBack", body, t, "客户退回")));
        }
        return result(plan.caseId(), plan.title(), plan.before(), pa);
    }

    // ── 不结算 ──────────────────────────────────────────────────

    public record SkipPlan(String caseId, String statusName, String before, boolean bySupplier, String scope,
                           PlatformAccounts.Pick platform, CostAccounts.Account supplier, Reason reason, String remark) {
        public String title() {
            return (bySupplier ? "救援公司不结算 " : "平台不结算 ") + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "）· 当前：" + before);
            if (bySupplier) {
                lines.add("· 供应商核算员 " + supplier.label() + " 标不结算（rescueOrgNonAccount）→ 支出、收入都改成「不结算（9）」");
                if (!"both".equals(scope)) lines.add("· 注意：支出还没提交时只能由救援公司标，平台上是两边一起改，没法只改一边");
            } else {
                lines.add("· 平台核算员 " + platform.loginName() + " 标不结算（agentNonAccount，" + SCOPE_LABEL.get(scope) + "）→ " + SCOPE_EFFECT.get(scope));
                if (platform.note() != null) lines.add("· 平台账号：" + platform.note());
            }
            lines.add("· 不结算原因：" + reason.text() + "；备注：" + remark);
            lines.add("· 标了不结算平台上一般改不回来（测试单可用 audit_order 强改回待审核）");
            return String.join("\n", lines);
        }
    }

    static final Map<String, String> SCOPE_LABEL = Map.of("expense", "只救援公司（支出）", "income", "只保险公司（收入）", "both", "两边");
    static final Map<String, String> SCOPE_EFFECT = Map.of(
            "expense", "支出改成「不结算（9）」，收入往前推到「待结算（2）」",
            "income", "收入改成「不结算（9）」，支出往前推到「待结算（2）」",
            "both", "支出、收入都改成「不结算（9）」");
    static final Map<String, String> UN_ACCOUNT_TYPE = Map.of("expense", "1", "income", "2", "both", "3");

    public SkipPlan planSkip(String caseId, String scopeArg, String reasonArg, String remarkArg) {
        String scope = scope(scopeArg);
        Ctx ctx = ctx(caseId);
        int e = ctx.cost().expense().code();
        int i = ctx.cost().income().code();
        if (!ctx.cost().expense().on() && !ctx.cost().income().on()) {
            throw new IllegalStateException("订单 " + caseId + " 两边都没有要结算的了（" + ctx.now() + "）");
        }
        boolean supplier;
        if (e == -1) supplier = true;
        else if (e == 0 || e == 2) supplier = false;
        else throw new IllegalStateException("订单 " + caseId + " 现在标不了不结算（" + ctx.now() + "）：救援公司要支出「待提交（-1）」，"
                    + "平台要支出「待审核（0）」或「待结算（2）」");
        CostAccounts.Account sup = null;
        if (supplier) {
            sup = accounts.find(ctx.toOrg(), CostAccounts.PROVIDER_HESUAN);
            if (sup == null) throw settlement.missing("救援公司 " + ctx.toOrg() + "（" + ctx.toOrgName() + "）的供应商核算员", CostAccounts.PROVIDER_HESUAN);
        }
        Reason reason = reason("NO_ACCOUNT_REASON", reasonArg, 7, ctx.platform().account(), "不结算原因");
        return new SkipPlan(caseId, ctx.statusName(), ctx.now(), supplier, scope, ctx.platform(), sup, reason, remark(remarkArg));
    }

    public Map<String, Object> runSkip(SkipPlan plan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", plan.caseId());
        ExternalAuthController.Account pa = plan.platform().account();
        if (plan.bySupplier()) {
            body.put("statusReason", plan.reason().key());
            body.put("remark", plan.remark());
            OrderSettlement.check(accounts.call(plan.supplier(), "救援公司不结算",
                    t -> settlement.postJson("/api/oms/rescueOrgCost/rescueOrgNonAccount", body, t, "救援公司不结算")));
        } else {
            body.put("isJY", "income".equals(plan.scope()) ? 0 : 1);
            body.put("isBX", "expense".equals(plan.scope()) ? 0 : 1);
            body.put("unAccountType", UN_ACCOUNT_TYPE.get(plan.scope()));
            body.put("statusReason", plan.reason().key());
            body.put("remark", plan.remark());
            lockIfNeeded(plan.caseId(), pa);
            OrderSettlement.check(PlatformAccounts.call(caller, pa, "平台不结算",
                    t -> settlement.postJson("/api/oms/agentCost/agentNonAccount", body, t, "平台不结算")));
        }
        return result(plan.caseId(), plan.title(), plan.before(), pa);
    }

    static String scope(String arg) {
        if (arg == null || arg.isBlank()) return "both";
        String a = arg.trim().toLowerCase();
        if (a.startsWith("exp") || a.contains("支出") || a.contains("救援")) return "expense";
        if (a.startsWith("inc") || a.contains("收入") || a.contains("保险") || a.contains("客户")) return "income";
        if (a.startsWith("both") || a.contains("两") || a.contains("都") || a.contains("全")) return "both";
        throw new IllegalArgumentException("scope 只能是 expense（只支出）/ income（只收入）/ both（两边），收到：" + arg);
    }

    // ── 公共 ────────────────────────────────────────────────────

    private Ctx ctx(String caseId) {
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);
        Integer toOrg = OrderSimulation.intOrNull(order.get("caseToOrgId"));
        Integer fromOrg = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
        PlatformAccounts.Pick platform = PlatformAccounts.pick(auth, PlatformAccounts.audit(),
                ExternalAuthController.Account.ADMIN, ExternalAuthController.Account.CS);
        OrderSettlement.Cost cost = settlement.readCost(caseId, platform.account());
        return new Ctx(caseId, OrderSimulation.str(order.get("caseStatusName")), toOrg == null ? -1 : toOrg,
                OrderSimulation.str(order.get("caseToOrgName")), fromOrg == null ? -1 : fromOrg, platform, cost);
    }

    private void lockIfNeeded(String caseId, ExternalAuthController.Account pa) {
        String me = PlatformAccounts.acctId(auth, pa);
        OrderSettlement.Cost c = settlement.readCost(caseId, pa);
        if (me != null && !me.equals(c.costAcctId())) settlement.tryLock(caseId, pa, me);
    }

    private Map<String, Object> result(String caseId, String title, String before, ExternalAuthController.Account pa) {
        OrderSettlement.Cost after = settlement.readCost(caseId, pa);
        String now = "支出 " + after.expense().text() + "，收入 " + after.income().text();
        log.info("[agent] {}：{} → {}", title, before, now);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", caseId);
        out.put("done", List.of("✓ " + title + "：" + before + " → " + now));
        return out;
    }

    private static String remark(String arg) {
        return arg == null || arg.isBlank() ? DEFAULT_REMARK : arg.trim();
    }

    /** 原因：不传用默认；传编号或名称（包含即可），按平台字典实时匹配 */
    @SuppressWarnings("unchecked")
    Reason reason(String dictType, String arg, int defaultKey, ExternalAuthController.Account pa, String what) {
        ApiResponse<Map<String, Object>> r = PlatformAccounts.call(caller, pa, "查" + what,
                t -> settlement.postJson("/api/oms/getDictItemList", Map.of("dictType", dictType), t, "查" + what));
        List<Reason> list = new ArrayList<>();
        if (r != null && r.getCode() == 200 && r.getData().get("list") instanceof List<?> rows) {
            for (Object o : rows) {
                if (!(o instanceof Map<?, ?> m)) continue;
                Integer k = OrderSimulation.intOrNull(m.get("key"));
                if (k != null) list.add(new Reason(k, OrderSimulation.str(m.get("label"))));
            }
        }
        String a = arg == null ? "" : arg.trim();
        if (list.isEmpty()) {
            // 字典读不到：只认编号，没传就用默认
            Integer k = a.isEmpty() ? Integer.valueOf(defaultKey) : OrderSimulation.intOrNull(a);
            if (k == null) throw new IllegalStateException("读不到平台的" + what + "字典，请直接给编号");
            return new Reason(k, a.isEmpty() ? "默认" : "编号");
        }
        if (a.isEmpty()) {
            return list.stream().filter(x -> x.key() == defaultKey).findFirst().orElse(list.get(list.size() - 1));
        }
        Integer k = OrderSimulation.intOrNull(a);
        for (Reason x : list) if (k != null && x.key() == k) return x;
        for (Reason x : list) if (x.label().equals(a)) return x;
        for (Reason x : list) if (x.label().contains(a) || a.contains(x.label())) return x;
        throw new IllegalArgumentException(what + "「" + arg + "」不在平台字典里，可选：" + String.join("、", list.stream().map(Reason::text).toList()));
    }
}
