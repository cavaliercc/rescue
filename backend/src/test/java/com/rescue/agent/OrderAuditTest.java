package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.CaseFileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderAuditTest {

    private static final String CASE = "2611300000088";

    private ExternalOrderController orders;
    private ExternalAuthController auth;
    private CaseFileService caseFileService;
    private OrderAudit audit;
    private ExternalCaller caller;

    private final List<Object[]> writes = new ArrayList<>();
    private Map<String, Object> costResp;
    private Map<String, Object> picResp;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        orders = mock(ExternalOrderController.class);
        caller = mock(ExternalCaller.class);
        auth = mock(ExternalAuthController.class);
        caseFileService = mock(CaseFileService.class);
        RestTemplate http = mock(RestTemplate.class);

        when(auth.adminLoginName()).thenReturn("admin@1000");
        when(auth.getAdminAcctId()).thenReturn("10001");
        when(caller.callAsAdmin(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("admin-token"));

        costResp = new HashMap<>(Map.of(
                "retCode", 1,
                "detail", new HashMap<>(Map.of(
                        "incomeStatus", -1,
                        "incomeStatusDesc", "未提交",
                        "incomeTotalCost", 260,
                        "expenseStatus", -1,
                        "expenseStatusDesc", "未提交",
                        "expenseTotalCost", 180,
                        "isSendRepair", 0
                ))
        ));
        picResp = Map.of("retCode", 1, "list", List.of(
                Map.of("fileTypeDesc", "现场照-缺照片")
        ));

        when(http.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            HttpEntity<?> entity = inv.getArgument(2);
            if (url.endsWith("/api/oms/commonCost/consoleCostInfo")) {
                return ResponseEntity.ok((Map) costResp);
            }
            if (url.contains("/api/oms/getCasePictures/v2/")) {
                return ResponseEntity.ok((Map) picResp);
            }
            writes.add(new Object[]{url, entity.getBody(), entity.getHeaders().getFirst("esb-token")});
            return ResponseEntity.ok((Map) Map.of("retCode", 1, "retMsg", "Operate Successful!"));
        });

        Map<String, Object> order = new HashMap<>();
        order.put("caseId", CASE);
        order.put("caseStatus", 36);
        order.put("caseStatusName", "已完成");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(order));
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of(
                "retCode", 1,
                "list", List.of(Map.of("taskId", "W88", "taskStatus", 36))
        )));
        when(caseFileService.uploadRequiredPhotos(CASE, "W88", "admin-token"))
                .thenReturn("成功上传 7 / 7 张必传照片");

        audit = new OrderAudit(orders, caller, auth, caseFileService, http, "https://sos.example");
    }

    @Test
    @SuppressWarnings("unchecked")
    void fullWorkflowUploadsMissingPhotosResetsBothStatusesLocksAndCommits() {
        OrderAudit.Plan plan = audit.plan(CASE, null);
        assertTrue(plan.needUploadPhotos());
        assertEquals("W88", plan.workId());
        assertTrue(plan.needResetStatus());
        assertFalse(plan.needUnlock());
        assertTrue(plan.needBind());
        assertTrue(plan.summary().contains("自动补传必传照片"));
        assertTrue(plan.summary().contains("待审核（0）"));
        assertTrue(plan.summary().contains("lockMethod=0"));

        Map<String, Object> out = audit.run(plan);
        verify(caseFileService).uploadRequiredPhotos(CASE, "W88", "admin-token");
        assertEquals(3, writes.size());

        // 1. resetCostStatus
        assertEquals("https://sos.example/api/oms/recalculate/resetCostStatus", writes.get(0)[0]);
        Map<String, Object> reset = (Map<String, Object>) writes.get(0)[1];
        assertEquals(List.of(CASE), reset.get("caseId"));
        assertEquals(0, reset.get("incomeStatus"));
        assertEquals(0, reset.get("expenseStatus"));
        assertEquals(-1, reset.get("statusReason"));

        // 2. lockCase
        assertEquals("https://sos.example/api/oms/lockCase", writes.get(1)[0]);
        Map<String, Object> lock = (Map<String, Object>) writes.get(1)[1];
        assertEquals(CASE, lock.get("caseId"));
        assertEquals("10001", lock.get("acctId"));
        assertEquals("0", lock.get("lockMethod"));

        // 3. agentCommit (multipart)
        assertEquals("https://sos.example/api/oms/agentCost/agentCommit", writes.get(2)[0]);
        MultiValueMap<String, Object> form = (MultiValueMap<String, Object>) writes.get(2)[1];
        assertEquals(CASE, form.getFirst("caseId"));
        assertEquals(OrderAudit.DEFAULT_REMARK, form.getFirst("attachmentDesc"));
        assertEquals("0", form.getFirst("isSendRepair"));
        assertTrue(String.valueOf(out.get("done")).contains("审核已提交"));
    }

    @Test
    void skipsRedundantStepsWhenPhotosStatusAndLockAreAlreadyReady() {
        costResp = Map.of("retCode", 1, "detail", Map.of(
                "incomeStatus", 0, "incomeStatusDesc", "待审核",
                "expenseStatus", 0, "expenseStatusDesc", "待审核",
                "costAcctId", "10001"
        ));
        picResp = Map.of("retCode", 1, "list", List.of(
                Map.of("fileId", "F1", "fileUrl", "https://img/1.jpg", "fileTypeDesc", "现场照", "recStatus", 1)
        ));

        OrderAudit.Plan plan = audit.plan(CASE, "自定义备注");
        assertFalse(plan.needUploadPhotos());
        assertFalse(plan.needResetStatus());
        assertFalse(plan.needBind());

        audit.run(plan);
        verify(caseFileService, never()).uploadRequiredPhotos(anyString(), anyString(), anyString());
        assertEquals(1, writes.size(), "只调 agentCommit 一步");
        assertEquals("https://sos.example/api/oms/agentCost/agentCommit", writes.get(0)[0]);
    }

    @Test
    void unlocksFirstWhenBoundToAnotherAuditor() {
        Map<String, Object> order = new HashMap<>();
        order.put("caseId", CASE);
        order.put("caseStatus", 36);
        order.put("caseStatusName", "已完成");
        order.put("costAcctId", "99999");
        order.put("costRealName", "张核算");
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(order));
        picResp = Map.of("retCode", 1, "list", List.of(
                Map.of("fileId", "F1", "fileUrl", "https://img/1.jpg", "fileTypeDesc", "现场照")
        ));

        OrderAudit.Plan plan = audit.plan(CASE, null);
        assertTrue(plan.needUnlock());
        assertTrue(plan.needBind());

        audit.run(plan);
        assertEquals("https://sos.example/api/oms/recalculate/resetCostStatus", writes.get(0)[0]);
        assertEquals("https://sos.example/api/oms/unlockCase", writes.get(1)[0]);
        assertEquals("https://sos.example/api/oms/lockCase", writes.get(2)[0]);
        assertEquals("https://sos.example/api/oms/agentCost/agentCommit", writes.get(3)[0]);
    }

    private static ExternalAuthController.AccountRoles roles(ExternalAuthController.Account a, String name,
                                                            String role, String... modules) {
        return new ExternalAuthController.AccountRoles(a, name, java.util.Set.of(modules), List.of(role));
    }

    @Test
    void anAdminWithoutTheAuditorRoleHandsTheWholeWriteSideToTheAccountThatHasIt() {
        when(auth.rolesOf(ExternalAuthController.Account.ADMIN))
                .thenReturn(roles(ExternalAuthController.Account.ADMIN, "admin@1000", "系统管理员", "100102"));
        when(auth.rolesOf(ExternalAuthController.Account.CS))
                .thenReturn(roles(ExternalAuthController.Account.CS, "kefugm@1000", "客服岗", "100101", "100111"));
        when(auth.csLoginName()).thenReturn("kefugm@1000");
        when(auth.getCsAcctId()).thenReturn("20002");
        when(caller.callAsCustomerService(anyString(), any()))
                .thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("cs-token"));
        when(caseFileService.uploadRequiredPhotos(CASE, "W88", "cs-token")).thenReturn("成功上传 7 / 7 张必传照片");

        OrderAudit.Plan plan = audit.plan(CASE, null);
        assertEquals(ExternalAuthController.Account.CS, plan.account());
        assertTrue(plan.summary().contains("改用 kefugm@1000（客服岗）"), plan.summary());
        assertTrue(plan.summary().contains("admin@1000（系统管理员） 没有核算审核要的"), plan.summary());

        audit.run(plan);
        assertEquals(3, writes.size());
        for (Object[] w : writes) assertEquals("cs-token", w[2], String.valueOf(w[0]));
        assertEquals("20002", ((Map<?, ?>) writes.get(1)[1]).get("acctId"));
    }

    @Test
    void noConfiguredAccountWithTheAuditorRoleIsRefusedBeforeAnyCard() {
        when(auth.rolesOf(ExternalAuthController.Account.ADMIN))
                .thenReturn(roles(ExternalAuthController.Account.ADMIN, "admin@1000", "系统管理员", "100102"));
        when(auth.rolesOf(ExternalAuthController.Account.CS))
                .thenReturn(roles(ExternalAuthController.Account.CS, "kefugm@1000", "客服岗", "100101"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> audit.plan(CASE, null));
        assertTrue(e.getMessage().contains("代理商核算员"), e.getMessage());
        assertTrue(e.getMessage().contains("admin@1000（系统管理员） 没有；kefugm@1000（客服岗） 没有"), e.getMessage());
        assertTrue(writes.isEmpty());
    }

    @Test
    void rejectsWhenCostInfoIsMissingOrNoWorkIdForPhotoUpload() {
        costResp = Map.of("retCode", 4098, "retMsg", "未查询到满足条件的数据");
        IllegalStateException noCost = assertThrows(IllegalStateException.class, () -> audit.plan(CASE, null));
        assertTrue(noCost.getMessage().contains("暂无核算信息"));

        costResp = Map.of("retCode", 1, "detail", Map.of("incomeStatus", -1, "expenseStatus", -1));
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 1, "list", List.of())));
        IllegalStateException noWork = assertThrows(IllegalStateException.class, () -> audit.plan(CASE, null));
        assertTrue(noWork.getMessage().contains("workId"));
    }
}
