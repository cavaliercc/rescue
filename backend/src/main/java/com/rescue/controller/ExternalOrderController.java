package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import com.rescue.service.CaseFileService;
import com.rescue.service.TaskService;


@Slf4j
@RestController
@RequestMapping("/api/external")
@RequiredArgsConstructor
public class ExternalOrderController {
    @PostMapping("/caseFile/autoUpload")
    public ApiResponse<Object> autoUpload(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "X-Esb-Token", required = false) String token) {
        String caseId = body.get("caseId");
        if (caseId == null) {
            return ApiResponse.fail("caseId is required");
        }

        // 优先用活跃任务里的外部任务号，取不到再退回请求体
        String workId = taskService.getActiveWorkIdByCaseId(caseId);
        if (workId == null) {
            workId = body.get("taskId");
        }
        log.info("AutoUpload triggered for caseId: {}, resolved external taskId(workId): {}", caseId, workId);

        if (workId == null) {
            return ApiResponse.fail("当前 case 没有活跃的模拟任务，且未提供 taskId (workId)");
        }

        try {
            return ApiResponse.ok(caseFileService.uploadRequiredPhotos(caseId, workId, token));
        } catch (RuntimeException e) {
            log.error("Auto upload failed caseId={}: {}", caseId, e.getMessage());
            return ApiResponse.fail(e.getMessage());
        }
    }

    @PostMapping("/caseFile/uploadImage")
    public ApiResponse<Object> uploadImage(
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @RequestParam("caseId") String caseId,
            @RequestParam(value = "taskId", required = false) String taskId,
            @RequestParam("caseFromOrgId") String caseFromOrgId,
            @RequestParam("fileType") String fileType,
            @RequestHeader(value = "X-Esb-Token", required = false) String token) {
        String url = baseUrl + "/api/oms/caseFile/uploadImage";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        if (token != null && !token.isBlank()) {
            headers.set("esb-token", token);
        } else {
            // 如果没传，可以尝试用系统默认的
            String cachedToken = externalAuthController.getCachedToken();
            if (cachedToken != null) {
                headers.set("esb-token", cachedToken);
            }
        }
        
        try {
            org.springframework.util.MultiValueMap<String, Object> body = new org.springframework.util.LinkedMultiValueMap<>();
            body.add("imgFile", file.getResource());
            body.add("caseId", caseId);
            if (taskId != null) body.add("taskId", taskId);
            body.add("caseFromOrgId", caseFromOrgId);
            body.add("fileType", fileType);
            // 也可能需要其他参数，根据外部接口要求

            ResponseEntity<Object> resp = restTemplate.exchange(
                url, HttpMethod.POST, new HttpEntity<>(body, headers), Object.class);
                
            Object respBody = resp.getBody();
            if (respBody == null) return ApiResponse.fail("外部接口无响应");
            if (respBody instanceof Map) {
                Map<String, Object> respMap = (Map<String, Object>) respBody;
                Object retCode = respMap.get("retCode");
                if (!isRetCodeSuccess(retCode)) {
                    return ApiResponse.fail(respMap.getOrDefault("retMsg", "上传失败").toString());
                }
            }
            return ApiResponse.ok(respBody);
        } catch (Exception e) {
            log.error("Upload image failed caseId={}: {}", caseId, e.getMessage());
            return ApiResponse.fail("上传失败: " + e.getMessage());
        }
    }

    private final RestTemplate restTemplate;
    private final ExternalAuthController externalAuthController;
    private final TaskService taskService;
    private final CaseFileService caseFileService;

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
            // addOrderForDidi 无 detail 字段，生成的订单号 caseId/workId 在返回顶层，故整体回传
            Object detail = respBody.get("detail");
            return ApiResponse.ok(detail != null ? detail : respBody);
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

    @PostMapping("/order/query")
    public ApiResponse<Object> queryOrderManage(@RequestBody Map<String, Object> body) {
        String url = baseUrl + "/api/order/queryOrderManage";
        String token = externalAuthController.getCachedToken();
        if (token == null || token.isBlank()) {
            return ApiResponse.fail("获取外部认证 token 失败，请检查外部认证配置");
        }
        try {
            return handleQueryOrderManageResponse(doQueryOrderManage(url, body, token));
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 401) {
                log.warn("Query order manage 401, refreshing token and retrying");
                String fresh = externalAuthController.getCachedToken(true);
                if (fresh == null || fresh.isBlank()) {
                    return ApiResponse.fail("刷新外部认证 token 失败");
                }
                try {
                    return handleQueryOrderManageResponse(doQueryOrderManage(url, body, fresh));
                } catch (Exception ex) {
                    log.error("Query order manage retry failed: {}", ex.getMessage());
                    return ApiResponse.fail("查询失败: " + ex.getMessage());
                }
            }
            log.error("Query order manage HTTP error status={}: {}", e.getStatusCode(), e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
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

    private ResponseEntity<Object> doQueryOrderManage(String url, Map<String, Object> body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        return restTemplate.exchange(url, HttpMethod.POST, new HttpEntity<>(body, headers), Object.class);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Object> handleQueryOrderManageResponse(ResponseEntity<Object> resp) {
        Object respBody = resp.getBody();
        if (respBody == null) return ApiResponse.fail("外部接口无响应");
        if (respBody instanceof java.util.List) {
            return ApiResponse.ok(respBody);
        }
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
    }

    @GetMapping("/order/sample-image")
    public ApiResponse<Object> getRescueSampleImage(
            @RequestParam(required = false) String companyId,
            @RequestParam(required = false) String rescueCategory,
            @RequestParam(required = false) String rescueResult) {
        String url = baseUrl + "/api/oms/getRescueSampleImage"
                + "?companyId=" + (companyId == null ? "" : companyId)
                + "&rescueCategory=" + (rescueCategory == null ? "" : rescueCategory)
                + "&rescueResult=" + (rescueResult == null ? "" : rescueResult);
        String token = externalAuthController.getCachedToken();
        if (token == null || token.isBlank()) {
            return ApiResponse.fail("获取外部认证 token 失败，请检查外部认证配置");
        }
        try {
            return handleSampleImageResponse(doGetSampleImage(url, token));
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 401) {
                log.warn("Get sample image 401, refreshing token and retrying");
                String fresh = externalAuthController.getCachedToken(true);
                if (fresh == null || fresh.isBlank()) {
                    return ApiResponse.fail("刷新外部认证 token 失败");
                }
                try {
                    return handleSampleImageResponse(doGetSampleImage(url, fresh));
                } catch (Exception ex) {
                    log.error("Get sample image retry failed: {}", ex.getMessage());
                    return ApiResponse.fail("查询失败: " + ex.getMessage());
                }
            }
            log.error("Get sample image HTTP error status={}: {}", e.getStatusCode(), e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
        } catch (ResourceAccessException e) {
            log.error("Get sample image network error: {}", e.getMessage());
            Throwable cause = e.getCause();
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage();
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("Get sample image failed: {}", e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
        }
    }

    private ResponseEntity<Object> doGetSampleImage(String url, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("esb-token", token);
        return restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), Object.class);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Object> handleSampleImageResponse(ResponseEntity<Object> resp) {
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
    }

    @PostMapping("/oms/acct/list")
    public ApiResponse<Object> queryAcctList(@RequestBody Map<String, Object> body) {
        String url = baseUrl + "/api/oms/acct/list";
        String token = externalAuthController.getCachedToken();
        if (token == null || token.isBlank()) {
            return ApiResponse.fail("获取外部认证 token 失败，请检查外部认证配置");
        }
        try {
            return handleQueryOrderManageResponse(doQueryAcctList(url, body, token));
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 401) {
                log.warn("Query acct list 401, refreshing token and retrying");
                String fresh = externalAuthController.getCachedToken(true);
                if (fresh == null || fresh.isBlank()) {
                    return ApiResponse.fail("刷新外部认证 token 失败");
                }
                try {
                    return handleQueryOrderManageResponse(doQueryAcctList(url, body, fresh));
                } catch (Exception ex) {
                    log.error("Query acct list retry failed: {}", ex.getMessage());
                    return ApiResponse.fail("查询失败: " + ex.getMessage());
                }
            }
            log.error("Query acct list HTTP error status={}: {}", e.getStatusCode(), e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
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

    private ResponseEntity<Object> doQueryAcctList(String url, Map<String, Object> body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        return restTemplate.exchange(url, HttpMethod.POST, new HttpEntity<>(body, headers), Object.class);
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
            Throwable cause = e.getCause();
            String causeType = cause != null ? cause.getClass().getSimpleName() : "unknown";
            String causeMsg = cause != null ? cause.getMessage() : e.getMessage();
            log.error("Query rescue task list network error caseId={} causeType={} causeMsg={}",
                    caseId, causeType, causeMsg, e);
            String msg = cause instanceof SocketTimeoutException
                    ? "外部服务连接超时(SocketTimeout)，请检查出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达(" + causeType + "): " + causeMsg;
            return ApiResponse.fail(msg);
        } catch (Exception e) {
            log.error("Query rescue task list failed caseId={}: {}", caseId, e.getMessage(), e);
            return ApiResponse.fail("查询失败: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    @GetMapping("/order/{caseId}")
    public ApiResponse<Map<String, Object>> queryOrder(@PathVariable String caseId) {
        String url = baseUrl + "/api/order/queryOrderByCaseId/" + caseId;
        String token = externalAuthController.getCachedToken();
        if (token == null || token.isBlank()) {
            return ApiResponse.fail("获取外部认证 token 失败，请检查外部认证配置");
        }
        try {
            ResponseEntity<Map> resp = doQueryOrder(url, token);
            return handleQueryOrderResponse(resp);
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 401) {
                log.warn("Query order 401 caseId={}, refreshing token and retrying", caseId);
                String fresh = externalAuthController.getCachedToken(true);
                if (fresh == null || fresh.isBlank()) {
                    return ApiResponse.fail("刷新外部认证 token 失败");
                }
                try {
                    ResponseEntity<Map> resp = doQueryOrder(url, fresh);
                    return handleQueryOrderResponse(resp);
                } catch (Exception ex) {
                    log.error("Query order retry failed caseId={}: {}", caseId, ex.getMessage());
                    return ApiResponse.fail("查询失败: " + ex.getMessage());
                }
            }
            log.error("Query order HTTP error caseId={} status={}: {}", caseId, e.getStatusCode(), e.getMessage());
            return ApiResponse.fail("查询失败: " + e.getMessage());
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

    @SuppressWarnings("rawtypes")
    private ResponseEntity<Map> doQueryOrder(String url, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        return restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), Map.class);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> handleQueryOrderResponse(ResponseEntity<Map> resp) {
        Map<String, Object> body = resp.getBody();
        if (body == null) return ApiResponse.fail("外部接口无响应");
        Object retCode = body.get("retCode");
        if (!isRetCodeSuccess(retCode)) {
            return ApiResponse.fail(body.getOrDefault("retMsg", "查询失败").toString());
        }
        return ApiResponse.ok((Map<String, Object>) body.get("detail"));
    }
}
