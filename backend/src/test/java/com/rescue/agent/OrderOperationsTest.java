package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.PreDispatchController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.AmapService;
import com.rescue.service.CaseFileService;
import com.rescue.util.PlatformTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrderOperationsTest {

    private static final String CASE = "2611300000018";

    private ExternalOrderController orders;
    private PreDispatchController preDispatch;
    private OrderDispatch dispatch;
    private AmapService amap;
    private OrderOperations ops;
    private ExternalCaller caller;
    private final List<Object[]> requests = new ArrayList<>();
    private Map<String, Object> nextResponse = Map.of("retCode", 1, "retMsg", "Operate Successful!");
    private boolean simulateUnboundFirstCall = false;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        orders = mock(ExternalOrderController.class);
        caller = mock(ExternalCaller.class);
        preDispatch = mock(PreDispatchController.class);
        dispatch = mock(OrderDispatch.class);
        amap = mock(AmapService.class);
        RestTemplate http = mock(RestTemplate.class);

        when(amap.configured()).thenReturn(true);
        when(amap.geocode(eq("南京市鼓楼区中山北路100号"), anyString())).thenReturn(new AmapService.Located(
                new AmapService.Point("118.778000", "32.066000"),
                "江苏省南京市鼓楼区中山北路100号", "320106", "江苏省", "南京市"));
        when(amap.geocode(eq("玄武区修理厂"), anyString())).thenReturn(new AmapService.Located(
                new AmapService.Point("118.805000", "32.058000"),
                "江苏省南京市玄武区修理厂", "320102", "江苏省", "南京市"));

        when(caller.call(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("op-token"));
        when(caller.callAsCustomerService(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("cs-token"));
        when(preDispatch.hasAccount(1057L)).thenReturn(true);
        when(preDispatch.callAsSupplier(eq(1057L), anyString(), any()))
                .thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(2)).run("sup-token"));

        AtomicInteger categoryCalls = new AtomicInteger();
        when(http.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            HttpMethod method = inv.getArgument(1);
            HttpEntity<?> entity = inv.getArgument(2);
            requests.add(new Object[]{method.name(), url, entity.getBody(), entity.getHeaders().getFirst("esb-token")});
            if (simulateUnboundFirstCall && url.endsWith("/api/order/updateRescueCategory") && categoryCalls.getAndIncrement() == 0) {
                return ResponseEntity.ok((Map) Map.of("retCode", -1, "retMsg", "请先绑定该案件再操作"));
            }
            return ResponseEntity.ok((Map) nextResponse);
        });

        ops = new OrderOperations(orders, caller, preDispatch, dispatch, amap, http, "https://sos.example");
        order(baseOrder(20, "供应商已签收"));
        tasks(List.of(
                Map.of("taskId", "W_OLD", "taskStatus", 40, "dispatchJisName", "旧技师"),
                Map.of("taskId", "W18", "taskStatus", 30, "dispatchJisName", "胡伟", "allowDispatcherArrive", 1)
        ));
    }

    private Map<String, Object> baseOrder(int status, String statusName) {
        Map<String, Object> o = new HashMap<>();
        o.put("caseId", CASE);
        o.put("caseStatus", status);
        o.put("caseStatusName", statusName);
        o.put("caseFromOrgId", 1069);
        o.put("caseFromFlag", 10);
        o.put("caseToOrgId", 1057);
        o.put("caseToOrgName", "测试救援公司");
        o.put("rescueType", 1);
        o.put("rescueCategory", 3);
        o.put("rescueCategoryName", "搭电");
        o.put("rescueProvinceName", "江苏省");
        o.put("rescueCityName", "南京市");
        o.put("rescueCountyName", "建邺区");
        o.put("rescueAddress", "江东中路100号");
        o.put("rescueLon", "118.730000");
        o.put("rescueLat", "32.010000");
        o.put("isSupportChangeBookRescue", 1);
        o.put("showAddRescueButton", 1);
        return o;
    }

    private void order(Map<String, Object> o) {
        when(orders.queryOrder(CASE)).thenReturn(ApiResponse.ok(o));
    }

    private void tasks(List<Map<String, Object>> list) {
        when(orders.queryRescueTaskListByCaseId(CASE)).thenReturn(ApiResponse.ok(Map.of("retCode", 1, "list", list)));
    }

    // ── 修改服务项目 ────────────────────────────────────────────

    @Test
    @SuppressWarnings("unchecked")
    void updateCategoryOrderLevelAutoBindsWhenNeeded() {
        simulateUnboundFirstCall = true;
        OrderOperations.CategoryPlan plan = ops.planCategory(CASE, "拖车", null, null, null);
        assertFalse(plan.taskLevel());
        assertEquals(1, plan.newCategory());
        assertTrue(plan.summary().contains("订单级修改"));

        Map<String, Object> out = ops.runCategory(plan);
        assertEquals(3, requests.size(), "首次提示未绑定 → bindCase → 重试修改");
        assertEquals("https://sos.example/api/order/updateRescueCategory", requests.get(0)[1]);
        assertEquals("https://sos.example/api/cdms/customerService/bindCase", requests.get(1)[1]);
        assertEquals("https://sos.example/api/order/updateRescueCategory", requests.get(2)[1]);
        assertEquals("cs-token", requests.get(2)[3]);
        assertEquals(Map.of("caseId", CASE, "rescueCategory", 1), requests.get(2)[2]);
        assertTrue(String.valueOf(out.get("done")).contains("拖车"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateCategoryTaskLevelWhenDispatchedAndNotSigned() {
        order(baseOrder(22, "供应商已调度"));
        tasks(List.of(Map.of("taskId", "W22", "taskStatus", 22, "dispatchJisName", "胡伟")));

        OrderOperations.CategoryPlan plan = ops.planCategory(CASE, "加小轮", null, null, 2);
        assertTrue(plan.taskLevel());
        assertEquals("W22", plan.workId());
        assertEquals(2, plan.wheelGroupNum());

        ops.runCategory(plan);
        assertEquals("https://sos.example/api/rms/updateRescueCategory", requests.get(0)[1]);
        Map<String, Object> body = (Map<String, Object>) requests.get(0)[2];
        assertEquals("W22", body.get("taskId"));
        assertEquals(10, body.get("rescueCategory"));
        assertEquals(2, body.get("wheelGroupNum"));
    }

    @Test
    void updateCategoryRejectsRestrictedOrInvalidStates() {
        Map<String, Object> org888 = baseOrder(20, "供应商已签收");
        org888.put("caseFromOrgId", 888);
        order(org888);
        assertThrows(IllegalStateException.class, () -> ops.planCategory(CASE, "拖车", null, null, null));

        order(baseOrder(25, "救援中"));
        assertThrows(IllegalStateException.class, () -> ops.planCategory(CASE, "拖车", null, null, null));

        order(baseOrder(20, "供应商已签收"));
        assertThrows(IllegalStateException.class, () -> ops.planCategory(CASE, "搭电", null, null, null));
    }

    // ── 调度端 / 客服提前到达 ──────────────────────────────────

    @Test
    @SuppressWarnings("unchecked")
    void arriveOrderPrefersDispatcherArriveForNonPicc() {
        order(baseOrder(22, "供应商已调度"));
        tasks(List.of(Map.of("taskId", "W18", "taskStatus", 22, "dispatchJisName", "胡伟", "allowDispatcherArrive", 1)));

        OrderOperations.ArrivePlan plan = ops.planArrive(CASE, "auto", "2026-12-01 10:30");
        assertEquals(OrderOperations.ArriveMode.DISPATCHER, plan.mode());
        assertEquals("2026-12-01 10:30:00", plan.handleTime());
        assertEquals("江苏省南京市建邺区江东中路100号", plan.address());

        ops.runArrive(plan);
        assertEquals("https://sos.example/api/rms/jis/dispatcherArrive", requests.get(0)[1]);
        assertEquals("sup-token", requests.get(0)[3]);
        Map<String, Object> body = (Map<String, Object>) requests.get(0)[2];
        assertEquals("W18", body.get("taskId"));
        assertEquals("118.730000", body.get("rescueRealAddressLon"));
        assertEquals("2026-12-01 10:30:00", body.get("handleTime"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void arriveOrderFallsBackToCustomerServiceWhenNoSupplierAccount() {
        when(preDispatch.hasAccount(anyLong())).thenReturn(false);
        order(baseOrder(25, "救援中"));
        tasks(List.of(Map.of("taskId", "W18", "taskStatus", 30, "dispatchJisName", "胡伟")));

        OrderOperations.ArrivePlan plan = ops.planArrive(CASE, "auto", null);
        assertEquals(OrderOperations.ArriveMode.CS, plan.mode());

        ops.runArrive(plan);
        assertEquals("https://sos.example/api/rms/jisArrive", requests.get(0)[1]);
        assertEquals("cs-token", requests.get(0)[3]);
        Map<String, Object> body = (Map<String, Object>) requests.get(0)[2];
        assertEquals("jisArrive", body.get("jsStatue"));
        assertEquals(0, body.get("dataTransMethod"));
    }

    @Test
    void arriveOrderRejectsPiccWithoutPhotoSupportAndAlreadyArrived() {
        Map<String, Object> picc = baseOrder(22, "供应商已调度");
        picc.put("caseFromFlag", 30);
        order(picc);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ops.planArrive(CASE, "auto", null));
        assertTrue(e.getMessage().contains("人保"));

        order(baseOrder(25, "救援中"));
        tasks(List.of(Map.of("taskId", "W18", "taskStatus", 32, "dispatchJisName", "胡伟")));
        assertThrows(IllegalStateException.class, () -> ops.planArrive(CASE, "auto", null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPiccDispatcherArriveUploadsTheScenePhotoWithTheSupplierAccountFirst() {
        CaseFileService files = mock(CaseFileService.class);
        List<String> seq = new ArrayList<>();
        when(files.uploadLiveImage(anyString(), anyString(), anyString(), anyString())).thenAnswer(inv -> {
            seq.add("photo:" + inv.getArgument(2) + "@" + inv.getArgument(3));
            return new CaseFileService.LiveSpot("118.73", "32.01", "地址", inv.getArgument(3));
        });
        ops.setCaseFiles(files);
        ops.setLiveImageGapMs(0);
        Map<String, Object> picc = baseOrder(22, "供应商已调度");
        picc.put("caseFromOrgId", 5489);
        order(picc);
        tasks(List.of(Map.of("taskId", "W18", "taskStatus", 22, "dispatchJisName", "胡伟", "allowDispatcherArrive", 1)));

        OrderOperations.ArrivePlan plan = ops.planArrive(CASE, "auto", "2026-12-01 10:30");
        assertTrue(plan.piccPhoto());
        assertTrue(plan.summary().contains("先用同一个账号上传一张现场照"), plan.summary());

        Map<String, Object> out = ops.runArrive(plan);
        assertEquals(List.of("photo:sup-token@2026-12-01 10:30:00"), seq);
        assertEquals("https://sos.example/api/rms/jis/dispatcherArrive", requests.get(0)[1]);
        assertEquals(true, out.get("livePhoto"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPiccCustomerServiceArriveCarriesTimeAndPlaceAfterThePhoto() {
        CaseFileService files = mock(CaseFileService.class);
        when(files.uploadLiveImage(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new CaseFileService.LiveSpot("118.73", "32.01", "地址", "t"));
        ops.setCaseFiles(files);
        ops.setLiveImageGapMs(0);
        when(preDispatch.hasAccount(anyLong())).thenReturn(false);
        Map<String, Object> picc = baseOrder(25, "救援中");
        picc.put("caseFromFlag", 30);
        order(picc);
        tasks(List.of(Map.of("taskId", "W18", "taskStatus", 30, "dispatchJisName", "胡伟")));

        OrderOperations.ArrivePlan plan = ops.planArrive(CASE, "auto", "2026-12-01 10:30");
        assertEquals(OrderOperations.ArriveMode.CS, plan.mode());
        ops.runArrive(plan);

        org.mockito.Mockito.verify(files).uploadLiveImage(CASE, "W18", "cs-token", "2026-12-01 10:30:00");
        Map<String, Object> body = (Map<String, Object>) requests.get(0)[2];
        assertEquals("2026-12-01 10:30:00", body.get("handleTime"));
        assertEquals("江苏省南京市建邺区江东中路100号", body.get("rescueRealAddress"));
        assertEquals("118.730000", body.get("rescueRealAddressLon"));
    }

    @Test
    void anOrderOutsideThePiccListThatStillWantsAPhotoGetsOneAndRetries() {
        CaseFileService files = mock(CaseFileService.class);
        when(files.uploadLiveImage(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new CaseFileService.LiveSpot("118.73", "32.01", "地址", "t"));
        ops.setCaseFiles(files);
        ops.setLiveImageGapMs(0);
        when(preDispatch.hasAccount(anyLong())).thenReturn(false);
        order(baseOrder(25, "救援中"));
        tasks(List.of(Map.of("taskId", "W18", "taskStatus", 30, "dispatchJisName", "胡伟")));
        nextResponse = Map.of("retCode", -1, "retMsg", "没有现场照片，不允许进行到达操作");

        OrderOperations.ArrivePlan plan = ops.planArrive(CASE, "auto", null);
        assertTrue(!plan.piccPhoto());
        assertThrows(IllegalStateException.class, () -> ops.runArrive(plan), "补传后平台还拒就报错");
        org.mockito.Mockito.verify(files).uploadLiveImage(anyString(), anyString(), anyString(), anyString());
        assertEquals(2, requests.stream().filter(r -> String.valueOf(r[1]).endsWith("/api/rms/jisArrive")).count());
    }

    // ── 转预约 / 修改预约时间 ──────────────────────────────────

    @Test
    @SuppressWarnings("unchecked")
    void updateBookTimeCallsApiAndValidatesConstraints() {
        String future = PlatformTime.now().plusHours(3).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        // 默认走坐席客服账号
        OrderOperations.BookTimePlan plan = ops.planBookTime(CASE, future);
        assertEquals(future + ":00", plan.newBookTime());

        ops.runBookTime(plan);
        assertEquals("https://sos.example/api/order/updateBookRescueTime", requests.get(0)[1]);
        assertEquals("cs-token", requests.get(0)[3]);
        Map<String, Object> body = (Map<String, Object>) requests.get(0)[2];
        assertEquals(future + ":00", body.get("bookRescueTime"));

        // 显式指定 supplier 时走供应商调度账号（客户开了「供应商转预约」）
        requests.clear();
        nextResponse = Map.of("retCode", 1, "orderGroup", Map.of("supplierBookedEnable", 1));
        OrderOperations.BookTimePlan supPlan = ops.planBookTime(CASE, future, "supplier");
        assertEquals("https://sos.example/api/oms/company/business/abnormalCfg/1069", requests.get(requests.size() - 1)[1]);
        nextResponse = Map.of("retCode", 1);
        requests.clear();
        ops.runBookTime(supPlan);
        assertEquals("sup-token", requests.get(0)[3]);

        // 客户没开 / 没配「供应商转预约」：预检就拦，提示改用坐席
        nextResponse = Map.of("retCode", 1, "orderGroup", Map.of("supplierBookedEnable", 0));
        IllegalStateException off = assertThrows(IllegalStateException.class, () -> ops.planBookTime(CASE, future, "supplier"));
        assertTrue(off.getMessage().contains("供应商转预约") && off.getMessage().contains("mode=cs"), off.getMessage());
        nextResponse = Map.of("retCode", 1, "pacifyGroup", Map.of());
        assertThrows(IllegalStateException.class, () -> ops.planBookTime(CASE, future, "supplier"), "没配 orderGroup 也算没开");
        // 读不到配置不拦
        nextResponse = Map.of("retCode", -1, "retMsg", "无权限");
        ops.planBookTime(CASE, future, "supplier");
        nextResponse = Map.of("retCode", 1);

        // 渠道不支持变更预约时拦截
        Map<String, Object> unsupported = baseOrder(20, "供应商已签收");
        unsupported.put("isSupportChangeBookRescue", 0);
        order(unsupported);
        assertThrows(IllegalStateException.class, () -> ops.planBookTime(CASE, future));

        // 非故障单拦截
        Map<String, Object> accident = baseOrder(20, "供应商已签收");
        accident.put("rescueType", 0);
        order(accident);
        assertThrows(IllegalStateException.class, () -> ops.planBookTime(CASE, future));

        // 过去时间拦截
        order(baseOrder(20, "供应商已签收"));
        assertThrows(IllegalArgumentException.class, () -> ops.planBookTime(CASE, "2020-01-01 10:00"));
    }

    // ── 追加救援 ───────────────────────────────────────────────

    @Test
    void addRescueCaseChecksButtonPermissionAndCallsGetApi() {
        OrderOperations.AddRescuePlan plan = ops.planAddRescue(CASE, "company", null);
        assertEquals(0, plan.targetType());
        assertEquals(1057, plan.caseToOrgId());

        ops.runAddRescue(plan);
        assertEquals("GET", requests.get(0)[0]);
        assertEquals("https://sos.example/api/rms/additionRescueProcess?caseId=" + CASE + "&targetType=0&caseToOrgId=1057",
                requests.get(0)[1]);
        assertEquals("op-token", requests.get(0)[3]);

        Map<String, Object> disabled = baseOrder(20, "供应商已签收");
        disabled.put("showAddRescueButton", 0);
        order(disabled);
        assertThrows(IllegalStateException.class, () -> ops.planAddRescue(CASE, "company", null));
    }

    // ── 修改救援地点 / 拖车目的地 ───────────────────────────────

    private ExternalAuthController roles(String csModule, String adminModule) {
        ExternalAuthController auth = mock(ExternalAuthController.class);
        when(auth.csLoginName()).thenReturn("kefugm@1000");
        when(auth.adminLoginName()).thenReturn("admin@1000");
        when(auth.rolesOf(ExternalAuthController.Account.CS)).thenReturn(new ExternalAuthController.AccountRoles(
                ExternalAuthController.Account.CS, "kefugm@1000", java.util.Set.of(csModule), List.of("客服岗")));
        when(auth.rolesOf(ExternalAuthController.Account.ADMIN)).thenReturn(new ExternalAuthController.AccountRoles(
                ExternalAuthController.Account.ADMIN, "admin@1000", java.util.Set.of(adminModule), List.of("系统管理员")));
        return auth;
    }

    @Test
    void aCustomerServiceAccountWithoutTheRoleHandsTheAddressChangeToTheAdmin() {
        when(caller.callAsAdmin(anyString(), any())).thenAnswer(inv -> ((ExternalCaller.Attempt<?>) inv.getArgument(1)).run("admin-token"));
        ops.setAuth(roles("1001", "100108"));   // 客服账号没坐席，管理员是供应商经理
        order(baseOrder(20, "供应商已签收"));

        OrderOperations.AddressPlan plan = ops.planAddress(CASE, "rescue", "南京市鼓楼区中山北路100号", null, null, null);
        assertTrue(plan.summary().contains("（账号 admin@1000）"), plan.summary());
        assertTrue(plan.summary().contains("换账号：默认账号 kefugm@1000（客服岗） 没有修改地址要的"), plan.summary());
        ops.runAddress(plan);
        assertEquals("admin-token", requests.get(0)[3]);
    }

    @Test
    void seatOnlyOperationsAreRefusedWhenNoAccountIsASeat() {
        ops.setAuth(roles("1001", "100108"));
        order(baseOrder(20, "供应商已签收"));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ops.planCategory(CASE, 1, null, null, null));
        assertTrue(e.getMessage().contains("坐席（代理商客服）"), e.getMessage());
        assertTrue(requests.isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateRescueAddressGeocodesAndCallsUpdateRescueBaseInfo() {
        Map<String, Object> o = baseOrder(20, "供应商已签收");
        o.put("userName", "张测试");
        o.put("userPhone", "13800138000");
        o.put("vehNo", "苏A12345");
        order(o);

        OrderOperations.AddressPlan plan = ops.planAddress(CASE, "rescue", "南京市鼓楼区中山北路100号", null, null, null);
        assertEquals(OrderOperations.AddressTarget.RESCUE, plan.target());
        assertEquals("320106", plan.countyCode());
        assertEquals("118.778000", plan.lon());
        assertTrue(plan.summary().contains("修改救援地点") || plan.title().contains("修改救援地点"));

        ops.runAddress(plan);
        assertEquals("https://sos.example/api/order/updateRescueBaseInfo", requests.get(0)[1]);
        assertEquals("cs-token", requests.get(0)[3]);
        Map<String, Object> body = (Map<String, Object>) requests.get(0)[2];
        assertEquals("江苏省南京市鼓楼区中山北路100号", body.get("rescueAddress"));
        assertEquals("320106", body.get("rescueCountyCode"));
        assertEquals("118.778000", body.get("rescueLon"));
        assertEquals("苏A12345", body.get("vehNo"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateDestinationCallsDestWebApiAndRejectsRescueAddrAfterDispatch() {
        order(baseOrder(25, "救援中"));
        // 救援中不允许改救援地点，但允许改目的地
        assertThrows(IllegalStateException.class,
                () -> ops.planAddress(CASE, "rescue", "南京市鼓楼区中山北路100号", null, null, null));

        OrderOperations.AddressPlan plan = ops.planAddress(CASE, "destination", "玄武区修理厂", null, null, null);
        assertEquals(OrderOperations.AddressTarget.DESTINATION, plan.target());
        assertEquals("320000", plan.provinceCode());
        assertEquals("320100", plan.cityCode());
        assertEquals("320102", plan.countyCode());

        ops.runAddress(plan);
        assertEquals("https://sos.example/api/rms/updateRescueBaseDestAddressForWeb", requests.get(0)[1]);
        Map<String, Object> body = (Map<String, Object>) requests.get(0)[2];
        assertEquals("江苏省南京市玄武区修理厂", body.get("destAddress"));
        assertEquals("320000", body.get("destProvinceCode"));
        assertEquals("320100", body.get("destCityCode"));
        assertEquals("320102", body.get("destCountyCode"));
    }
}
