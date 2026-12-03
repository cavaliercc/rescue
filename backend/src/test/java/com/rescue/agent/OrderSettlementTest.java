package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 假平台按 2026-12-03 在 2612032700021 上实测的状态流转走 */
class OrderSettlementTest {

    private static final String CASE = "2612030000021";

    private int expense = -1;
    private int income = -1;
    /** >0：接下来这么多次查询把收入多报成 1（模拟读到瞬时状态） */
    private int transientReads = 0;
    /** true：agentCommit 一次推两侧 */
    private boolean commitBoth = false;
    /** true：第一次 agentCommit 之后的那次查询读到瞬时状态 */
    private boolean flickerAfterCommit = false;
    private final List<String> calls = new ArrayList<>();
    private CostAccounts accounts;
    private OrderSettlement settlement;
    private ExternalOrderController orders;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() throws Exception {
        orders = mock(ExternalOrderController.class);
        ExternalCaller caller = mock(ExternalCaller.class);
        ExternalAuthController auth = mock(ExternalAuthController.class);
        accounts = mock(CostAccounts.class);
        RestTemplate http = mock(RestTemplate.class);

        when(auth.adminLoginName()).thenReturn("hesuan@1000");
        when(auth.getAdminAcctId()).thenReturn("P1");
        when(caller.callAsAdmin(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("plat"));
        when(accounts.call(any(), anyString(), any())).thenAnswer(inv ->
                ((ExternalCaller.Attempt<?>) inv.getArgument(2)).run(((CostAccounts.Account) inv.getArgument(0)).loginName()));
        when(accounts.find(1057, CostAccounts.PROVIDER_HESUAN)).thenReturn(
                new CostAccounts.Account("hesuan123@1057", "x", 1057, "123", "S1", "供应商核算", Set.of("200103")));
        when(accounts.find(1016, CostAccounts.CUSTOMER_HESUAN)).thenReturn(
                new CostAccounts.Account("hesuan@1016", "x", 1016, "客户", "C1", "客户核算", Set.of("3005")));

        Map<String, Object> order = new HashMap<>(Map.of("caseId", CASE, "caseStatus", 36, "caseStatusName", "已完成",
                "caseToOrgId", 1057, "caseToOrgName", "123", "caseFromOrgId", 1016));
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(order));

        when(http.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            String who = ((HttpEntity<?>) inv.getArgument(2)).getHeaders().getFirst("esb-token");
            String path = url.substring(url.indexOf("/api/") + 4);
            if (path.equals("/oms/commonCost/consoleCostInfo")) {
                Map<String, Object> d = new HashMap<>();
                d.put("expenseStatus", expense);
                d.put("incomeStatus", transientReads-- > 0 ? 1 : income);
                d.put("expenseTotalCost", 42.09);
                d.put("incomeTotalCost", 0.0);
                d.put("incomeBaseCost", 0.0);
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "detail", d));
            }
            calls.add(path + "@" + who);
            switch (path) {
                case "/oms/rescueOrgCost/rescueOrgCommit" -> { expense = 0; income = 0; }
                case "/oms/agentCost/agentCommit" -> {
                    if (flickerAfterCommit) { flickerAfterCommit = false; transientReads = 1; }
                    if (commitBoth) { expense = 1; income = 1; }
                    else if (expense == 0) expense = 1;
                    else if (income == 0) income = 1;
                }
                case "/oms/insurerCost/insurerConfirm" -> { income = 2; expense = 2; }
                case "/oms/agentCost/agentAccount" -> expense = 3;
                case "/oms/insurerCost/insurerPay" -> income = 3;
                case "/oms/lockCase" -> {
                    if (expense == 1 || income == 1) return ResponseEntity.ok((Map) Map.of("retCode", -1, "retMsg", "待提交/待确认不容许绑定操作"));
                }
                default -> { }
            }
            return ResponseEntity.ok((Map) Map.of("retCode", 1, "retMsg", "Operate Successful!"));
        });
        settlement = new OrderSettlement(orders, caller, auth, accounts, http, "https://sos.example");
        settlement.pauseScale = 0;
    }

    @Test
    void walksTheWholeChainWithEachRolesOwnAccount() {
        OrderSettlement.Plan plan = settlement.plan(CASE, null, null);
        assertEquals(List.of(OrderSettlement.Step.values()), plan.steps());
        assertTrue(plan.summary().contains("1. 供应商核算员提交支出：hesuan123@1057"), plan.summary());

        Map<String, Object> out = settlement.run(plan);
        assertEquals(3, expense);
        assertEquals(3, income);
        assertEquals(List.of(
                "/oms/rescueOrgCost/rescueOrgCommit@hesuan123@1057",
                "/oms/lockCase@plat", "/oms/agentCost/agentCommit@plat",
                "/oms/lockCase@plat", "/oms/agentCost/agentCommit@plat",
                "/oms/insurerCost/insurerConfirm@hesuan@1016",
                "/oms/lockCase@plat", "/oms/agentCost/agentAccount@plat",
                "/oms/insurerCost/insurerPay@hesuan@1016"), calls);
        assertEquals(5, ((List<?>) out.get("done")).size());
    }

    @Test
    void picksUpFromTheCurrentStatusAndStopsWhereAsked() {
        expense = 1;
        income = 1;
        OrderSettlement.Plan plan = settlement.plan(CASE, "confirmed", null);
        assertEquals(List.of(OrderSettlement.Step.CUSTOMER_CONFIRM), plan.steps());
        settlement.run(plan);
        assertEquals(2, expense);
        assertEquals(2, income);
    }

    @Test
    void refusesWithoutTheAccountOrWhenNothingIsLeft() {
        when(accounts.find(1057, CostAccounts.PROVIDER_HESUAN)).thenReturn(null);
        when(accounts.loginNames()).thenReturn(List.of("hesuan@1016"));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> settlement.plan(CASE, null, null));
        assertTrue(e.getMessage().contains("EXTERNAL_RESCUE_COST_ACCOUNTS"), e.getMessage());
        assertTrue(e.getMessage().contains("200103"), e.getMessage());

        expense = 3;
        income = 3;
        assertThrows(IllegalStateException.class, () -> settlement.plan(CASE, null, null));

        expense = 4;
        income = 0;
        IllegalStateException back = assertThrows(IllegalStateException.class, () -> settlement.plan(CASE, null, null));
        assertTrue(back.getMessage().contains("不在正常链路上"), back.getMessage());
    }

    @Test
    void anUnfinishedOrderHasNoCostRecordYet() {
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(new HashMap<>(Map.of("caseId", CASE, "caseStatus", 25,
                "caseStatusName", "救援中", "caseToOrgId", 1057, "caseFromOrgId", 1016))));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> settlement.plan(CASE, null, null));
        assertTrue(e.getMessage().contains("完成（36）"), e.getMessage());
    }

    @Test
    void aTransientReadDoesNotEndTheCommitLoopEarly() {
        expense = 0;
        income = 0;
        flickerAfterCommit = true;
        settlement.run(settlement.plan(CASE, "audited", null));
        assertEquals(1, expense);
        assertEquals(1, income);
        assertEquals(2, calls.stream().filter(c -> c.startsWith("/oms/agentCost/agentCommit")).count());
    }

    @Test
    void oneCommitCanMoveBothSides() {
        expense = 0;
        income = 0;
        commitBoth = true;
        settlement.run(settlement.plan(CASE, "audited", null));
        assertEquals(1, expense);
        assertEquals(1, income);
        assertEquals(1, calls.stream().filter(c -> c.startsWith("/oms/agentCost/agentCommit")).count());
    }
}
