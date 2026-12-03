package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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
    /** true：空驶单——审核提交直接到待结算（2），不经过客户确认 */
    private boolean emptyRun = false;
    /** true：自费事故单——没有收入核算（incomeStatus 为空） */
    private boolean noIncome = false;
    private final List<String> calls = new ArrayList<>();
    private CostAccounts accounts;
    private OrderSettlement settlement;
    private ExternalOrderController orders;
    private OrderCostAdjust adjust;
    private final Map<String, Object> order = new HashMap<>();
    /** false：核算记录还没生成（平台回 -1 尚未产生核算记录） */
    private boolean costReady = true;
    private TaskService tasks;
    private Runnable scheduled;
    private final List<String[]> logged = new ArrayList<>();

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

        order.putAll(Map.of("caseId", CASE, "caseStatus", 36, "caseStatusName", "已完成",
                "caseToOrgId", 1057, "caseToOrgName", "123", "caseFromOrgId", 1016));
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(order));

        when(http.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            String who = ((HttpEntity<?>) inv.getArgument(2)).getHeaders().getFirst("esb-token");
            String path = url.substring(url.indexOf("/api/") + 4);
            if (path.equals("/oms/commonCost/consoleCostInfo")) {
                if (!costReady) return ResponseEntity.ok((Map) Map.of("retCode", -1, "retMsg", "订单未同步完成，尚未产生核算记录"));
                Map<String, Object> d = new HashMap<>();
                d.put("expenseStatus", expense);
                d.put("incomeStatus", noIncome ? null : transientReads-- > 0 ? (emptyRun ? 2 : 1) : income);
                d.put("expenseTotalCost", 42.09);
                d.put("incomeTotalCost", 0.0);
                d.put("incomeBaseCost", 0.0);
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "detail", d));
            }
            if (path.equals("/oms/getDictItemList")) {
                return ResponseEntity.ok((Map) Map.of("retCode", 1, "list", List.of(
                        Map.of("key", "5", "label", "无救援照片"), Map.of("key", "11", "label", "其它"),
                        Map.of("key", "2", "label", "多次救援"), Map.of("key", "7", "label", "其他"))));
            }
            calls.add(path + "@" + who);
            switch (path) {
                case "/oms/rescueOrgCost/rescueOrgCommit" -> { expense = 0; income = 0; }
                case "/oms/agentCost/agentCommit" -> {
                    if (flickerAfterCommit) { flickerAfterCommit = false; transientReads = 1; }
                    if (emptyRun) {
                        if (expense == 0) { expense = 2; transientReads = 1; }
                        else if (income == 0) income = 2;
                    }
                    else if (commitBoth) { expense = 1; income = 1; }
                    else if (expense == 0) expense = 1;
                    else if (income == 0) income = 1;
                }
                case "/oms/insurerCost/insurerConfirm" -> { income = 2; expense = 2; }
                case "/oms/agentCost/agentAccount" -> expense = 3;
                case "/oms/insurerCost/insurerPay" -> income = 3;
                case "/oms/agentCost/agentBack" -> { expense = -1; income = -1; }
                case "/oms/insurerCost/insurerBack" -> income = 0;
                case "/oms/rescueOrgCost/rescueOrgNonAccount" -> { expense = 9; income = 9; }
                case "/oms/agentCost/agentNonAccount" -> {
                    String type = String.valueOf(((Map<?, ?>) ((HttpEntity<?>) inv.getArgument(2)).getBody()).get("unAccountType"));
                    switch (type) {
                        case "1" -> { expense = 9; income = 2; }
                        case "2" -> { expense = 2; income = 9; }
                        default -> { expense = 9; income = 9; }
                    }
                }
                case "/oms/lockCase" -> {
                    if (expense == 1 || income == 1) return ResponseEntity.ok((Map) Map.of("retCode", -1, "retMsg", "待提交/待确认不容许绑定操作"));
                }
                default -> { }
            }
            return ResponseEntity.ok((Map) Map.of("retCode", 1, "retMsg", "Operate Successful!"));
        });
        settlement = new OrderSettlement(orders, caller, auth, accounts, http, "https://sos.example");
        settlement.pauseScale = 0;
        settlement.pollEvery = Duration.ofSeconds(1);
        tasks = mock(TaskService.class);
        when(tasks.activeTaskIds(eq(CASE), any())).thenReturn(List.of());
        settlement.setTaskService(tasks);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        when(scheduler.scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), any(Duration.class))).thenAnswer(inv -> {
            scheduled = inv.getArgument(0);
            return mock(java.util.concurrent.ScheduledFuture.class);
        });
        settlement.setScheduler(scheduler);
        settlement.setActionLog(new ActionLog() {
            @Override
            public void proposed(PendingActions.Pending p) {
            }

            @Override
            public void finished(String id, String status, Object result, String error, long durationMs) {
                logged.add(new String[]{status, String.valueOf(result), String.valueOf(error)});
            }

            @Override
            public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
                return Map.of();
            }
        });
        adjust = new OrderCostAdjust(orders, caller, auth, accounts, settlement);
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

    // ── 后台等待 ──

    @Test
    void waitsInTheBackgroundWhileTheOrderIsStillRunning() {
        order.put("caseStatus", 25);
        order.put("caseStatusName", "救援中");
        when(tasks.activeTaskIds(eq(CASE), any())).thenReturn(List.of("TASK_1"));

        OrderSettlement.Plan plan = settlement.plan(CASE, null, null);
        assertTrue(plan.deferred());
        assertEquals(List.of(OrderSettlement.Step.values()), plan.steps());
        assertTrue(plan.summary().contains("TASK_1"), plan.summary());
        Map<String, Object> out = settlement.run(plan);
        assertEquals(true, out.get("scheduled"));
        assertNotNull(scheduled);
        IllegalStateException dup = assertThrows(IllegalStateException.class, () -> settlement.plan(CASE, null, null));
        assertTrue(dup.getMessage().contains("已经在后台"), dup.getMessage());

        scheduled.run();                       // 还在跑
        assertTrue(calls.isEmpty());
        assertTrue(settlement.costInfo(CASE).get("backgroundSettle").toString().contains("TASK_1"));

        order.put("caseStatus", 36);           // 跑完了，核算记录还没生成
        order.put("caseStatusName", "已完成");
        when(tasks.activeTaskIds(eq(CASE), any())).thenReturn(List.of());
        costReady = false;
        scheduled.run();
        assertTrue(calls.isEmpty());

        costReady = true;                      // 生成了 → 走完
        scheduled.run();
        assertEquals(3, expense);
        assertEquals(3, income);
        assertEquals(1, logged.size());
        assertEquals("done", logged.get(0)[0]);
        assertNull(settlement.waitingState(CASE));

        scheduled.run();                       // 已结束，再触发什么也不做
        assertEquals(1, logged.size());
    }

    @Test
    void justCompletedOrderWithoutACostRecordAlsoWaits() {
        costReady = false;
        OrderSettlement.Plan plan = settlement.plan(CASE, "submitted", null);
        assertTrue(plan.deferred());
        assertEquals(List.of(OrderSettlement.Step.PROVIDER_COMMIT), plan.steps());
        settlement.run(plan);
        costReady = true;
        scheduled.run();
        assertEquals(0, expense);
        assertEquals("done", logged.get(0)[0]);
    }

    @Test
    void backgroundWaitEndsWhenTheOrderIsCancelledOrTheSimulationStops() {
        order.put("caseStatus", 25);
        order.put("caseStatusName", "救援中");
        when(tasks.activeTaskIds(eq(CASE), any())).thenReturn(List.of("TASK_1"));
        settlement.run(settlement.plan(CASE, null, null));
        order.put("caseStatus", 40);
        scheduled.run();
        assertEquals("failed", logged.get(0)[0]);
        assertTrue(logged.get(0)[2].contains("已取消"), logged.get(0)[2]);

        order.put("caseStatus", 25);
        settlement.run(settlement.plan(CASE, null, null));
        when(tasks.activeTaskIds(eq(CASE), any())).thenReturn(List.of());
        settlement.idleGrace = Duration.ZERO;
        scheduled.run();                       // 刚停：宽限
        scheduled.run();
        assertEquals("failed", logged.get(1)[0]);
        assertTrue(logged.get(1)[2].contains("不在跑"), logged.get(1)[2]);
        assertTrue(calls.isEmpty());
    }

    @Test
    void notRunningAndNotFinishedIsRefusedUpFront() {
        order.put("caseStatus", 25);
        order.put("caseStatusName", "救援中");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> settlement.plan(CASE, null, null));
        assertTrue(e.getMessage().contains("没有在跑的模拟任务"), e.getMessage());
    }

    // ── 退回 / 不结算 ──

    @Test
    void platformReturnSendsItBackToTheSupplierAndSettleCanCarryOn() {
        expense = 0;
        income = 0;
        OrderCostAdjust.ReturnPlan plan = adjust.planReturn(CASE, null, "照片", null);
        assertTrue(plan.byPlatform());
        assertEquals(5, plan.reason().key());
        adjust.runReturn(plan);
        assertEquals(-1, expense);
        assertTrue(calls.contains("/oms/agentCost/agentBack@plat"), calls.toString());

        settlement.run(settlement.plan(CASE, null, null));
        assertEquals(3, expense);
        assertEquals(3, income);
    }

    @Test
    void customerReturnOnlyTouchesIncome() {
        expense = 2;
        income = 2;
        OrderCostAdjust.ReturnPlan plan = adjust.planReturn(CASE, null, null, null);
        assertFalse(plan.byPlatform());
        assertEquals(11, plan.reason().key());
        adjust.runReturn(plan);
        assertEquals(2, expense);
        assertEquals(0, income);
        assertTrue(calls.contains("/oms/insurerCost/insurerBack@hesuan@1016"), calls.toString());

        assertEquals(List.of(OrderSettlement.Step.PLATFORM_COMMIT, OrderSettlement.Step.CUSTOMER_CONFIRM,
                OrderSettlement.Step.PLATFORM_SETTLE, OrderSettlement.Step.CUSTOMER_PAY), settlement.plan(CASE, null, null).steps());

        expense = 3;
        income = 3;
        assertThrows(IllegalStateException.class, () -> adjust.planReturn(CASE, null, null, null));
        assertThrows(IllegalStateException.class, () -> adjust.planReturn(CASE, "platform", null, null));
        IllegalArgumentException bad = assertThrows(IllegalArgumentException.class, () -> {
            expense = 0;
            adjust.planReturn(CASE, null, "不存在的原因", null);
        });
        assertTrue(bad.getMessage().contains("可选"), bad.getMessage());
    }

    @Test
    void skipPicksTheSupplierBeforeSubmissionAndThePlatformAfter() {
        OrderCostAdjust.SkipPlan sup = adjust.planSkip(CASE, "expense", null, null);
        assertTrue(sup.bySupplier());
        assertTrue(sup.summary().contains("没法只改一边"), sup.summary());
        adjust.runSkip(sup);
        assertEquals(9, expense);
        assertEquals(9, income);
        assertThrows(IllegalStateException.class, () -> adjust.planSkip(CASE, null, null, null));

        expense = 0;
        income = 0;
        OrderCostAdjust.SkipPlan plat = adjust.planSkip(CASE, "只收入", "多次救援", null);
        assertFalse(plat.bySupplier());
        assertEquals("income", plat.scope());
        assertEquals(2, plat.reason().key());
        adjust.runSkip(plat);
        assertEquals(2, expense);
        assertEquals(9, income);
        // 剩下支出那边照样能结算
        assertEquals(List.of(OrderSettlement.Step.PLATFORM_SETTLE), settlement.plan(CASE, null, null).steps());

        expense = 1;
        income = 1;
        assertThrows(IllegalStateException.class, () -> adjust.planSkip(CASE, null, null, null));
    }

    // ── 落库 / 批量 / 串行 ──

    @Test
    void aBackgroundWaitIsSavedAndDeletedWhenItEnds() {
        SettleWaitStore store = mock(SettleWaitStore.class);
        settlement.setStore(store);
        costReady = false;
        settlement.run(settlement.plan(CASE, null, null));
        verify(store).save(org.mockito.ArgumentMatchers.argThat(r -> r.caseId().equals(CASE) && r.stopAt().equals("settled")
                && "ADMIN".equals(r.account())));
        costReady = true;
        scheduled.run();
        verify(store).delete(CASE);
        assertEquals(3, income);
    }

    @Test
    void savedWaitsResumeAfterARestart() {
        SettleWaitStore store = mock(SettleWaitStore.class);
        when(store.all()).thenReturn(List.of(new SettleWaitStore.Row(CASE, "bob", "confirmed", null, "等核算记录生成",
                "批量 BATCH_1，跑完自动走核算", "ADMIN", Instant.now())));
        settlement.setStore(store);
        settlement.resumeSaved();
        assertEquals("等核算记录生成", settlement.waitingState(CASE));
        scheduled.run();
        assertEquals(2, expense);
        assertEquals(2, income);
        assertEquals("done", logged.get(0)[0]);
        assertNull(settlement.waitingState(CASE));
    }

    @Test
    void batchSettleSkipsWhatCannotGoAndQueuesTheRest() {
        when(orders.queryOrder("2612030000099")).thenReturn(ApiResponse.ok(new HashMap<>(Map.of("caseId", "2612030000099",
                "caseStatus", 40, "caseStatusName", "已取消", "caseToOrgId", 1057, "caseFromOrgId", 1016))));
        OrderSettlement.BatchPlan bp = settlement.planBatch(List.of(CASE, "2612030000099", CASE), null, null);
        assertEquals(1, bp.plans().size());
        assertTrue(bp.summary().contains("跳过 2612030000099：订单 2612030000099 已取消"), bp.summary());
        assertTrue(bp.summary().contains("供应商核算员 hesuan123@1057"), bp.summary());
        Map<String, Object> out = settlement.runBatch(bp, "admin");
        assertEquals(1, out.get("queued"));
        scheduled.run();
        assertEquals(3, expense);
        assertEquals(3, income);

        assertThrows(IllegalStateException.class, () -> settlement.planBatch(List.of("2612030000099"), null, null));
        assertThrows(IllegalArgumentException.class, () -> settlement.planBatch(List.of(CASE), "halfway", null));
    }

    @Test
    void onlyOneChainRunsAtATime() throws Exception {
        settlement.runBatch(settlement.planBatch(List.of(CASE), null, null), "admin");
        java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread other = new Thread(() -> {
            settlement.execLock.lock();
            held.countDown();
            try {
                release.await();
            } catch (InterruptedException ignored) {
            } finally {
                settlement.execLock.unlock();
            }
        });
        other.start();
        held.await();
        scheduled.run();                       // 别的单在走：这一轮跳过，什么都不发
        assertTrue(calls.isEmpty());
        assertEquals("排队中", settlement.waitingState(CASE));
        release.countDown();
        other.join();
        scheduled.run();
        assertEquals(3, expense);
    }

    // ── 撤销 / 结果 ──

    @Test
    void aQueuedSettlementCanBeCancelled() {
        SettleWaitStore store = mock(SettleWaitStore.class);
        settlement.setStore(store);
        IllegalStateException none = assertThrows(IllegalStateException.class, () -> settlement.planCancel(null));
        assertTrue(none.getMessage().contains("没有在排队"), none.getMessage());

        costReady = false;
        settlement.run(settlement.plan(CASE, null, null));
        OrderSettlement.CancelPlan plan = settlement.planCancel(CASE);
        assertTrue(plan.summary().contains(CASE), plan.summary());
        settlement.runCancel(plan, "bob");
        verify(store).delete(CASE);
        assertNull(settlement.waitingState(CASE));
        assertEquals("cancelled", logged.get(0)[0]);
        assertTrue(logged.get(0)[2].contains("bob"), logged.get(0)[2]);
        assertTrue(settlement.settleStatus(CASE).startsWith("撤销"), settlement.settleStatus(CASE));

        costReady = true;
        scheduled.run();                       // 撤了以后再触发：什么都不做
        assertTrue(calls.isEmpty());
        assertEquals(1, logged.size());

        IllegalStateException gone = assertThrows(IllegalStateException.class, () -> {
            costReady = false;
            settlement.run(settlement.plan(CASE, null, null));
            settlement.planCancel("2612030000099");
        });
        assertTrue(gone.getMessage().contains("不在后台排队"), gone.getMessage());
        assertEquals(1, settlement.planCancel(null).targets().size());
    }

    @Test
    void finishedOutcomeIsKeptForQueryAndBatchStatus() {
        costReady = false;
        settlement.run(settlement.plan(CASE, "audited", null));
        assertTrue(settlement.settleStatus(CASE).startsWith("后台等："), settlement.settleStatus(CASE));
        costReady = true;
        scheduled.run();
        assertTrue(settlement.settleStatus(CASE).startsWith("完成：平台核算员审核提交"), settlement.settleStatus(CASE));
        assertTrue(String.valueOf(settlement.costInfo(CASE).get("backgroundSettle")).startsWith("完成"));
    }

    @Test
    void afterARestartTheOutcomeComesFromTheActionLog() {
        String[] asked = new String[1];
        settlement.setActionLog(new ActionLog() {
            @Override
            public void proposed(PendingActions.Pending p) {
            }

            @Override
            public void finished(String id, String status, Object result, String error, long durationMs) {
            }

            @Override
            public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
                return Map.of();
            }

            @Override
            public List<Background> background(String owner, String caseId, Instant after, int limit) {
                asked[0] = caseId;
                return List.of(new Background("x", "bob", "simulate_orders", "批量模拟 BATCH_1 1 单（后台跑完）", "done", "跑完", Instant.now()),
                        new Background("y", "bob", "settle_order", "核算全流程 " + caseId + "（后台等待后执行）", "failed",
                                "等了 45 分钟还没就绪", Instant.now()));
            }
        });
        assertEquals("失败：等了 45 分钟还没就绪", settlement.settleStatus(CASE), "内存里没有（重启了）就查操作记录，跳过批量那条");
        assertEquals(CASE, asked[0]);
    }

    @Test
    void cancelWaitsForAChainThatIsRunningRightNow() throws Exception {
        costReady = false;
        settlement.run(settlement.plan(CASE, null, null));
        OrderSettlement.CancelPlan plan = settlement.planCancel(CASE);
        settlement.execLock.lock();            // 模拟：有一单正在走
        Thread canceller = new Thread(() -> settlement.runCancel(plan, "bob"));
        canceller.start();
        Thread.sleep(100);
        assertEquals(Thread.State.WAITING, canceller.getState());
        assertNotNull(settlement.waitingState(CASE));
        settlement.execLock.unlock();
        canceller.join(2000);
        assertNull(settlement.waitingState(CASE));
    }

    @Test
    void anEmptyRunOrderSkipsCustomerConfirmation() {
        order.put("caseStatus", 38);
        order.put("caseStatusName", "空驶");
        emptyRun = true;
        Map<String, Object> out = settlement.run(settlement.plan(CASE, null, null));
        assertEquals(3, expense);
        assertEquals(3, income);
        assertTrue(calls.stream().noneMatch(c -> c.startsWith("/oms/insurerCost/insurerConfirm")), calls.toString());
        assertTrue(out.get("done").toString().contains("客户核算员确认：不用走"), out.toString());
    }

    @Test
    void aSelfPaidAccidentHasNoIncomeSideAndOnlyTheExpenseIsSettled() {
        noIncome = true;
        expense = 2;                           // 实测：自费事故单完成后支出直接待结算
        when(accounts.find(1016, CostAccounts.CUSTOMER_HESUAN)).thenReturn(null);   // 用不到客户核算员
        OrderSettlement.Plan plan = settlement.plan(CASE, null, null);
        assertEquals(List.of(OrderSettlement.Step.PLATFORM_SETTLE), plan.steps());
        assertTrue(plan.summary().contains("收入 无"), plan.summary());
        settlement.run(plan);
        assertEquals(3, expense);
        assertEquals("无收入核算（如自费事故单）", settlement.costInfo(CASE).get("income"));
        assertThrows(IllegalStateException.class, () -> adjust.planSkip(CASE, null, null, null));
    }
}
