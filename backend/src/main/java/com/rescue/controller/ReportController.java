package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.entity.ReportCategory;
import com.rescue.entity.ReportRecord;
import com.rescue.entity.ReportScene;
import com.rescue.service.ProblemReportRecordService;
import com.rescue.service.ReportSceneService;
import com.rescue.service.ReportSimulationService;
import com.rescue.service.TaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 报备场景配置 + 模拟报备记录。
 * 配置是本系统自己的（两级类型 / 场景），客户名录来自平台 `/api/oms/company/list/vip`。
 */
@Slf4j
@RestController
@RequestMapping("/api/report")
@RequiredArgsConstructor
public class ReportController {

    private final ReportSceneService sceneService;
    private final ReportSimulationService simulationService;
    private final ProblemReportRecordService problemReportRecordService;
    private final TaskService taskService;
    private final RestTemplate restTemplate;
    private final ExternalAuthController externalAuthController;

    @Value("${external.rescue.base-url}")
    private String baseUrl;

    // ── 配置 ────────────────────────────────────────────────────

    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> config() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("categories", sceneService.listCategories());
        data.put("scenes", sceneService.listScenes());
        return ApiResponse.ok(data);
    }

    @PostMapping("/categories")
    public ApiResponse<ReportCategory> saveCategory(@RequestBody ReportCategory body) {
        return ApiResponse.ok(sceneService.saveCategory(body));
    }

    @DeleteMapping("/categories/{id}")
    public ApiResponse<Void> deleteCategory(@PathVariable Long id) {
        sceneService.deleteCategory(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/scenes")
    public ApiResponse<ReportScene> saveScene(@RequestBody ReportScene body) {
        return ApiResponse.ok(sceneService.saveScene(body));
    }

    @DeleteMapping("/scenes/{id}")
    public ApiResponse<Void> deleteScene(@PathVariable Long id) {
        sceneService.deleteScene(id);
        return ApiResponse.ok(null);
    }

    /** 按来源 / 服务类型试算会命中哪个场景（模拟前预览用） */
    @GetMapping("/scenes/match")
    public ApiResponse<ReportScene> match(
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Integer orgId,
            @RequestParam(required = false) Integer rescueType,
            @RequestParam(defaultValue = "false") boolean random) {
        return ApiResponse.ok(sceneService.match(categoryId, orgId, rescueType, random));
    }

    /** 清空后重灌《报备.xlsx》默认配置 */
    @PostMapping("/config/reset")
    public ApiResponse<Void> reset() {
        sceneService.resetToDefaults();
        return ApiResponse.ok(null);
    }

    /** 客户名录（救援来源），供「适用客户 / 排除客户」下拉 */
    @SuppressWarnings("unchecked")
    @GetMapping("/customers")
    public ApiResponse<List<Map<String, Object>>> customers() {
        String token = externalAuthController.getCachedToken();
        if (token == null || token.isBlank()) return ApiResponse.fail("获取外部认证 token 失败");
        HttpHeaders headers = new HttpHeaders();
        headers.set("esb-token", token);
        try {
            ResponseEntity<Map> resp = restTemplate.exchange(
                    baseUrl + "/api/oms/company/list/vip", HttpMethod.GET, new HttpEntity<>(headers), Map.class);
            Map<String, Object> body = resp.getBody();
            List<Map<String, Object>> out = new ArrayList<>();
            // 平台把名录放在 detail（不是 list）里；shortName 是「平安总部」这种简称，下拉里更好认
            Object list = body == null ? null : (body.get("detail") != null ? body.get("detail") : body.get("list"));
            if (list instanceof List<?> l) {
                for (Object o : l) {
                    if (!(o instanceof Map<?, ?> m)) continue;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("companyId", m.get("companyId"));
                    item.put("companyName", m.get("companyName"));
                    item.put("shortName", m.get("shortName"));
                    item.put("vipLevel", m.get("vipLevel"));
                    out.add(item);
                }
            }
            return ApiResponse.ok(out);
        } catch (Exception e) {
            log.warn("[report] 客户名录查询失败: {}", e.getMessage());
            return ApiResponse.fail("客户名录查询失败: " + e.getMessage());
        }
    }

    // ── 模拟 & 记录 ─────────────────────────────────────────────

    /** 手动模拟一次报备（不依赖任务） */
    @PostMapping("/simulate")
    public ApiResponse<ReportRecord> simulate(@RequestBody ReportSimulationService.SimulateRequest req) {
        if (req.getTriggerStage() == null) req.setTriggerStage("manual");
        if (req.getWorkId() == null || req.getWorkId().isBlank()) {
            req.setWorkId(taskService.getActiveWorkIdByCaseId(req.getCaseId()));
        }
        return ApiResponse.ok(simulationService.simulate(req));
    }

    /**
     * 不经本地场景、直接往平台提交一条问题报备：分类 / 场景名取自平台的
     * listCategoryByCompanyIdForApp 树，所以本地没有同名场景也能报。返回值是平台结果说明
     * （「已提交…」/「平台回成功但没查到新记录…」/「失败…」），不写 report_record。
     */
    @PostMapping("/platform-submit")
    public ApiResponse<String> platformSubmit(@RequestBody ProblemReportRecordService.Submission sub) {
        if (sub.getScenePath() == null || sub.getScenePath().isBlank()) {
            // 平台只有 分类 / 场景 两级，secondName 已不参与匹配
            sub.setScenePath(String.valueOf(sub.getFirstName()) + " / " + sub.getSceneName());
        }
        return ApiResponse.ok(problemReportRecordService.submit(sub));
    }

    @GetMapping("/records")
    public ApiResponse<Map<String, Object>> records(
            @RequestParam(required = false) String caseId,
            @RequestParam(required = false) String status,
            /** yes = 触发了报备客户（本地规则或平台任一边），no = 两边都没触发 */
            @RequestParam(required = false) String customer,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(simulationService.listRecords(caseId, status, customer, page, limit));
    }

    @GetMapping("/records/{id}")
    public ApiResponse<ReportRecord> record(@PathVariable Long id) {
        return ApiResponse.ok(simulationService.getRecord(id));
    }

    /** 客服处理完成 */
    @PostMapping("/records/{id}/handle")
    public ApiResponse<ReportRecord> handle(@PathVariable Long id) {
        return ApiResponse.ok(simulationService.markHandled(id));
    }

    @DeleteMapping("/records/{id}")
    public ApiResponse<Void> deleteRecord(@PathVariable Long id) {
        simulationService.deleteRecord(id);
        return ApiResponse.ok(null);
    }
}
