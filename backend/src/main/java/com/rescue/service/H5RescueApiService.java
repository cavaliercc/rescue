package com.rescue.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.controller.ExternalAuthController;
import com.rescue.util.ExternalRetCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 技师端 H5 页面（{@code jisH5}）那套接口的服务端封装，用于 H5 模拟。
 *
 * <p>与 {@link ExternalRescueApiService}（走技师 App token）不同，这里的技师身份靠
 * <b>H5 链接里的 id + 设备号 + 短信验证码</b>，openApi/H5 调用不带 token，只要
 * {@code from-where: didisosJisH5} 头。契约（2026-11 实测，见 CLAUDE.md「H5 模拟」）：
 * <ul>
 *   <li>POST body 要 {@code JSON → base64 → text/plain}；GET 不编码。</li>
 *   <li>成功响应 {@code retCode==1}；若带 {@code data} 字段（字符串）则是 base64，需解码。
 *       jis* / uploadJisPosition 的成功响应没有 data，是纯 {@code {retCode,retMsg}}。</li>
 *   <li>验证码校验 / 设备号校验用普通 JSON（不编码）。</li>
 * </ul>
 *
 * <p>派线下（{@code rms/offline/*}）与 genH5Link 是<b>坐席</b>接口，用运营 esb-token、普通 JSON，
 * 不带 from-where。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class H5RescueApiService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String GPS_TYPE = "gcj02";

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final ExternalAuthController authController;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    // ── 坐席侧：生成链接 + 派线下 ──────────────────────────────────────────

    /**
     * 生成技师 H5 链接，返回链接里的 id（后续 H5 接口都用它）。用运营坐席 token。
     */
    public String genH5Link(int rescueType, String caseId, int caseFromOrgId, int caseToOrgId, String esbToken) {
        String path = String.format("/api/rms/openApi/H5/genH5Link/%d/%s/%d/%d",
                rescueType, caseId, caseFromOrgId, caseToOrgId);
        Map<String, Object> resp = operatorWithRetry(esbToken, token -> operatorGet(path, token));
        Object link = resp == null ? null : resp.get("link");
        if (link == null) {
            throw new RuntimeException("genH5Link 未返回链接：" + resp);
        }
        return extractId(link.toString());
    }

    static String extractId(String link) {
        int i = link.indexOf("id=");
        if (i < 0) throw new RuntimeException("H5 链接里没有 id：" + link);
        String id = link.substring(i + 3);
        int amp = id.indexOf('&');
        return amp < 0 ? id : id.substring(0, amp);
    }

    /**
     * 把订单改调 / 首调成「线下技师」（executeFlag=3），H5 才认这单。用运营坐席 token。
     *
     * @param change true 走 orgDispatchUpdate（已有 taskId 的改调），false 走 supplierDispatchExecutive（首调）
     */
    public Map<String, Object> offlineDispatch(Map<String, Object> body, boolean change, String esbToken) {
        body.putIfAbsent("executeFlag", "3");
        body.putIfAbsent("dataTransMethod", 0);
        String path = change ? "/api/rms/offline/orgDispatchUpdate" : "/api/rms/offline/supplierDispatchExecutive";
        return operatorWithRetry(esbToken, token -> operatorPost(path, body, token));
    }

    // ── H5 侧：取单 / 验证码 / 设备号 ─────────────────────────────────────

    /** H5 getOrderInfo，返回解码后的订单对象（含 status / rescueCategoryList / taskId 等） */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getOrderInfo(String h5Id) {
        Object data = h5Get("/api/rms/openApi/H5/getOrderInfo/" + h5Id, true);
        return data instanceof Map ? (Map<String, Object>) data : new HashMap<>();
    }

    /**
     * H5 的「查询拍照要求及已拍照片」，按 h5Id 直接返回这单每一步要拍什么
     * （每项含 stepIdx / pictureType / pictureLabel / requiredFlag / thirdImgType）。
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getSampleImageAndCasePicture(String h5Id) {
        Object data = h5Get("/api/rms/openApi/H5/getSampleImageAndCasePicture/" + h5Id, true);
        if (data instanceof List<?> l) {
            List<Map<String, Object>> out = new java.util.ArrayList<>();
            for (Object o : l) if (o instanceof Map) out.add((Map<String, Object>) o);
            return out;
        }
        return java.util.Collections.emptyList();
    }

    /** 发送短信验证码，返回 sno */
    public String sendVerifyCode(String mobilePhone) {
        Map<String, Object> resp = h5GetRaw("/api/rms/openApi/H5/getMobileVerifyCode?mobilePhone=" + mobilePhone);
        Object sno = resp == null ? null : resp.get("sno");
        return sno == null ? null : sno.toString();
    }

    /** 校验短信验证码（成功即把设备号与该单绑定的前置） */
    public void checkVerifyCode(String mobilePhone, String sno, String verifyCode,
                                String caseId, String deviceNumber, String rescueCategory) {
        Map<String, Object> body = new HashMap<>();
        body.put("mobilePhone", mobilePhone);
        body.put("sno", sno);
        body.put("verifyCode", verifyCode);
        body.put("caseId", caseId);
        body.put("deviceNumber", deviceNumber);
        body.put("rescueCategory", rescueCategory);
        h5PostPlain("/api/rms/openApi/H5/checkMobileVerifyCode", body);
    }

    /** 每个技师动作前的设备号校验（签收后此单绑定了该设备号） */
    public void checkDevice(String caseId, String deviceNumber) {
        Map<String, Object> body = new HashMap<>();
        body.put("caseId", caseId);
        body.put("deviceNumber", deviceNumber);
        h5PostPlain("/api/rms/openApi/H5/checkCaseIdDeviceNumber", body);
    }

    // ── H5 侧：技师四步 + 位置上报 ────────────────────────────────────────

    public void jisSign(String h5Id, String caseId, String jisName, String jisPhone, double lon, double lat) {
        Map<String, Object> body = baseBody(caseId, lon, lat);
        body.put("jisName", jisName);
        body.put("jisPhone", jisPhone);
        h5PostEncoded("/api/rms/openApi/H5/jisSign/" + h5Id, body);
    }

    public void jisArrive(String h5Id, String caseId, String jisName, double lon, double lat) {
        Map<String, Object> body = baseBody(caseId, lon, lat);
        body.put("jisName", jisName);
        h5PostEncoded("/api/rms/openApi/H5/jisArrive/" + h5Id, body);
    }

    public void jisStart(String h5Id, String caseId, String jisName, double lon, double lat) {
        Map<String, Object> body = baseBody(caseId, lon, lat);
        body.put("jisName", jisName);
        h5PostEncoded("/api/rms/openApi/H5/jisStart/" + h5Id, body);
    }

    public void jisComplete(String h5Id, String caseId, String jisName, double lon, double lat, String rescueCategory) {
        Map<String, Object> body = baseBody(caseId, lon, lat);
        body.put("jisName", jisName);
        body.put("rescueCategory", rescueCategory);
        h5PostEncoded("/api/rms/openApi/H5/jisComplete/" + h5Id, body);
    }

    public void uploadPosition(String h5Id, String caseId, double lon, double lat) {
        Map<String, Object> body = baseBody(caseId, lon, lat);
        body.put("posTime", LocalDateTime.now().format(FMT));
        h5PostEncoded("/api/rms/openApi/H5/uploadJisPosition/" + h5Id, body);
    }

    private Map<String, Object> baseBody(String caseId, double lon, double lat) {
        Map<String, Object> body = new HashMap<>();
        body.put("caseId", caseId);
        body.put("lat", lat);
        body.put("lon", lon);
        body.put("gpsType", GPS_TYPE);
        return body;
    }

    // ── 低层请求 ─────────────────────────────────────────────────────────

    /**
     * 坐席接口调用：先用传入/缓存 token，token 失效（如 -999 无效的token凭证）时强刷缓存 token 重试一次。
     * 与 ExternalOrderController 的处理一致——前端可能带着过期 token，别让它直接失败。
     */
    private Map<String, Object> operatorWithRetry(String esbToken, java.util.function.Function<String, Map<String, Object>> call) {
        String token = (esbToken != null && !esbToken.isBlank()) ? esbToken : authController.getCachedToken();
        try {
            return call.apply(token);
        } catch (RuntimeException e) {
            if (isTokenError(e.getMessage())) {
                log.info("H5 坐席接口 token 失效，强刷后重试一次");
                return call.apply(authController.getCachedToken(true));
            }
            throw e;
        }
    }

    private static boolean isTokenError(String msg) {
        if (msg == null) return false;
        return msg.contains("-999") || msg.contains("token") || msg.contains("令牌") || msg.contains("登录");
    }

    private HttpHeaders h5Headers() {
        HttpHeaders h = new HttpHeaders();
        h.set("from-where", "didisosJisH5");
        return h;
    }

    /** H5 GET：decode=true 时把成功响应的 data（base64）解出来返回，否则返回整个响应 Map */
    private Object h5Get(String path, boolean decode) {
        Map<String, Object> resp = exchange(HttpMethod.GET, path, null, h5Headers());
        if (decode) {
            Object data = resp == null ? null : resp.get("data");
            if (data instanceof String s) return decodeData(s);
            return data;
        }
        return resp;
    }

    private Map<String, Object> h5GetRaw(String path) {
        return exchange(HttpMethod.GET, path, null, h5Headers());
    }

    /** H5 POST，body 走 base64 + text/plain */
    private void h5PostEncoded(String path, Map<String, Object> body) {
        HttpHeaders headers = h5Headers();
        headers.setContentType(MediaType.TEXT_PLAIN);
        exchange(HttpMethod.POST, path, encodeBody(body), headers);
    }

    /** H5 POST，普通 JSON（验证码 / 设备号校验） */
    private void h5PostPlain(String path, Map<String, Object> body) {
        HttpHeaders headers = h5Headers();
        headers.setContentType(MediaType.APPLICATION_JSON);
        exchange(HttpMethod.POST, path, writeJson(body), headers);
    }

    private Map<String, Object> operatorGet(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) headers.set("esb-token", token);
        return exchange(HttpMethod.GET, path, null, headers);
    }

    private Map<String, Object> operatorPost(String path, Map<String, Object> body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.set("esb-token", token);
        return exchange(HttpMethod.POST, path, writeJson(body), headers);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> exchange(HttpMethod method, String path, Object body, HttpHeaders headers) {
        String url = baseUrl + path;
        HttpEntity<Object> entity = new HttpEntity<>(body, headers);
        try {
            ResponseEntity<Map> response = restTemplate.exchange(url, method, entity, Map.class);
            Map<String, Object> result = response.getBody();
            if (result != null) {
                Object retCode = result.get("retCode");
                // H5 契约：retCode==1 成功；沿用 ExternalRetCode（0/1 都算成功）
                if (retCode != null && !ExternalRetCode.isSuccess(retCode)) {
                    String retMsg = result.getOrDefault("retMsg", "未知错误").toString();
                    throw new RuntimeException("H5接口返回错误 [" + retCode + "]: " + retMsg);
                }
            }
            return result;
        } catch (RuntimeException e) {
            log.warn("H5 API 调用失败 [{} {}]: {}", method, url, e.getMessage());
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("H5接口调用失败: " + e.getMessage(), e);
        }
    }

    private String writeJson(Object body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new RuntimeException("序列化请求体失败", e);
        }
    }

    private String encodeBody(Object body) {
        return Base64.getEncoder().encodeToString(writeJson(body).getBytes(StandardCharsets.UTF_8));
    }

    private Object decodeData(String base64) {
        try {
            String json = new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            log.warn("H5 响应 data 解码失败: {}", e.getMessage());
            return null;
        }
    }
}
