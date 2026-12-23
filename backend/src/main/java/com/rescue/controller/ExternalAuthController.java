package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.service.ManualTokenService;
import com.rescue.util.ExternalRetCode;
import com.rescue.util.Sm2Util;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 外部 SOS v3 自动登录代理。
 *
 * <p>前端无需手填 ESB Token：调用 {@code POST /api/external/auth/login} 后，后端在服务端完成
 * 三步登录（取验证码 requestId → 取 SM2 公钥 → SM2 加密密码后登录），返回可作为 ESB Token 使用的
 * {@code data.token}。验证码在 test 环境固定为配置值（默认 1234）。</p>
 *
 * <p>自动登录用不了时，可在前端顶栏「令牌」里手工填 esb-token（{@code /manual-token}，见
 * {@link ManualTokenService}）：填了就<b>优先用手动令牌、不再自动登录</b>，清掉才恢复自动登录。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/external/auth")
@RequiredArgsConstructor
public class ExternalAuthController {

    private final RestTemplate restTemplate;
    private final ManualTokenService manualTokens;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    @Value("${external.rescue.auth.login-name:admin@1000}")
    private String defaultLoginName;

    @Value("${external.rescue.auth.password:}")
    private String defaultPassword;

    @Value("${external.rescue.auth.verify-code:1234}")
    private String verifyCode;

    /**
     * 救援公司（供应商）后台账号，专门用来提交问题报备：2026-10-14 起平台的 `problemReport/record/add`
     * 只认订单当前所属救援公司的账号，坐席（运营代理商）提交一律回「订单已改派,无法问题报备」，
     * 技师 App 账号则回成功但不落库。没配就退回坐席 token（平台会拒）。账号放 `.env`，不进仓库。
     */
    @Value("${external.rescue.supplier-auth.login-name:}")
    private String supplierLoginName;
    @Value("${external.rescue.supplier-auth.password:}")
    private String supplierPassword;

    /**
     * 客服账号，专门用来<b>整单取消</b>（{@code rms/agentStaffCancel}）：坐席 admin@1000 只有「投诉取消」权限，
     * 没投诉的单回「该订单无投诉，您没有取消该订单的权限」；客服 kefugm@1000 能直接取消（2026-11-30 实测）。
     * 密码不填就用坐席密码（两个账号同一个密码）。
     */
    @Value("${external.rescue.cs-auth.login-name:kefugm@1000}")
    private String csLoginName;
    @Value("${external.rescue.cs-auth.password:}")
    private String csPassword;

    /**
     * 管理员 / 核算账号（默认 admin@1000，含 100111 代理商核算员 / 100103 核算经理 / 100108 供应商经理），
     * 专门用于审核流程（audit_order：查核算/补传照片/改待审核/核算绑定/提交审核）；密码不填沿用默认密码。
     */
    @Value("${external.rescue.admin-auth.login-name:admin@1000}")
    private String adminLoginName;
    @Value("${external.rescue.admin-auth.password:}")
    private String adminPassword;

    /**
     * 其它救援公司的调度账号（多任务预派单用）：`账号:密码`，多个用分号隔开。
     * 平台的预派单接单只认被预派公司自己的调度账号，所以每家要报的公司都得有一个。
     * 不用写机构编号——登录返回的 `user.acctOrg.id` 就是。上面的报备账号也算一个。
     */
    @Value("${external.rescue.supplier-accounts:}")
    private String extraSupplierAccounts;

    /** token 缓存有效期（分钟）；token 为不透明字符串、响应无过期信息，故用保守 TTL，过期后自动重登。 */
    @Value("${external.rescue.auth.token-ttl-minutes:60}")
    private long tokenTtlMinutes;

    // 救援技师 App 登录参数（/api/auth/v2/appLogin），值放 .env；password 填明文，或从 App 登录请求里抄来的 SM2 密文（原样发）
    @Value("${external.rescue.app-login.login-name:}")
    private String appLoginName;
    @Value("${external.rescue.app-login.password:}")
    private String appPassword;
    @Value("${external.rescue.app-login.login-name-2:}")
    private String appLoginName2;
    @Value("${external.rescue.app-login.password-2:}")
    private String appPassword2;
    @Value("${external.rescue.app-login.app-name:didisosAndroidApp}")
    private String appName;
    @Value("${external.rescue.app-login.app-uuid:}")
    private String appUuid;
    @Value("${external.rescue.app-login.app-version:3.9.11}")
    private String appVersion;
    @Value("${external.rescue.app-login.client-name:HONOR(KOZ-AL00)}")
    private String appClientName;
    @Value("${external.rescue.app-login.device-token:}")
    private String appDeviceToken;
    @Value("${external.rescue.app-login.app-uuid-2:}")
    private String appUuid2;
    @Value("${external.rescue.app-login.device-token-2:}")
    private String appDeviceToken2;
    @Value("${external.rescue.app-login.os-version:10}")
    private String appOsVersion;
    /**
     * 其他 App 技师（多半是别的救援公司的）：{@code 账号,appUUID,deviceToken[,密码明文]}，多位用 {@code ;} 隔开。
     * 密码不填用坐席默认密码；明文登录时现取平台公钥做 SM2 加密（和网页登录同一把公钥，2026-12-07 实测 App 登录认）。
     * 技师的 key 就是账号（小写），所属救援公司看登录结果的 acctOrg。
     */
    @Value("${external.rescue.app-login.techs:}")
    private String extraAppTechs;

    /** 网络抖动时每个外部调用的最大重试次数（外部主机出站不稳定，单次易超时）。 */
    private static final int MAX_RETRIES = 2;
    /** 重试退避基数（毫秒），第 n 次重试退避 RETRY_BACKOFF_MS * n。 */
    private static final long RETRY_BACKOFF_MS = 500;

    /** 按 loginName 缓存登录结果，命中且未过期时直接返回，避免每次走 3 步登录（慢且易因大响应体截断）。 */
    private final Map<String, CachedLogin> tokenCache = new ConcurrentHashMap<>();
    /** 账号 → 最近一次登录失败的原因，登录成功就清掉 */
    private final Map<String, String> loginProblems = new ConcurrentHashMap<>();

    /** 单个账号的缓存项：登录结果（token + user）及写入时刻。 */
    private static final class CachedLogin {
        final Map<String, Object> result;
        final long cachedAtMillis;

        CachedLogin(Map<String, Object> result, long cachedAtMillis) {
            this.result = result;
            this.cachedAtMillis = cachedAtMillis;
        }
    }

    /**
     * 自动登录（缓存优先）。请求体可选字段：{@code loginName}、{@code password}、
     * {@code forceRefresh}（true 时跳过缓存强制重登）。命中未过期缓存时直接返回，不走外部 3 步登录。
     */
    @PostMapping("/login")
    public ApiResponse<Map<String, Object>> login(
            @RequestBody(required = false) Map<String, Object> body) {
        String loginName = strOr(body, "loginName", defaultLoginName);
        String password = strOr(body, "password", defaultPassword);
        boolean forceRefresh = body != null && Boolean.parseBoolean(String.valueOf(body.get("forceRefresh")));

        ApiResponse<Map<String, Object>> manual = manualLogin(loginName);
        if (manual != null) return manual;
        if (!forceRefresh) {
            CachedLogin cached = tokenCache.get(loginName);
            if (cached != null && System.currentTimeMillis() - cached.cachedAtMillis < tokenTtlMinutes * 60_000L) {
                return ApiResponse.ok(cached.result);
            }
        }
        return withManualHint(doLogin(loginName, password));
    }

    /** 强制重新获取 token（等价于 {@code /login} 带 forceRefresh=true），供前端"重新获取"按钮调用。 */
    @PostMapping("/refresh")
    public ApiResponse<Map<String, Object>> refresh(
            @RequestBody(required = false) Map<String, Object> body) {
        String loginName = strOr(body, "loginName", defaultLoginName);
        String password = strOr(body, "password", defaultPassword);
        ApiResponse<Map<String, Object>> manual = manualLogin(loginName);
        if (manual != null) return manual;
        return withManualHint(doLogin(loginName, password));
    }

    /** 默认坐席账号填了手动令牌时，{@code /login} {@code /refresh} 直接回它（{@code manual=true}），不走自动登录 */
    private ApiResponse<Map<String, Object>> manualLogin(String loginName) {
        if (!defaultLoginName.equals(loginName)) return null;
        String manual = manualTokens.get(ManualTokenService.OPERATOR);
        if (manual == null) return null;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", manual);
        result.put("manual", true);
        return ApiResponse.ok(result);
    }

    private static ApiResponse<Map<String, Object>> withManualHint(ApiResponse<Map<String, Object>> resp) {
        if (resp == null || resp.getData() != null) return resp;
        return ApiResponse.fail(resp.getMsg() + "（自动登录不可用时，可在顶栏「令牌」里手动填写 esb-token）");
    }

    /**
     * 获取默认账号缓存中的 ESB token，供其他控制器/服务在调用外部 SOS 接口时透传 esb-token 头使用。
     * 缓存未命中或已过期时自动触发 3 步登录刷新。返回 null 表示登录失败（详细错误已记录到日志）。
     */
    public String getCachedToken() {
        return getCachedToken(false);
    }

    /**
     * 见 {@link #getCachedToken()}。{@code forceRefresh=true} 跳过缓存强制重登。
     * 填了手动令牌时一律回手动令牌（含 forceRefresh：前一次被拒的可能是前端带来的旧令牌，换成手动的再试才有意义）。
     */
    public String getCachedToken(boolean forceRefresh) {
        String manual = manualTokens.get(ManualTokenService.OPERATOR);
        if (manual != null) return manual;
        return cachedToken(defaultLoginName, defaultPassword, forceRefresh);
    }

    /** 坐席令牌拿不到时给人看的话：带上登录失败的原因（没配密码 / 密码不对 / 连不上平台） */
    public String operatorLoginFailure() {
        return "平台坐席账号登录失败：" + loginProblems.getOrDefault(defaultLoginName, "平台没有回令牌")
                + "。也可以在顶栏「令牌」里手动填写 esb-token";
    }

    /** 默认运营坐席账号名（通常为 admin@1000） */
    public String operatorLoginName() {
        return defaultLoginName;
    }

    /** 默认运营坐席（admin@1000）登录后返回的 acctId（用于核算绑定 lockCase）；未取到回 null */
    @SuppressWarnings("unchecked")
    public String getOperatorAcctId() {
        Map<String, Object> login = cachedLogin(defaultLoginName, defaultPassword, false);
        if (login == null) return null;
        Object userObj = login.get("user");
        if (userObj instanceof Map<?, ?> u) {
            Object id = u.get("acctId");
            if (id == null) id = u.get("id");
            if (id != null && !String.valueOf(id).isBlank()) return String.valueOf(id).trim();
        }
        return null;
    }

    /** 坐席当前是否在用手动令牌 */
    public boolean usingManualToken() {
        return manualTokens.get(ManualTokenService.OPERATOR) != null;
    }

    /** 手动令牌被平台拒了（401），记下来给顶栏显示「已失效」 */
    public void markManualTokenRejected(String token) {
        manualTokens.markRejected(ManualTokenService.OPERATOR, token);
    }

    /** 是否配了救援公司报备账号 */
    public boolean hasSupplierAccount() {
        return supplierLoginName != null && !supplierLoginName.isBlank()
                && supplierPassword != null && !supplierPassword.isBlank();
    }

    /** 救援公司报备账号名（未配置为空串），用于失败说明 */
    public String supplierLoginName() {
        return hasSupplierAccount() ? supplierLoginName : "";
    }

    /** 救援公司报备账号的 token：手动填的优先，其次缓存 / 自动登录；未配置或登录失败返回 null */
    public String getSupplierToken(boolean forceRefresh) {
        String manual = manualTokens.get(ManualTokenService.SUPPLIER);
        if (manual != null) return manual;
        return hasSupplierAccount() ? cachedToken(supplierLoginName, supplierPassword, forceRefresh) : null;
    }

    /** 客服账号名，用于失败说明 */
    public String csLoginName() {
        return csLoginName;
    }

    /** 客服账号的 token（缓存 / 自动登录，不走手动令牌）；登录失败返回 null */
    public String getCsToken(boolean forceRefresh) {
        String pwd = csPassword == null || csPassword.isBlank() ? defaultPassword : csPassword;
        return cachedToken(csLoginName, pwd, forceRefresh);
    }

    /** 客服账号（默认 kefugm@1000）登录后返回的 acctId（用于坐席异常响应 addResponse）；未取到回 null */
    public String getCsAcctId() {
        String pwd = csPassword == null || csPassword.isBlank() ? defaultPassword : csPassword;
        Map<String, Object> login = cachedLogin(csLoginName, pwd, false);
        if (login == null) return null;
        Object userObj = login.get("user");
        if (userObj instanceof Map<?, ?> u) {
            Object id = u.get("acctId");
            if (id == null) id = u.get("id");
            if (id != null && !String.valueOf(id).isBlank()) return String.valueOf(id).trim();
        }
        return null;
    }

    /** AI助手可用的两个后台账号：客服（默认 kefugm@1000）、管理员 / 核算（默认 admin@1000） */
    public enum Account { CS, ADMIN }

    /** 账号在平台上的角色：{@code modules} = 登录返回的 {@code user.moduleIdList}（平台前端按它控制按钮） */
    public record AccountRoles(Account account, String loginName, java.util.Set<String> modules, List<String> roleNames) {
        public String label() {
            return loginName + (roleNames.isEmpty() ? "" : "（" + String.join("、", roleNames) + "）");
        }
    }

    /** 读账号的角色（用缓存的登录结果）；登录失败或响应里没有 moduleIdList 时返回 null = 不知道 */
    @SuppressWarnings("unchecked")
    public AccountRoles rolesOf(Account account) {
        String name = account == Account.CS ? csLoginName : adminLoginName;
        String own = account == Account.CS ? csPassword : adminPassword;
        String pwd = own == null || own.isBlank() ? defaultPassword : own;
        Map<String, Object> login;
        try {
            login = cachedLogin(name, pwd, false);
        } catch (RuntimeException e) {
            log.warn("读账号 {} 的角色失败: {}", name, e.getMessage());
            return null;
        }
        if (login == null || !(login.get("user") instanceof Map<?, ?> u)) return null;
        if (!(u.get("moduleIdList") instanceof java.util.Collection<?> mods)) return null;
        java.util.Set<String> modules = new java.util.LinkedHashSet<>();
        for (Object m : mods) if (m != null) modules.add(String.valueOf(m).trim());
        List<String> roles = new java.util.ArrayList<>();
        if (u.get("roleList") instanceof java.util.Collection<?> rl) {
            for (Object r : rl) {
                if (r instanceof Map<?, ?> rm) {
                    Object n = rm.get("roleName") != null ? rm.get("roleName") : rm.get("name");
                    if (n != null && !String.valueOf(n).isBlank()) roles.add(String.valueOf(n).trim());
                }
            }
        }
        return new AccountRoles(account, name, modules, roles);
    }

    /** 管理员/核算账号名（默认 admin@1000） */
    public String adminLoginName() {
        return adminLoginName;
    }

    /** 管理员/核算账号（admin@1000）的 token（缓存 / 自动登录）；密码不填沿用默认密码 */
    public String getAdminToken(boolean forceRefresh) {
        String pwd = adminPassword == null || adminPassword.isBlank() ? defaultPassword : adminPassword;
        return cachedToken(adminLoginName, pwd, forceRefresh);
    }

    /** 管理员/核算账号（admin@1000）登录后返回的 acctId（用于核算绑定 lockCase）；未取到回 null */
    public String getAdminAcctId() {
        String pwd = adminPassword == null || adminPassword.isBlank() ? defaultPassword : adminPassword;
        Map<String, Object> login = cachedLogin(adminLoginName, pwd, false);
        if (login == null) return null;
        Object userObj = login.get("user");
        if (userObj instanceof Map<?, ?> u) {
            Object id = u.get("acctId");
            if (id == null) id = u.get("id");
            if (id != null && !String.valueOf(id).isBlank()) return String.valueOf(id).trim();
        }
        return null;
    }

    // ── 手动令牌（自动登录不可用时用）──────────────────────────────────

    /** 两个槽位的状态（不回完整令牌）+ 对应账号名 */
    @GetMapping("/manual-token")
    public ApiResponse<Map<String, Object>> manualTokenStatus() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> operator = manualTokens.status(ManualTokenService.OPERATOR);
        operator.put("account", defaultLoginName);
        out.put(ManualTokenService.OPERATOR, operator);
        Map<String, Object> supplier = manualTokens.status(ManualTokenService.SUPPLIER);
        supplier.put("account", supplierLoginName());
        out.put(ManualTokenService.SUPPLIER, supplier);
        out.put("persistent", manualTokens.isPersistent());
        return ApiResponse.ok(out);
    }

    /** 保存手动令牌。请求体 {@code {role: operator|supplier, token}}；保存后清掉该账号的自动登录缓存 */
    @PostMapping("/manual-token")
    public ApiResponse<Map<String, Object>> saveManualToken(@RequestBody Map<String, Object> body) {
        try {
            String role = ManualTokenService.role(strOr(body, "role", ManualTokenService.OPERATOR));
            manualTokens.set(role, body == null ? null : (String) body.get("token"));
            tokenCache.remove(ManualTokenService.SUPPLIER.equals(role) ? supplierLoginName : defaultLoginName);
            return manualTokenStatus();
        } catch (IllegalArgumentException | ClassCastException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    /** 清除手动令牌，恢复自动登录 */
    @DeleteMapping("/manual-token")
    public ApiResponse<Map<String, Object>> clearManualToken(
            @RequestParam(name = "role", defaultValue = ManualTokenService.OPERATOR) String role) {
        try {
            manualTokens.clear(ManualTokenService.role(role));
            return manualTokenStatus();
        } catch (IllegalArgumentException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    /**
     * 用手动令牌调一次平台的数据字典接口（轻量、任何登录账号都能查），看平台认不认。
     * 回 {@code {ok, message}}；平台拒绝时把令牌标成已失效，通过时清掉失效标记。
     */
    @SuppressWarnings("unchecked")
    @PostMapping("/manual-token/verify")
    public ApiResponse<Map<String, Object>> verifyManualToken(
            @RequestParam(name = "role", defaultValue = ManualTokenService.OPERATOR) String role) {
        String r;
        try {
            r = ManualTokenService.role(role);
        } catch (IllegalArgumentException e) {
            return ApiResponse.fail(e.getMessage());
        }
        String token = manualTokens.get(r);
        if (token == null) return ApiResponse.fail("还没有填写手动令牌");

        Map<String, Object> out = new LinkedHashMap<>();
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("esb-token", token);
            ResponseEntity<Map> resp = restTemplate.exchange(baseUrl + "/api/oms/getDictItemList", HttpMethod.POST,
                    new HttpEntity<>(Map.of("dictType", "PROBLEM_REPORT_INPUT_TYPE"), headers), Map.class);
            Map<String, Object> respBody = resp.getBody();
            Object retCode = respBody == null ? null : respBody.get("retCode");
            String retMsg = respBody == null ? "无响应" : String.valueOf(respBody.getOrDefault("retMsg", ""));
            if (ExternalRetCode.isSuccess(retCode)) {
                manualTokens.markVerified(r, token);
                out.put("ok", true);
                out.put("message", "平台已接受该令牌");
            } else {
                if (looksLikeTokenError(retCode, retMsg)) manualTokens.markRejected(r, token);
                out.put("ok", false);
                out.put("message", "平台回 [" + retCode + "] " + retMsg);
            }
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 401) manualTokens.markRejected(r, token);
            out.put("ok", false);
            out.put("message", e.getStatusCode().value() == 401
                    ? "平台拒绝该令牌（401），可能已过期，请重新复制一个"
                    : "平台返回 HTTP " + e.getStatusCode().value());
        } catch (ResourceAccessException e) {
            out.put("ok", false);
            out.put("message", e.getCause() instanceof SocketTimeoutException
                    ? "连不上平台（超时）：后端所在服务器到 " + baseUrl + " 的网络不通，令牌填了也用不上，"
                      + "需要配 HTTP_PROXY_HOST/HTTP_PROXY_PORT 或换一台能访问平台的机器"
                    : "连不上平台: " + e.getMessage());
        } catch (Exception e) {
            out.put("ok", false);
            out.put("message", "校验失败: " + e.getMessage());
        }
        out.put("status", manualTokens.status(r));
        return ApiResponse.ok(out);
    }

    private static boolean looksLikeTokenError(Object retCode, String retMsg) {
        String code = String.valueOf(retCode).trim();
        return "-999".equals(code) || retMsg.contains("token") || retMsg.contains("令牌") || retMsg.contains("登录");
    }

    /** 一个救援公司调度账号 */
    public record SupplierAccount(String loginName, String password) {
    }

    /** 全部救援公司调度账号：报备账号在前，再接 {@code supplier-accounts} 里的，按账号名去重 */
    public List<SupplierAccount> supplierAccounts() {
        Map<String, SupplierAccount> all = new LinkedHashMap<>();
        if (hasSupplierAccount()) all.put(supplierLoginName, new SupplierAccount(supplierLoginName, supplierPassword));
        if (extraSupplierAccounts != null) {
            for (String entry : extraSupplierAccounts.split(";")) {
                int i = entry.indexOf(':');
                if (i <= 0) continue;
                String name = entry.substring(0, i).trim();
                String pwd = entry.substring(i + 1).trim();
                if (!name.isEmpty() && !pwd.isEmpty()) all.putIfAbsent(name, new SupplierAccount(name, pwd));
            }
        }
        return new ArrayList<>(all.values());
    }

    /** 登录结果（token + user，缓存优先）；登录失败返回 null */
    public Map<String, Object> cachedLogin(String loginName, String password, boolean forceRefresh) {
        if (!forceRefresh) {
            CachedLogin cached = tokenCache.get(loginName);
            if (cached != null && System.currentTimeMillis() - cached.cachedAtMillis < tokenTtlMinutes * 60_000L
                    && cached.result.get("token") != null) {
                return cached.result;
            }
        }
        ApiResponse<Map<String, Object>> resp = doLogin(loginName, password);
        if (resp.getData() == null) {
            loginProblems.put(loginName, resp.getMsg());
            return null;
        }
        loginProblems.remove(loginName);
        return resp.getData();
    }

    private String cachedToken(String loginName, String password, boolean forceRefresh) {
        Map<String, Object> result = cachedLogin(loginName, password, forceRefresh);
        return result == null ? null : String.valueOf(result.get("token"));
    }

    /**
     * 救援技师 App 登录（{@code POST /api/auth/v2/appLogin}），返回技师 token。
     * 与运营端登录不同：单次 POST，不缓存；密码是明文的现取公钥加密，已经是密文的原样发。
     * {@code tech} 选择技师：{@code hu}=胡伟（默认），{@code chen}=陈123456，或 {@code app-login.techs} 里配的账号（如 dd@1035）。
     */
    @PostMapping("/app-login")
    public ApiResponse<Map<String, Object>> appLogin(
            @RequestParam(name = "tech", defaultValue = "hu") String tech) {
        TechAccount account;
        try {
            account = techAccount(tech);
        } catch (IllegalArgumentException e) {
            return ApiResponse.fail(e.getMessage());
        }
        return doAppLogin(account);
    }

    /**
     * 一位技师的登录凭证 + 设备标识。设备标识必须每人一套：平台按 appUUID/deviceToken
     * 维护 App 会话，共用会让后登录的把先登录的挤下线。
     */
    record TechAccount(String loginName, String password, String appUuid, String deviceToken, boolean plainPassword) {
        /** SM2 密文是一长串十六进制（1 个字符的密码也有 194 位） */
        TechAccount(String loginName, String password, String appUuid, String deviceToken) {
            this(loginName, password, appUuid, deviceToken, !password.matches("[0-9a-fA-F]{194,}"));
        }

        boolean complete() {
            return !loginName.isBlank() && !password.isBlank() && !appUuid.isBlank() && !deviceToken.isBlank();
        }
    }

    private TechAccount techAccount(String tech) {
        if ("chen".equalsIgnoreCase(tech)) {
            return new TechAccount(appLoginName2, appPassword2, appUuid2, appDeviceToken2);
        }
        if (tech != null && !"hu".equalsIgnoreCase(tech)) {
            TechAccount extra = parseAppTechs(extraAppTechs, defaultPassword).get(tech.trim().toLowerCase());
            if (extra == null) throw new IllegalArgumentException("没有这个 App 技师：" + tech + "，可选 hu / chen / " + appTechKeys());
            return extra;
        }
        return new TechAccount(appLoginName, appPassword, appUuid, appDeviceToken);
    }

    /** 配置里的其他 App 技师账号（小写，按配置顺序），不含 hu / chen */
    public List<String> appTechKeys() {
        return new ArrayList<>(parseAppTechs(extraAppTechs, defaultPassword).keySet());
    }

    /** {@code 账号,appUUID,deviceToken[,密码]};… → 账号（小写）→ 凭证；缺设备标识的跳过（共用设备会互相挤下线） */
    static Map<String, TechAccount> parseAppTechs(String spec, String defaultPassword) {
        Map<String, TechAccount> out = new LinkedHashMap<>();
        if (spec == null || spec.isBlank()) return out;
        for (String entry : spec.split(";")) {
            String[] p = entry.trim().split(",", 4);
            if (p.length < 3 || p[0].isBlank() || p[1].isBlank() || p[2].isBlank()) {
                if (!entry.isBlank()) log.warn("[app-login] 技师配置「{}」要写成 账号,appUUID,deviceToken[,密码]，跳过", p[0]);
                continue;
            }
            String pwd = p.length > 3 && !p[3].isBlank() ? p[3].trim() : defaultPassword;
            out.putIfAbsent(p[0].trim().toLowerCase(), new TechAccount(p[0].trim(), pwd, p[1].trim(), p[2].trim(), true));
        }
        return out;
    }

    /** 用指定技师凭证执行 App 登录 */
    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> doAppLogin(TechAccount account) {
        if (!account.complete()) {
            return ApiResponse.fail("技师登录失败: 这位 App 技师的账号没配全（账号、密码、appUUID、deviceToken），在 .env 里填好 EXTERNAL_RESCUE_APP_* 再重启后端");
        }
        try {
            String password = account.password();
            if (account.plainPassword()) {
                Object pk = extract(getForMap(baseUrl + "/api/auth/openApi/getPublicKey"), "publicKey");
                if (pk == null) return ApiResponse.fail("技师登录失败: 取不到平台公钥");
                password = Sm2Util.encryptC1C3C2(password, String.valueOf(pk));
            }
            Map<String, Object> loginBody = new LinkedHashMap<>();
            loginBody.put("appName", appName);
            loginBody.put("appUUID", account.appUuid());
            loginBody.put("appVersion", appVersion);
            loginBody.put("clientName", appClientName);
            loginBody.put("clientType", 1);
            loginBody.put("deviceToken", account.deviceToken());
            loginBody.put("loginName", account.loginName());
            loginBody.put("osVersion", appOsVersion);
            loginBody.put("password", password);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            ResponseEntity<Map> resp = withRetry("appLogin", () -> restTemplate.exchange(
                    baseUrl + "/api/auth/v2/appLogin", HttpMethod.POST,
                    new HttpEntity<>(loginBody, headers), Map.class));
            Map<String, Object> respBody = resp.getBody();
            if (respBody == null) return ApiResponse.fail("技师登录无响应");

            Object token = extract(respBody, "token");
            if (token == null) {
                Object retMsg = respBody.getOrDefault("retMsg", respBody.getOrDefault("msg", "技师登录失败"));
                return ApiResponse.fail("技师登录失败: " + retMsg);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("token", token);
            Object user = extract(respBody, "user");
            if (user != null) result.put("user", user);
            return ApiResponse.ok(result);
        } catch (ResourceAccessException e) {
            log.error("App login network error: {}", e.getMessage());
            Throwable cause = e.getCause();
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage();
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("App login failed: {}", e.getMessage());
            return ApiResponse.fail("技师登录失败: " + e.getMessage());
        }
    }

    /** 执行外部 3 步登录，成功后写入缓存。 */
    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> doLogin(String loginName, String password) {
        // 没密码就别去试：平台可能会记失败次数、锁账号
        if (password == null || password.isBlank()) {
            log.warn("平台账号 {} 没有配密码，不登录", loginName);
            return ApiResponse.fail("没有配平台账号 " + loginName + " 的密码，在 .env 里填好（见 .env.example）再重启后端");
        }
        try {
            // 1) 取验证码 requestId
            Map<String, Object> codeResp = getForMap(baseUrl + "/api/auth/fetchVerifyCode");
            String requestId = String.valueOf(extract(codeResp, "requestId"));
            if (requestId == null || "null".equals(requestId)) {
                return ApiResponse.fail("获取验证码失败: 未返回 requestId");
            }

            // 2) 取 SM2 公钥
            Map<String, Object> keyResp = getForMap(baseUrl + "/api/auth/openApi/getPublicKey");
            Object pkObj = extract(keyResp, "publicKey");
            if (pkObj == null) {
                return ApiResponse.fail("获取公钥失败: 未返回 publicKey");
            }
            String publicKey = String.valueOf(pkObj);

            // 3) SM2 加密密码后登录
            String encryptedPwd = Sm2Util.encryptC1C3C2(password, publicKey);
            Map<String, Object> loginBody = new LinkedHashMap<>();
            loginBody.put("loginName", loginName);
            loginBody.put("password", encryptedPwd);
            loginBody.put("verifyCode", verifyCode);
            loginBody.put("requestId", requestId);
            loginBody.put("clientType", 0);
            loginBody.put("clientName", "浏览器");

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            ResponseEntity<Map> resp = withRetry("login", () -> restTemplate.exchange(
                    baseUrl + "/api/auth/v2/login", HttpMethod.POST,
                    new HttpEntity<>(loginBody, headers), Map.class));
            Map<String, Object> respBody = resp.getBody();
            if (respBody == null) return ApiResponse.fail("登录无响应");

            Object token = extract(respBody, "token");
            if (token == null) {
                Object retMsg = respBody.getOrDefault("retMsg", respBody.getOrDefault("msg", "登录失败"));
                return ApiResponse.fail("登录失败: " + retMsg);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("token", token);
            Object user = extract(respBody, "user");
            if (user != null) result.put("user", user);
            tokenCache.put(loginName, new CachedLogin(result, System.currentTimeMillis()));
            return ApiResponse.ok(result);
        } catch (ResourceAccessException e) {
            log.error("Auto login network error: {}", e.getMessage());
            Throwable cause = e.getCause();
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage();
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("Auto login failed: {}", e.getMessage());
            return ApiResponse.fail("自动登录失败: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> getForMap(String url) {
        ResponseEntity<Map> resp = withRetry(url, () -> restTemplate.getForEntity(url, Map.class));
        return resp.getBody();
    }

    /**
     * 执行外部网络调用，遇到 {@link RestClientException} 时最多重试 {@link #MAX_RETRIES} 次，
     * 每次重试前做线性退避。重试范围涵盖：
     * <ul>
     *   <li>{@link ResourceAccessException} —— 连接超时/不可达；</li>
     *   <li>响应体抽取失败（"Error while extracting response..."）—— 外部主机链路抖动时，
     *       约 170KB 的登录响应（含全国行政区划树）易在传输途中被截断，导致 JSON 解析失败。</li>
     * </ul>
     * HTTP 4xx/5xx 业务错误（{@code HttpStatusCodeException}）不在此重试，由上层处理。
     */
    private <T> T withRetry(String label, Supplier<T> call) {
        RestClientException last = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                return call.get();
            } catch (HttpStatusCodeException e) {
                throw e; // 业务/HTTP 状态错误不重试
            } catch (RestClientException e) {
                last = e;
                log.warn("External call [{}] attempt {}/{} failed: {}",
                        label, attempt + 1, MAX_RETRIES + 1, e.getMessage());
                if (attempt < MAX_RETRIES) {
                    try {
                        Thread.sleep(RETRY_BACKOFF_MS * (attempt + 1));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw last;
                    }
                }
            }
        }
        throw last;
    }

    /** 在响应顶层或其 data/detail 子对象中查找指定字段。 */
    @SuppressWarnings("unchecked")
    private Object extract(Map<String, Object> resp, String key) {
        if (resp == null) return null;
        if (resp.get(key) != null) return resp.get(key);
        for (String wrapper : new String[]{"data", "detail"}) {
            Object inner = resp.get(wrapper);
            if (inner instanceof Map && ((Map<String, Object>) inner).get(key) != null) {
                return ((Map<String, Object>) inner).get(key);
            }
        }
        return null;
    }

    private String strOr(Map<String, Object> body, String key, String fallback) {
        if (body == null) return fallback;
        Object v = body.get(key);
        if (v == null || String.valueOf(v).isBlank()) return fallback;
        return String.valueOf(v);
    }
}
