package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;
import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/external")
@RequiredArgsConstructor
public class ExternalOrderController {

    private final RestTemplate restTemplate;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    private static boolean isRetCodeSuccess(Object retCode) {
        if (retCode == null) return false;
        try {
            return Integer.parseInt(String.valueOf(retCode).trim()) >= 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    @GetMapping("/ping")
    public ApiResponse<Map<String, Object>> ping() {
        String url = baseUrl + "/actuator/health";
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("target", baseUrl);
        long start = System.currentTimeMillis();
        try {
            restTemplate.getForEntity(url, String.class);
            info.put("status", "reachable");
        } catch (ResourceAccessException e) {
            Throwable cause = e.getCause();
            info.put("status", cause instanceof SocketTimeoutException ? "connect_timeout" : "unreachable");
            info.put("detail", e.getMessage());
        } catch (Exception e) {
            // non-2xx is still reachable at network level
            info.put("status", "reachable");
        }
        info.put("elapsedMs", System.currentTimeMillis() - start);
        return ApiResponse.ok(info);
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/order/create")
    public ApiResponse<Object> createOrder(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Esb-Token", required = false) String token) {
        String url = baseUrl + "/api/order/addOrderForDidi";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null && !token.isBlank()) {
            headers.set("esb-token", token);
        }
        try {
            ResponseEntity<Map> resp = restTemplate.exchange(
                url, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
            Map<String, Object> respBody = resp.getBody();
            if (respBody == null) return ApiResponse.fail("外部接口无响应");
            Object retCode = respBody.get("retCode");
            if (!isRetCodeSuccess(retCode)) {
                return ApiResponse.fail(respBody.getOrDefault("retMsg", "创建失败").toString());
            }
            return ApiResponse.ok(respBody.get("detail"));
        } catch (ResourceAccessException e) {
            log.error("Create order network error: {}", e.getMessage());
            Throwable cause = e.getCause();
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage();
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("Create order failed: {}", e.getMessage());
            return ApiResponse.fail("创建失败: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/order/query")
    public ApiResponse<Object> queryOrderManage(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Esb-Token", required = false) String token) {
        String url = baseUrl + "/api/order/queryOrderManage";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null && !token.isBlank()) {
            headers.set("esb-token", token);
        }
        try {
            ResponseEntity<Object> resp = restTemplate.exchange(
                url, HttpMethod.POST, new HttpEntity<>(body, headers), Object.class);
            Object respBody = resp.getBody();
            if (respBody == null) return ApiResponse.fail("外部接口无响应");
            // Array response → direct list data
            if (respBody instanceof java.util.List) {
                return ApiResponse.ok(respBody);
            }
            // Object response → check retCode
            if (respBody instanceof Map) {
                Map<String, Object> respMap = (Map<String, Object>) respBody;
                Object retCode = respMap.get("retCode");
                if (!isRetCodeSuccess(retCode)) {
                    return ApiResponse.fail(respMap.getOrDefault("retMsg", "查询失败").toString());
                }
                Object detail = respMap.get("detail");
                return ApiResponse.ok(detail != null ? detail : respMap);
            }
            return ApiResponse.ok(respBody);
        } catch (ResourceAccessException e) {
            log.error("Query order manage network error: {}", e.getMessage());
            Throwable cause = e.getCause();
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage();
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("Query order manage failed: {}", e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/oms/acct/list")
    public ApiResponse<Object> queryAcctList(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Esb-Token", required = false) String token) {
        String url = baseUrl + "/api/oms/acct/list";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null && !token.isBlank()) {
            headers.set("esb-token", token);
        }
        try {
            ResponseEntity<Object> resp = restTemplate.exchange(
                url, HttpMethod.POST, new HttpEntity<>(body, headers), Object.class);
            Object respBody = resp.getBody();
            if (respBody == null) return ApiResponse.fail("外部接口无响应");
            // Array response → direct list data
            if (respBody instanceof java.util.List) {
                return ApiResponse.ok(respBody);
            }
            // Object response → check retCode
            if (respBody instanceof Map) {
                Map<String, Object> respMap = (Map<String, Object>) respBody;
                Object retCode = respMap.get("retCode");
                if (!isRetCodeSuccess(retCode)) {
                    return ApiResponse.fail(respMap.getOrDefault("retMsg", "查询失败").toString());
                }
                Object detail = respMap.get("detail");
                return ApiResponse.ok(detail != null ? detail : respMap);
            }
            return ApiResponse.ok(respBody);
        } catch (ResourceAccessException e) {
            log.error("Query acct list network error: {}", e.getMessage());
            Throwable cause = e.getCause();
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage();
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("Query acct list failed: {}", e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    @GetMapping("/rms/task-list/{caseId}")
    public ApiResponse<Object> queryRescueTaskListByCaseId(
            @PathVariable String caseId,
            @RequestHeader(value = "X-Esb-Token", required = false) String token) {
        String url = baseUrl + "/api/rms/queryRescueTaskListByCaseId";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null && !token.isBlank()) {
            headers.set("esb-token", token);
        }
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("caseId", caseId);
        try {
            ResponseEntity<Object> resp = restTemplate.exchange(
                url, HttpMethod.POST, new HttpEntity<>(body, headers), Object.class);
            Object respBody = resp.getBody();
            if (respBody == null) return ApiResponse.fail("外部接口无响应");
            if (respBody instanceof java.util.List) {
                return ApiResponse.ok(respBody);
            }
            if (respBody instanceof Map) {
                Map<String, Object> respMap = (Map<String, Object>) respBody;
                Object retCode = respMap.get("retCode");
                if (retCode != null && !isRetCodeSuccess(retCode)) {
                    return ApiResponse.fail(respMap.getOrDefault("retMsg", "查询失败").toString());
                }
                Object detail = respMap.get("detail");
                return ApiResponse.ok(detail != null ? detail : respMap);
            }
            return ApiResponse.ok(respBody);
        } catch (ResourceAccessException e) {
            log.error("Query rescue task list network error caseId={}: {}", caseId, e.getMessage());
            Throwable cause = e.getCause();
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage();
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("Query rescue task list failed caseId={}: {}", caseId, e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    @GetMapping("/order/{caseId}")
    public ApiResponse<Map<String, Object>> queryOrder(
            @PathVariable String caseId,
            @RequestHeader(value = "X-Sos-Token", required = false) String token) {
        String url = baseUrl + "/api/order/queryOrderByCaseId/" + caseId;
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null && !token.isBlank()) {
            headers.set("esb-token", token);
        }
        try {
            ResponseEntity<Map> resp = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), Map.class);
            Map<String, Object> body = resp.getBody();
            if (body == null) return ApiResponse.fail("外部接口无响应");
            Object retCode = body.get("retCode");
            if (!isRetCodeSuccess(retCode)) {
                return ApiResponse.fail(body.getOrDefault("retMsg", "查询失败").toString());
            }
            return ApiResponse.ok((Map<String, Object>) body.get("detail"));
        } catch (ResourceAccessException e) {
            log.error("Query order network error caseId={}: {}", caseId, e.getMessage());
            Throwable cause = e.getCause();
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage();
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("Query order failed caseId={}: {}", caseId, e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
        }
    }
}
