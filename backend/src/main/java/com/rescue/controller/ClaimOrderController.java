package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.util.ExternalRetCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一体化事故订单发起：把理赔侧的事故单原样转发到订单服务的
 * {@code /api/order/openApi/claim/allotOrder}。
 *
 * 这个接口只在内网（默认 http://10.9.131.107:9096）上有，公网 sos.jsecode.com 上是 404，
 * 所以地址单独配置（CLAIM_BASE_URL），后端必须跑在能连到该网段的机器上。
 *
 * 平台的返回格式还没摸清，所以只要网络上通了就一律 ok 返回，带上原始响应和推断出来的成败，
 * 由页面展示；只有连不上才 fail。
 */
@Slf4j
@RestController
@RequestMapping("/api/external/claim")
@RequiredArgsConstructor
public class ClaimOrderController {

    private static final String ALLOT_PATH = "/api/order/openApi/claim/allotOrder";

    private final RestTemplate restTemplate;

    @Value("${external.claim.base-url:http://10.9.131.107:9096}")
    private String baseUrl;

    /** 当前配置的地址 + TCP 是否连得上（不发业务请求） */
    @GetMapping("/ping")
    public ApiResponse<Map<String, Object>> ping() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("baseUrl", baseUrl);
        info.put("url", baseUrl + ALLOT_PATH);
        long start = System.currentTimeMillis();
        try {
            URI uri = URI.create(baseUrl);
            int port = uri.getPort() > 0 ? uri.getPort() : ("https".equals(uri.getScheme()) ? 443 : 80);
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(uri.getHost(), port), 5000);
            }
            info.put("reachable", true);
        } catch (Exception e) {
            info.put("reachable", false);
            info.put("detail", e.getMessage());
        }
        info.put("elapsedMs", System.currentTimeMillis() - start);
        return ApiResponse.ok(info);
    }

    @PostMapping("/allot-order")
    public ApiResponse<Map<String, Object>> allotOrder(@RequestBody Map<String, Object> body) {
        String url = baseUrl + ALLOT_PATH;
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        long start = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", url);
        try {
            ResponseEntity<Object> resp = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(body, headers), Object.class);
            out.put("httpStatus", resp.getStatusCode().value());
            fillVerdict(out, resp.getBody(), true);
        } catch (HttpStatusCodeException e) {
            out.put("httpStatus", e.getStatusCode().value());
            fillVerdict(out, e.getResponseBodyAsString(), false);
        } catch (ResourceAccessException e) {
            log.error("[claim] allotOrder network error url={}: {}", url, e.getMessage());
            String msg = e.getCause() instanceof SocketTimeoutException
                    ? "连接 " + baseUrl + " 超时"
                    : "连不上 " + baseUrl;
            return ApiResponse.fail(msg + "。这个接口只在内网，后端所在机器要能访问 10.9 网段"
                    + "（加路由或 VPN），或用 CLAIM_BASE_URL 改地址");
        } catch (Exception e) {
            log.error("[claim] allotOrder failed: {}", e.getMessage());
            return ApiResponse.fail("下单失败: " + e.getMessage());
        }
        out.put("elapsedMs", System.currentTimeMillis() - start);
        log.info("[claim] allotOrder accidentNo={} vehNo={} -> ok={} msg={}",
                body.get("accidentNo"), body.get("vehNo"), out.get("ok"), out.get("message"));
        return ApiResponse.ok(out);
    }

    /** 按常见的几种返回约定判断成败，并把原始响应放进 response */
    @SuppressWarnings("unchecked")
    private void fillVerdict(Map<String, Object> out, Object respBody, boolean http2xx) {
        out.put("response", respBody);
        boolean ok = http2xx;
        String message = null;
        if (respBody instanceof Map<?, ?> map) {
            Map<String, Object> m = (Map<String, Object>) map;
            if (m.containsKey("retCode")) {
                ok = http2xx && ExternalRetCode.isSuccess(m.get("retCode"));
            } else if (m.get("success") instanceof Boolean b) {
                ok = http2xx && b;
            } else if (m.containsKey("code")) {
                String c = String.valueOf(m.get("code"));
                ok = http2xx && ("0".equals(c) || "200".equals(c) || "1".equals(c));
            }
            for (String k : new String[]{"retMsg", "msg", "message", "error"}) {
                if (m.get(k) != null) { message = String.valueOf(m.get(k)); break; }
            }
            Object caseId = findCaseId(m);
            if (caseId != null) out.put("caseId", String.valueOf(caseId));
        } else if (respBody != null) {
            message = String.valueOf(respBody);
            if (message.length() > 300) message = message.substring(0, 300) + "…";
        }
        out.put("ok", ok);
        out.put("message", message);
    }

    @SuppressWarnings("unchecked")
    private Object findCaseId(Map<String, Object> m) {
        if (m.get("caseId") != null) return m.get("caseId");
        for (String k : new String[]{"detail", "data", "result"}) {
            Object v = m.get(k);
            if (v instanceof Map<?, ?> inner && inner.get("caseId") != null) return inner.get("caseId");
            if (v instanceof String s && !s.isBlank() && s.length() < 40) return s;
        }
        return null;
    }
}
