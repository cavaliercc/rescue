package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.util.ExternalRetCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.util.*;

/**
 * 多任务预派单：平台建单后会把订单**自动预派给若干家救援公司**（`rms/searchRescuePreAssignInfo` 能查到名单，
 * 每家有一个接单截止时间），各家调度在截止前「预派单接单」——选一组在线的技师 + 车，报一个预计到达时长
 * （`rms/modifyRescuePreAssignInfo`，入参 caseId / jisId / vehId / maybeArriveMinutes）。
 *
 * <p>2026-10-22 实测：接单**只认被预派公司自己的调度账号**（公司由 token 决定，入参里没有公司），
 * 坐席提交回「您无权操作此订单」；每家只能接一次，再报回「已有调度员接单，不可重复接单」。
 * 所以要报几家就得配几家的调度账号（{@code external.rescue.supplier-accounts}）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/external/pre-dispatch")
@RequiredArgsConstructor
public class PreDispatchController {

    private final RestTemplate restTemplate;
    private final ExternalAuthController externalAuthController;
    private final ExternalCaller externalCaller;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    /** 平台「未查询到满足条件的数据」——空结果，不是错误 */
    private static final int RET_EMPTY = 4098;
    private static final long ACCOUNT_CACHE_MS = 10 * 60_000L;
    private volatile Set<Long> cachedOrgIds;
    private volatile long cachedOrgIdsAt;

    /** 已登录的调度账号：所属机构 → 账号 + 登录信息 */
    private record ResolvedAccount(ExternalAuthController.SupplierAccount account,
                                   long orgId, String orgName, String realName) {
    }

    /** 配置里的调度账号及其所属公司（逐个登录，登录结果有缓存） */
    @GetMapping("/accounts")
    public ApiResponse<List<Map<String, Object>>> accounts() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ExternalAuthController.SupplierAccount a : externalAuthController.supplierAccounts()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("loginName", a.loginName());
            ResolvedAccount r = resolve(a, false);
            if (r == null) {
                row.put("ok", false);
                row.put("message", "登录失败");
            } else {
                row.put("ok", true);
                row.put("orgId", r.orgId());
                row.put("orgName", r.orgName());
                row.put("realName", r.realName());
            }
            out.add(row);
        }
        return ApiResponse.ok(out);
    }

    /** 订单被预派给了哪几家、各家是否已接单；每家标上本系统有没有它的调度账号 */
    @GetMapping("/info/{caseId}")
    public ApiResponse<List<Map<String, Object>>> info(@PathVariable String caseId) {
        ApiResponse<List<Map<String, Object>>> res = externalCaller.call("查询预派单", token -> {
            Map<String, Object> resp = post("/api/rms/searchRescuePreAssignInfo", Map.of("caseId", caseId), token);
            return ApiResponse.ok(preAssignList(resp));
        });
        if (res.getData() != null) {
            Set<Long> orgs = accountOrgIds();
            for (Map<String, Object> row : res.getData()) {
                row.put("hasAccount", orgs.contains(toLong(row.get("caseToOrgId"))));
            }
        }
        return res;
    }

    /** 某家公司当前可派的技师 + 车（与平台接单页一致：在线且绑了技师的车） */
    @GetMapping("/vehicles")
    public ApiResponse<List<Map<String, Object>>> vehicles(@RequestParam long orgId, @RequestParam String caseId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("supplierCompanyId", orgId);
        body.put("caseId", caseId);
        return asSupplier(orgId, "查询可派车辆", token -> {
            Map<String, Object> resp = post("/api/oms/monitorCenter/supplier", body, token);
            if (!ExternalRetCode.isSuccess(resp.get("retCode"))) {
                return ApiResponse.fail(String.valueOf(resp.getOrDefault("retMsg", "查询可派车辆失败")));
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> v : listOf(resp.get("vehList"))) {
                String jisId = Objects.toString(v.get("jisId"), "");
                if (!"1".equals(String.valueOf(v.get("vehStatus"))) || jisId.isBlank()) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("vehId", v.get("vehId"));
                row.put("vehNo", v.get("vehNo"));
                row.put("jisId", jisId);
                row.put("jisName", v.get("jisName"));
                out.add(row);
            }
            return ApiResponse.ok(out);
        });
    }

    /** 预计到达时长的选项（平台字典 MAYBE_ARRIVE_TIMELEN：15/30/45/60 分钟内、70=超过 60 分钟） */
    @GetMapping("/arrive-options")
    public ApiResponse<Object> arriveOptions() {
        return externalCaller.call("查询预计到达时长", token -> {
            Map<String, Object> resp = post("/api/oms/getDictItemList", Map.of("dictType", "MAYBE_ARRIVE_TIMELEN"), token);
            if (!ExternalRetCode.isSuccess(resp.get("retCode"))) {
                return ApiResponse.fail(String.valueOf(resp.getOrDefault("retMsg", "查询字典失败")));
            }
            return ApiResponse.ok(resp.get("list"));
        });
    }

    /**
     * 以该公司调度的身份接单。平台回成功后再查一次预派单名单，确认这家的技师确实写上了——
     * 平台别的接口出现过「回成功但没落库」，这里不把没核实的当成功。
     */
    @PostMapping("/submit")
    public ApiResponse<String> submit(@RequestBody Map<String, Object> body) {
        String caseId = Objects.toString(body.get("caseId"), "");
        Long orgId = toLong(body.get("orgId"));
        String jisId = Objects.toString(body.get("jisId"), "");
        Long vehId = toLong(body.get("vehId"));
        Long minutes = toLong(body.get("maybeArriveMinutes"));
        if (caseId.isBlank() || orgId == null || jisId.isBlank() || vehId == null || minutes == null) {
            return ApiResponse.fail("caseId / orgId / jisId / vehId / maybeArriveMinutes 都必填");
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("caseId", caseId);
        req.put("jisId", jisId);
        req.put("vehId", vehId);
        req.put("maybeArriveMinutes", minutes);

        ApiResponse<String> res = asSupplier(orgId, "预派单接单", token -> {
            Map<String, Object> resp = post("/api/rms/modifyRescuePreAssignInfo", req, token);
            if (!ExternalRetCode.isSuccess(resp.get("retCode"))) {
                return ApiResponse.fail("[" + resp.get("retCode") + "] " + resp.getOrDefault("retMsg", "接单失败"));
            }
            return ApiResponse.ok("");
        });
        if (res.getCode() != 200) {
            log.warn("[pre-dispatch] caseId={} org={} 接单失败: {}", caseId, orgId, res.getMsg());
            return res;
        }

        ApiResponse<List<Map<String, Object>>> check = info(caseId);
        if (check.getData() == null) return ApiResponse.ok("平台回成功（回查预派单名单失败，未核实）");
        Optional<Map<String, Object>> mine = check.getData().stream()
                .filter(r -> orgId.equals(toLong(r.get("caseToOrgId")))).findFirst();
        if (mine.isEmpty() || !jisId.equals(Objects.toString(mine.get().get("jisId"), ""))) {
            return ApiResponse.fail("平台回成功，但预派单名单里这家没有写上该技师");
        }
        Map<String, Object> m = mine.get();
        return ApiResponse.ok("已接单：" + m.get("jisName") + " / " + m.get("vehNo")
                + "，预计 " + m.get("maybeArriveMinutes") + " 分钟");
    }

    // ── 身份 ────────────────────────────────────────────────────

    private ResolvedAccount resolve(ExternalAuthController.SupplierAccount a, boolean force) {
        Map<String, Object> login = externalAuthController.cachedLogin(a.loginName(), a.password(), force);
        if (login == null) return null;
        Map<String, Object> user = mapOf(login.get("user"));
        Map<String, Object> org = mapOf(user.get("acctOrg"));
        Long orgId = toLong(org.get("id"));
        if (orgId == null) return null;
        return new ResolvedAccount(a, orgId, Objects.toString(org.get("name"), ""),
                Objects.toString(user.get("realName"), ""));
    }

    private Set<Long> accountOrgIds() {
        Set<Long> cached = cachedOrgIds;
        if (cached != null && System.currentTimeMillis() - cachedOrgIdsAt < ACCOUNT_CACHE_MS) {
            return cached;
        }
        List<ExternalAuthController.SupplierAccount> accounts = externalAuthController.supplierAccounts();
        Set<Long> ids = java.util.concurrent.ConcurrentHashMap.newKeySet();
        if (accounts.size() <= 1) {
            for (ExternalAuthController.SupplierAccount a : accounts) {
                ResolvedAccount r = resolve(a, false);
                if (r != null) ids.add(r.orgId());
            }
        } else {
            accounts.parallelStream().forEach(a -> {
                ResolvedAccount r = resolve(a, false);
                if (r != null) ids.add(r.orgId());
            });
        }
        Set<Long> frozen = Set.copyOf(ids);
        cachedOrgIds = frozen;
        cachedOrgIdsAt = System.currentTimeMillis();
        return frozen;
    }

    /** 本系统是否配置了该救援公司的调度账号（登录结果有缓存） */
    public boolean hasAccount(long orgId) {
        return accountOrgIds().contains(orgId);
    }

    /** 用该公司调度账号的 token 调外部；token 被拒（401）时重登一次 */
    public <T> ApiResponse<T> callAsSupplier(long orgId, String label, ExternalCaller.Attempt<T> attempt) {
        return asSupplier(orgId, label, attempt);
    }

    /** 用该公司调度账号的 token 调外部；token 被拒（401）时重登一次 */
    private <T> ApiResponse<T> asSupplier(long orgId, String label, ExternalCaller.Attempt<T> attempt) {
        ExternalAuthController.SupplierAccount account = null;
        String token = null;
        for (ExternalAuthController.SupplierAccount a : externalAuthController.supplierAccounts()) {
            ResolvedAccount r = resolve(a, false);
            if (r != null && r.orgId() == orgId) {
                account = a;
                token = String.valueOf(externalAuthController.cachedLogin(a.loginName(), a.password(), false).get("token"));
                break;
            }
        }
        if (account == null) {
            return ApiResponse.fail("没有机构 " + orgId + " 的调度账号，在 .env 的 EXTERNAL_RESCUE_SUPPLIER_ACCOUNTS 里加上");
        }
        try {
            return attempt.run(token);
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() != 401) return ApiResponse.fail(label + ": " + e.getMessage());
            log.warn("[pre-dispatch] {} 的 token 被拒，重新登录后重试", account.loginName());
            Map<String, Object> fresh = externalAuthController.cachedLogin(account.loginName(), account.password(), true);
            if (fresh == null) return ApiResponse.fail(account.loginName() + " 重新登录失败");
            try {
                return attempt.run(String.valueOf(fresh.get("token")));
            } catch (Exception ex) {
                return ApiResponse.fail(label + ": " + ex.getMessage());
            }
        } catch (Exception e) {
            log.error("[pre-dispatch] {} 失败: {}", label, e.getMessage());
            return ApiResponse.fail(label + ": " + e.getMessage());
        }
    }

    // ── 工具 ────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private Map<String, Object> post(String path, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = restTemplate.exchange(baseUrl + path, HttpMethod.POST,
                new HttpEntity<>(body, headers), Map.class);
        return resp.getBody() == null ? Map.of("retCode", -1, "retMsg", "外部接口无响应") : resp.getBody();
    }

    private List<Map<String, Object>> preAssignList(Map<String, Object> resp) {
        Object code = resp.get("retCode");
        if (!ExternalRetCode.isSuccess(code) && !String.valueOf(RET_EMPTY).equals(String.valueOf(code))) {
            throw new IllegalStateException(String.valueOf(resp.getOrDefault("retMsg", "查询预派单失败")));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : listOf(resp.get("list"))) out.add(new LinkedHashMap<>(r));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOf(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> l) for (Object x : l) if (x instanceof Map) out.add((Map<String, Object>) x);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : Map.of();
    }

    private static Long toLong(Object o) {
        if (o == null) return null;
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
