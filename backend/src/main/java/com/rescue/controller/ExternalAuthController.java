package com.rescue.controller;

import com.rescue.dto.ApiResponse;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 外部 SOS v3 自动登录代理。
 *
 * <p>前端无需手填 ESB Token：调用 {@code POST /api/external/auth/login} 后，后端在服务端完成
 * 三步登录（取验证码 requestId → 取 SM2 公钥 → SM2 加密密码后登录），返回可作为 ESB Token 使用的
 * {@code data.token}。验证码在 test 环境固定为配置值（默认 1234）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/external/auth")
@RequiredArgsConstructor
public class ExternalAuthController {

    private final RestTemplate restTemplate;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    @Value("${external.rescue.auth.login-name:admin@1000}")
    private String defaultLoginName;

    @Value("${external.rescue.auth.password:M456@321}")
    private String defaultPassword;

    @Value("${external.rescue.auth.verify-code:1234}")
    private String verifyCode;

    /** token 缓存有效期（分钟）；token 为不透明字符串、响应无过期信息，故用保守 TTL，过期后自动重登。 */
    @Value("${external.rescue.auth.token-ttl-minutes:60}")
    private long tokenTtlMinutes;

    /** 网络抖动时每个外部调用的最大重试次数（外部主机出站不稳定，单次易超时）。 */
    private static final int MAX_RETRIES = 2;
    /** 重试退避基数（毫秒），第 n 次重试退避 RETRY_BACKOFF_MS * n。 */
    private static final long RETRY_BACKOFF_MS = 500;

    /** 按 loginName 缓存登录结果，命中且未过期时直接返回，避免每次走 3 步登录（慢且易因大响应体截断）。 */
    private final Map<String, CachedLogin> tokenCache = new ConcurrentHashMap<>();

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

        if (!forceRefresh) {
            CachedLogin cached = tokenCache.get(loginName);
            if (cached != null && System.currentTimeMillis() - cached.cachedAtMillis < tokenTtlMinutes * 60_000L) {
                return ApiResponse.ok(cached.result);
            }
        }
        return doLogin(loginName, password);
    }

    /** 强制重新获取 token（等价于 {@code /login} 带 forceRefresh=true），供前端"重新获取"按钮调用。 */
    @PostMapping("/refresh")
    public ApiResponse<Map<String, Object>> refresh(
            @RequestBody(required = false) Map<String, Object> body) {
        String loginName = strOr(body, "loginName", defaultLoginName);
        String password = strOr(body, "password", defaultPassword);
        return doLogin(loginName, password);
    }

    /** 执行外部 3 步登录，成功后写入缓存。 */
    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> doLogin(String loginName, String password) {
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
