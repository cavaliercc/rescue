package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.service.VehiclePhotoService;
import com.rescue.util.ExternalRetCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 供应商车辆管理的外部接口代理（`sos.jsecode.com` 的 `/api/oms/vehicle/manage/*`）。
 *
 * 前端不能直连外部平台（跨域 + 坐席 token 在后端缓存），所以这里逐个转发，
 * 统一走 {@link ExternalAuthController#getCachedToken()} 并在 401 时刷新重试一次，
 * 与 {@link ExternalOrderController} 的写法保持一致。
 */
@Slf4j
@RestController
@RequestMapping("/api/external/vehicle")
@RequiredArgsConstructor
public class VehicleManageController {

    /**
     * 外部平台用 4098 表示「未查询到满足条件的数据」——这是**空结果不是错误**，
     * 直接按成功返回，否则五个子页只要没数据就会弹一个红色报错。
     */
    private static final int EMPTY_RESULT = 4098;

    private static final String OMS = "/api/oms";
    private static final String MANAGE = OMS + "/vehicle/manage";

    private final RestTemplate restTemplate;
    private final ExternalAuthController externalAuthController;
    private final VehiclePhotoService vehiclePhotoService;

    @Value("${external.rescue.base-url}")
    private String baseUrl;

    // ── 列表 / 详情 ──────────────────────────────────────────────

    /** 车辆列表（供应商视图） */
    @PostMapping("/list")
    public ApiResponse<Object> list(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, MANAGE + "/list", body, "查询车辆列表");
    }

    /** 车辆列表（平台视图） */
    @PostMapping("/list-by-manage")
    public ApiResponse<Object> listByManage(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, MANAGE + "/listByManage", body, "查询车辆列表");
    }

    /** 车辆详情（含 policyList / fileInfos） */
    @GetMapping("/detail/{vehId}")
    public ApiResponse<Object> detail(@PathVariable String vehId) {
        return proxy(HttpMethod.GET, MANAGE + "/detail/" + vehId, null, "查询车辆详情");
    }

    // ── 审批 / 状态 ──────────────────────────────────────────────

    /** 车辆审批：approveStatus + rejectReason（不通过必填） */
    @PostMapping("/approve")
    public ApiResponse<Object> approve(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, MANAGE + "/approve", body, "车辆审批");
    }

    @GetMapping("/delete/{vehId}")
    public ApiResponse<Object> delete(@PathVariable String vehId) {
        return proxy(HttpMethod.GET, MANAGE + "/delete/" + vehId, null, "删除车辆");
    }

    @GetMapping("/disable/{vehId}")
    public ApiResponse<Object> disable(@PathVariable String vehId) {
        return proxy(HttpMethod.GET, MANAGE + "/disable/" + vehId, null, "禁用车辆");
    }

    @GetMapping("/enable/{vehId}")
    public ApiResponse<Object> enable(@PathVariable String vehId) {
        return proxy(HttpMethod.GET, MANAGE + "/enable/" + vehId, null, "启用车辆");
    }

    // ── 临期提醒 ────────────────────────────────────────────────

    /** {annualInspectExpireCount, insuranceExpireCount, notUpdatedCount} */
    @PostMapping("/expire/count")
    public ApiResponse<Object> expireCount(@RequestBody(required = false) Map<String, Object> body) {
        return proxy(HttpMethod.POST, MANAGE + "/expireReminder/count",
                body == null ? Map.of() : body, "查询临期提醒数量");
    }

    @PostMapping("/expire/annual-inspect")
    public ApiResponse<Object> expireAnnualInspect(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, MANAGE + "/expireReminder/annualInspect", body, "查询年检临期列表");
    }

    @PostMapping("/expire/insurance")
    public ApiResponse<Object> expireInsurance(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, MANAGE + "/expireReminder/insurance", body, "查询保单临期列表");
    }

    /** {count} */
    @GetMapping("/wait-approve-count")
    public ApiResponse<Object> waitApproveCount() {
        return proxy(HttpMethod.GET, MANAGE + "/waitApproveCount", null, "查询待审批数量");
    }

    // ── 复用的下拉数据 ──────────────────────────────────────────

    /** 供应商下拉（平台侧按省市区 + 名称筛选） */
    @PostMapping("/company-list")
    public ApiResponse<Object> companyList(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, OMS + "/company/rescueCompanyList", body, "查询供应商列表");
    }

    /** 数据字典：dictType=RESCUE_VEH_TYPE（车型）/ RESCUE_CATEGORY（服务项目）等 */
    @PostMapping("/dict")
    public ApiResponse<Object> dict(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, OMS + "/getDictItemList", body, "查询数据字典");
    }

    // ── 新增 / 编辑（multipart）──────────────────────────────────

    /**
     * 新增车辆。外部接口是 multipart，且**只接受 multipart**（发 JSON 会 404），
     * 所以前端仍然发 JSON，由这里转成表单：
     * <ul>
     *   <li>{@code fields} —— 平铺的字符串字段，原样作为表单项（名字由前端决定，改字段名不用动后端）</li>
     *   <li>{@code photos} —— 要附带的证照，每项 {@code {part, label}}，后端按 label 生成占位 PNG 挂到 part 上</li>
     * </ul>
     */
    @PostMapping("/add")
    public ApiResponse<Object> add(@RequestBody Map<String, Object> body) {
        return multipart(MANAGE + "/add", body, "新增车辆");
    }

    /** 编辑车辆，同 add，额外带 vehId */
    @PostMapping("/modify")
    public ApiResponse<Object> modify(@RequestBody Map<String, Object> body) {
        return multipart(MANAGE + "/modify", body, "编辑车辆");
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Object> multipart(String path, Map<String, Object> body, String action) {
        Map<String, Object> fields = (Map<String, Object>) body.getOrDefault("fields", Map.of());
        List<Map<String, Object>> photos = (List<Map<String, Object>>) body.getOrDefault("photos", List.of());
        String plate = String.valueOf(fields.getOrDefault("vehNo", ""));

        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        fields.forEach((k, v) -> {
            if (v != null && !String.valueOf(v).isEmpty()) form.add(k, String.valueOf(v));
        });

        for (int i = 0; i < photos.size(); i++) {
            Map<String, Object> photo = photos.get(i);
            String part = String.valueOf(photo.get("part"));
            String label = String.valueOf(photo.getOrDefault("label", part));
            if (part == null || part.isBlank() || "null".equals(part)) continue;
            try {
                byte[] png = vehiclePhotoService.placeholderPng(label, plate, i);
                String fileName = (plate.isBlank() ? "vehicle" : plate) + "_" + label + ".png";
                form.add(part, new ByteArrayResource(png) {
                    @Override
                    public String getFilename() {
                        return fileName;
                    }
                });
            } catch (Exception e) {
                log.warn("[vehicle] 生成占位图失败 part={} label={}: {}", part, label, e.getMessage());
            }
        }

        return send(HttpMethod.POST, path, form, MediaType.MULTIPART_FORM_DATA, action);
    }

    // ── 转发与错误处理 ──────────────────────────────────────────

    private ApiResponse<Object> proxy(HttpMethod method, String path, Object body, String action) {
        return send(method, path, body, MediaType.APPLICATION_JSON, action);
    }

    private ApiResponse<Object> send(HttpMethod method, String path, Object body,
                                     MediaType contentType, String action) {
        String url = baseUrl + path;
        String token = externalAuthController.getCachedToken();
        if (token == null || token.isBlank()) {
            return ApiResponse.fail("获取外部认证 token 失败，请检查外部认证配置");
        }
        try {
            return handle(exchange(method, url, body, contentType, token), action);
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 401) {
                log.warn("[vehicle] {} 401，刷新 token 后重试", action);
                String fresh = externalAuthController.getCachedToken(true);
                if (fresh == null || fresh.isBlank()) {
                    return ApiResponse.fail("刷新外部认证 token 失败");
                }
                try {
                    return handle(exchange(method, url, body, contentType, fresh), action);
                } catch (Exception ex) {
                    log.error("[vehicle] {} 重试失败: {}", action, ex.getMessage());
                    return ApiResponse.fail(action + "失败: " + ex.getMessage());
                }
            }
            log.error("[vehicle] {} HTTP 错误 status={}: {}", action, e.getStatusCode(), e.getMessage());
            return ApiResponse.fail(action + "失败: " + e.getMessage());
        } catch (ResourceAccessException e) {
            log.error("[vehicle] {} 网络错误: {}", action, e.getMessage());
            Throwable cause = e.getCause();
            return ApiResponse.fail(cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage());
        } catch (Exception e) {
            log.error("[vehicle] {} 失败: {}", action, e.getMessage());
            return ApiResponse.fail(action + "失败: " + e.getMessage());
        }
    }

    private ResponseEntity<Object> exchange(HttpMethod method, String url, Object body,
                                            MediaType contentType, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(contentType);
        headers.set("esb-token", token);
        HttpEntity<Object> entity = body == null
                ? new HttpEntity<>(headers)
                : new HttpEntity<>(body, headers);
        return restTemplate.exchange(url, method, entity, Object.class);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Object> handle(ResponseEntity<Object> resp, String action) {
        Object respBody = resp.getBody();
        if (!(respBody instanceof Map)) {
            return ApiResponse.ok(respBody);
        }
        Map<String, Object> map = (Map<String, Object>) respBody;
        Object retCode = map.get("retCode");
        if (ExternalRetCode.isSuccess(retCode) || isEmptyResult(retCode)) {
            // 原样返回，list / totalNum / detail / count 等字段由前端各自取用
            Map<String, Object> out = new LinkedHashMap<>(map);
            out.put("empty", isEmptyResult(retCode));
            return ApiResponse.ok(out);
        }
        String msg = String.valueOf(map.getOrDefault("retMsg", "未知错误"));
        log.warn("[vehicle] {} 被外部平台拒绝 retCode={} retMsg={}", action, retCode, msg);
        return ApiResponse.fail(action + "失败: " + msg);
    }

    private boolean isEmptyResult(Object retCode) {
        return retCode != null && String.valueOf(retCode).trim().equals(String.valueOf(EMPTY_RESULT));
    }
}
