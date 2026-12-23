package com.rescue.service;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.service.PreDispatchService.Accepted;
import com.rescue.service.PreDispatchService.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 预派单接单：用哪家的账号报、以平台的预派单名单为准判断接没接上 */
class PreDispatchServiceTest {

    private static final String LIST = "/api/rms/searchRescuePreAssignInfo";
    private static final String ACCEPT = "/api/rms/modifyRescuePreAssignInfo";

    private ExternalAuthController auth;
    private PreDispatchService service;
    /** 平台怎么答：路径 → （入参，令牌）→ 响应 */
    private final Map<String, BiFunction<Map<String, Object>, String, Map<String, Object>>> platform = new HashMap<>();
    /** 收到的请求：路径 + 令牌 */
    private final List<String> calls = new ArrayList<>();
    /** 预派单名单里 1057 那一行 */
    private final Map<String, Object> mine = new HashMap<>(Map.of("caseToOrgId", 1057, "caseToOrgName", "深圳星际"));

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        auth = mock(ExternalAuthController.class);
        when(auth.getCachedToken()).thenReturn("operator");
        when(auth.supplierAccounts()).thenReturn(List.of(
                new ExternalAuthController.SupplierAccount("a", "x"), new ExternalAuthController.SupplierAccount("b", "x")));
        login("a", 1030);
        login("b", 1057);
        RestTemplate http = mock(RestTemplate.class);
        when(http.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class))).thenAnswer(inv -> {
            String path = inv.getArgument(0, String.class).substring("http://sos".length());
            HttpEntity<Map<String, Object>> req = inv.getArgument(2);
            String token = req.getHeaders().getFirst("esb-token");
            calls.add(path + " " + token);
            return ResponseEntity.of(java.util.Optional.ofNullable((Map) platform.get(path).apply(req.getBody(), token)));
        });
        service = new PreDispatchService(http, auth, new ExternalCaller(auth));
        ReflectionTestUtils.setField(service, "baseUrl", "http://sos");
        platform.put(LIST, (q, t) -> Map.of("retCode", 1, "list", List.of(Map.of("caseToOrgId", 1099, "caseToOrgName", "别家"), mine)));
    }

    private void login(String name, int orgId) {
        when(auth.cachedLogin(eq(name), anyString(), anyBoolean())).thenAnswer(inv -> Map.of(
                "token", name + (inv.getArgument(2, Boolean.class) ? "-fresh" : ""),
                "user", Map.of("realName", "调度" + name, "acctOrg", Map.of("id", orgId, "name", "公司" + orgId))));
    }

    private void nowTakenBy(String jisId) {
        mine.putAll(Map.of("jisId", jisId, "jisName", "胡伟", "vehNo", "苏A1", "maybeArriveMinutes", 30));
    }

    private Accepted accept() {
        return service.accept("260001", 1057, "101", 9, 30);
    }

    @Test
    void acceptsAsThatCompanyAndConfirmsOnTheList() {
        platform.put(ACCEPT, (q, t) -> {
            assertEquals(Map.of("caseId", "260001", "jisId", "101", "vehId", 9L, "maybeArriveMinutes", 30), q);
            nowTakenBy("101");
            return Map.of("retCode", 1);
        });
        Accepted a = accept();
        assertEquals(Result.ACCEPTED, a.result());
        assertEquals("已接单：胡伟 / 苏A1，预计 30 分钟", a.message());
        assertEquals(List.of(ACCEPT + " b", LIST + " operator"), calls, "接单用这家公司自己的账号，名单用坐席账号查");
    }

    @Test
    void refusalKeepsThePlatformsReason() {
        platform.put(ACCEPT, (q, t) -> Map.of("retCode", 10001, "retMsg", "已有调度员接单，不可重复接单"));
        assertEquals(new Accepted(Result.REFUSED, "[10001] 已有调度员接单，不可重复接单"), accept());
    }

    @Test
    void refusedButTheListAlreadyHasThisTechnician() {
        nowTakenBy("101");
        platform.put(ACCEPT, (q, t) -> Map.of("retCode", 10001, "retMsg", "已有调度员接单，不可重复接单"));
        assertEquals(Result.ACCEPTED, accept().result(), "上一次其实报上了，只是没收到回答");
    }

    @Test
    void takenByAnotherTechnicianIsNotOurs() {
        nowTakenBy("999");
        platform.put(ACCEPT, (q, t) -> Map.of("retCode", 10001, "retMsg", "已有调度员接单，不可重复接单"));
        assertEquals(Result.REFUSED, accept().result());
    }

    @Test
    void anotherCompanysRowDoesNotCount() {
        platform.put(ACCEPT, (q, t) -> Map.of("retCode", 10001, "retMsg", "您无权操作此订单"));
        platform.put(LIST, (q, t) -> Map.of("retCode", 1, "list", List.of(Map.of("caseToOrgId", 1099, "jisId", "101"), mine)));
        assertEquals(Result.REFUSED, accept().result());
    }

    @Test
    void successThatDidNotLandIsAFailure() {
        platform.put(ACCEPT, (q, t) -> Map.of("retCode", 1));
        assertEquals(new Accepted(Result.REFUSED, "平台回成功，但预派单名单里这家没有写上该技师"), accept());
    }

    @Test
    void successWithoutAReadableListIsBelievedButSaysSo() {
        platform.put(ACCEPT, (q, t) -> Map.of("retCode", 1));
        platform.put(LIST, (q, t) -> Map.of("retCode", 10001, "retMsg", "系统忙"));
        assertEquals(new Accepted(Result.ACCEPTED, "平台回成功（回查预派单名单失败，未核实）"), accept());
    }

    @Test
    void lostAnswerIsSettledByTheList() {
        platform.put(ACCEPT, (q, t) -> {
            nowTakenBy("101");
            throw new ResourceAccessException("Read timed out");
        });
        assertEquals(Result.ACCEPTED, accept().result());
    }

    @Test
    void lostAnswerAndNotOnTheList() {
        platform.put(ACCEPT, (q, t) -> {
            throw new ResourceAccessException("Read timed out");
        });
        Accepted a = accept();
        assertEquals(Result.NO_ANSWER, a.result());
        assertTrue(a.message().contains("Read timed out"), a.message());

        platform.put(ACCEPT, (q, t) -> null); // 回了个空的
        assertEquals(Result.NO_ANSWER, accept().result());
    }

    @Test
    void rejectedTokenLogsInAgainOnce() {
        platform.put(ACCEPT, (q, t) -> {
            if (!t.equals("b-fresh")) throw new HttpClientErrorException(HttpStatus.UNAUTHORIZED);
            nowTakenBy("101");
            return Map.of("retCode", 1);
        });
        assertEquals(Result.ACCEPTED, accept().result());
        assertEquals(List.of(ACCEPT + " b", ACCEPT + " b-fresh"), calls.subList(0, 2));
    }

    @Test
    void companyWithoutAnAccountIsNeverSent() {
        Accepted a = service.accept("260001", 1099, "101", 9, 30);
        assertEquals(Result.NO_ANSWER, a.result());
        assertTrue(a.message().contains("没有机构 1099 的调度账号"), a.message());
        assertFalse(calls.stream().anyMatch(c -> c.startsWith(ACCEPT)));
    }

    @Test
    void infoSaysWhichCompaniesWeCanActFor() {
        List<Map<String, Object>> list = service.info("260001").getData();
        assertEquals(List.of(false, true), list.stream().map(m -> m.get("hasAccount")).toList());
        platform.put(LIST, (q, t) -> Map.of("retCode", 4098, "retMsg", "未查询到满足条件的数据"));
        assertEquals(List.of(), service.info("260001").getData(), "空结果不是错误");
        platform.put(LIST, (q, t) -> Map.of("retCode", 10001, "retMsg", "系统忙"));
        assertEquals("查询预派单: 系统忙", service.info("260001").getMsg());
    }

    @Test
    void aFailedLoginIsNotRememberedForLong() {
        when(auth.cachedLogin(eq("b"), anyString(), anyBoolean())).thenReturn(null);
        assertFalse(service.hasAccount(1057));
        assertTrue(service.hasAccount(1030));
        login("b", 1057);
        assertFalse(service.hasAccount(1057), "一分钟内不反复去登录");
        long until = (long) ReflectionTestUtils.getField(service, "cachedOrgIdsUntil");
        assertTrue(until <= System.currentTimeMillis() + 60_000, "一分钟后重试");
        ReflectionTestUtils.setField(service, "cachedOrgIdsUntil", 0L);
        assertTrue(service.hasAccount(1057));
        assertTrue((long) ReflectionTestUtils.getField(service, "cachedOrgIdsUntil") > System.currentTimeMillis() + 9 * 60_000);
    }

    @Test
    void onlyOnlineVehiclesWithATechnicianCanBeSent() {
        platform.put("/api/oms/monitorCenter/supplier", (q, t) -> {
            assertEquals("b", t);
            return Map.of("retCode", 1, "vehList", List.of(
                    Map.of("vehId", 9, "vehNo", "苏A1", "jisId", "101", "jisName", "胡伟", "vehStatus", 1),
                    Map.of("vehId", 10, "vehNo", "苏A2", "jisId", "102", "jisName", "离线", "vehStatus", 0),
                    Map.of("vehId", 11, "vehNo", "苏A3", "jisId", "", "vehStatus", 1)));
        });
        assertEquals(List.of(9), service.vehicles(1057, "260001").getData().stream().map(v -> v.get("vehId")).toList());
    }
}
