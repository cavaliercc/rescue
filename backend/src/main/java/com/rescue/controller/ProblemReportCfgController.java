package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.util.ExternalRetCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台报备配置的外部接口代理（`sos.jsecode.com` 的 `/api/oms/problem/*`）。
 *
 * 平台**确实有**一整套「报备分类 / 场景 / 客户分支」配置。2026-11-04 起只有两级：**分类 → 场景 → 客户分支明细**
 * （原来的「大类 → 二级分类 → 场景」去掉了一级，老数据的二级分类直接变成了场景），
 * 这里把它原样转发出来，供 {@code ReportSceneView} 的「平台配置」页直接读写；
 * 本系统自己那套 {@code report_category}/{@code report_scene}（见 {@link ReportController}）只用于模拟报备的匹配。
 *
 * 令牌与 401 重试见 {@link ExternalCaller}。客户分支启停是 PATCH，主 RestTemplate 发不了，走 {@code patchRestTemplate}。
 */
@Slf4j
@RestController
@RequestMapping("/api/external/report-cfg")
public class ProblemReportCfgController {

    /** 与车辆管理一致：4098 是「未查询到满足条件的数据」，空结果不是错误 */
    private static final int EMPTY_RESULT = 4098;

    private static final String OMS = "/api/oms";
    private static final String CATEGORY = OMS + "/problem/category";
    private static final String DETAIL = OMS + "/problem/detail";

    private final RestTemplate restTemplate;
    /** PATCH 用（JDK 的 HttpURLConnection 不支持 PATCH），见 RestTemplateConfig */
    private final RestTemplate patchRestTemplate;
    private final ExternalCaller externalCaller;

    // 两个 RestTemplate 只能靠 @Qualifier 区分，而项目里没有 lombok.config，
    // @RequiredArgsConstructor 不会把 @Qualifier 抄到构造参数上（两个都会拿到 @Primary 的那个），
    // 所以这里手写构造器
    public ProblemReportCfgController(RestTemplate restTemplate,
                                      @Qualifier("patchRestTemplate") RestTemplate patchRestTemplate,
                                      ExternalCaller externalCaller) {
        this.restTemplate = restTemplate;
        this.patchRestTemplate = patchRestTemplate;
        this.externalCaller = externalCaller;
    }

    @Value("${external.rescue.base-url}")
    private String baseUrl;

    // ── 分类 / 场景（同一套接口靠 parentCategoryId 分层）────────────────

    /** 分类列表（categoryLevel=0，平铺无 children），场景要按分类单独取 */
    @GetMapping("/category/tree")
    public ApiResponse<Object> categoryTree() {
        return proxy(HttpMethod.GET, CATEGORY + "/getFirstLevelList", null, "查询报备分类");
    }

    /**
     * 新增分类 / 场景：{@code {parentCategoryId?, categoryName}}，
     * 不传 parentCategoryId 即新建分类，挂在分类下的就是场景（categoryLevel=1）。
     * 平台**不回传新节点编号**，前端新增后需要重拉树。
     */
    @PostMapping("/category/add")
    public ApiResponse<Object> categoryAdd(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, CATEGORY + "/add", body, "新增报备分类");
    }

    /** 改名：{@code {categoryId, categoryName, remark?}} */
    @PostMapping("/category/update")
    public ApiResponse<Object> categoryUpdate(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.PUT, CATEGORY + "/update", body, "编辑报备分类");
    }

    /** 删除分类 / 场景；客户分支要走 detail/delete */
    @DeleteMapping("/category/{categoryId}")
    public ApiResponse<Object> categoryDelete(@PathVariable String categoryId) {
        return proxy(HttpMethod.DELETE, CATEGORY + "/delete/" + categoryId, null, "删除报备分类");
    }

    // ── 场景与客户分支 ──────────────────────────────────────────

    /** 某分类下的场景（level 1）+ 每个场景的客户分支明细 customerBranchList */
    @GetMapping("/scene/tree")
    public ApiResponse<Object> sceneTree(@RequestParam String categoryId) {
        return proxy(HttpMethod.GET, DETAIL + "/listSceneTreeByCategoryId?categoryId=" + categoryId,
                null, "查询场景与客户分支");
    }

    /**
     * 保存客户分支（全量数组，带 detailId 的走更新、没有的走新增）。
     * 每条至少要有 categoryId（**所属场景**的编号）+ branchName。
     */
    @PostMapping("/detail/save")
    public ApiResponse<Object> detailSave(@RequestBody List<Map<String, Object>> body) {
        return proxy(HttpMethod.POST, DETAIL + "/addOrUpdateList", body, "保存客户分支");
    }

    /** 启用客户分支（平台是 PATCH，这里对前端开成 POST） */
    @PostMapping("/detail/{detailId}/enable")
    public ApiResponse<Object> detailEnable(@PathVariable String detailId) {
        return proxy(HttpMethod.PATCH, DETAIL + "/enable/" + detailId, null, "启用客户分支");
    }

    /** 停用客户分支 */
    @PostMapping("/detail/{detailId}/disable")
    public ApiResponse<Object> detailDisable(@PathVariable String detailId) {
        return proxy(HttpMethod.PATCH, DETAIL + "/disable/" + detailId, null, "停用客户分支");
    }

    @DeleteMapping("/detail/{detailId}")
    public ApiResponse<Object> detailDelete(@PathVariable String detailId) {
        return proxy(HttpMethod.DELETE, DETAIL + "/delete/" + detailId, null, "删除客户分支");
    }

    // ── 辅助数据 ────────────────────────────────────────────────

    /**
     * 数据字典。报备配置要的是 {@code PROBLEM_REPORT_INPUT_TYPE}（录入类型），
     * 实测为 -1 文本说明 / 0 预约时间 / 1 补贴，平台随时可能加项，所以不写死在前端。
     */
    @PostMapping("/dict")
    public ApiResponse<Object> dict(@RequestBody Map<String, Object> body) {
        return proxy(HttpMethod.POST, OMS + "/getDictItemList", body, "查询数据字典");
    }

    /**
     * 供应商报备提交页看到的分类树（分类 → 场景 → detailList），
     * 平台按客户 + 服务类型算好适用范围，用来核对配置是否对某客户/服务类型生效。
     */
    @GetMapping("/app/categories")
    public ApiResponse<Object> appCategories(@RequestParam String companyId, @RequestParam int rescueType) {
        return proxy(HttpMethod.GET,
                DETAIL + "/listCategoryByCompanyIdForApp?companyId=" + companyId + "&rescueType=" + rescueType,
                null, "查询报备提交分类");
    }

    // ── 转发与错误处理（同 VehicleManageController）──────────────

    private ApiResponse<Object> proxy(HttpMethod method, String path, Object body, String action) {
        String url = baseUrl + path;
        return externalCaller.call(action + "失败", token -> handle(exchange(method, url, body, token), action));
    }

    private ResponseEntity<Object> exchange(HttpMethod method, String url, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        HttpEntity<Object> entity = body == null
                ? new HttpEntity<>(headers)
                : new HttpEntity<>(body, headers);
        RestTemplate client = method == HttpMethod.PATCH ? patchRestTemplate : restTemplate;
        return client.exchange(url, method, entity, Object.class);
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
            Map<String, Object> out = new LinkedHashMap<>(map);
            out.put("empty", isEmptyResult(retCode));
            return ApiResponse.ok(out);
        }
        String msg = String.valueOf(map.getOrDefault("retMsg", "未知错误"));
        log.warn("[report-cfg] {} 被外部平台拒绝 retCode={} retMsg={}", action, retCode, msg);
        return ApiResponse.fail(action + "失败: " + msg);
    }

    private boolean isEmptyResult(Object retCode) {
        return retCode != null && String.valueOf(retCode).trim().equals(String.valueOf(EMPTY_RESULT));
    }
}
