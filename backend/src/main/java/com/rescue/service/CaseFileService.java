package com.rescue.service;

import com.rescue.util.ExternalRetCode;
import com.rescue.controller.ExternalAuthController;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 案件现场照片上传。
 * 从 ExternalOrderController 抽出来，好让 TaskService 在技师流程跑完（jisComplete 成功）之后也能触发，
 * 而不只是由前端手动调。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CaseFileService {

    private static final int SAMPLE_IMAGE_RETRIES = 3;
    /** 订单上读不到救援项目时的兜底（平台上最常见的拖车） */
    private static final String FALLBACK_RESCUE_CATEGORY = "1";
    /** 外部平台对连续上传有限流，每张之间留出间隔 */
    private static final long UPLOAD_GAP_MS = 3000;

    private final RestTemplate restTemplate;
    private final ExternalAuthController externalAuthController;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    /** 容器内为 /app/photo（bind mount 到宿主机 ./photo），本地裸跑可用该配置改写 */
    @Value("${external.rescue.photo-dir:/app/photo}")
    private String photoDir;

    /** 上传是慢操作（每张 sleep 3s），别占用上报任务的调度线程 */
    private final ExecutorService uploadExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "case-photo-upload");
        t.setDaemon(true);
        return t;
    });

    @PreDestroy
    void shutdown() {
        uploadExecutor.shutdown();
    }

    /** 后台上传，调用方不阻塞；结果只记日志 */
    public void uploadRequiredPhotosAsync(String caseId, String workId, String token) {
        uploadExecutor.submit(() -> {
            try {
                log.info("[photo] 开始上传 caseId={} workId={}", caseId, workId);
                log.info("[photo] {} caseId={}", uploadRequiredPhotos(caseId, workId, token), caseId);
            } catch (Exception e) {
                log.error("[photo] 上传失败 caseId={}: {}", caseId, e.getMessage());
            }
        });
    }

    /**
     * 按外部平台的必传照片配置，从照片目录里随机挑图上传。
     * @return 形如「成功上传 7 / 7 张必传照片」的结果描述
     */
    @SuppressWarnings("unchecked")
    public String uploadRequiredPhotos(String caseId, String workId, String token) {
        if (caseId == null || caseId.isBlank()) {
            throw new IllegalArgumentException("caseId is required");
        }
        if (workId == null || workId.isBlank()) {
            throw new IllegalStateException("缺少外部任务号(workId)，无法上传照片");
        }

        String esbToken = (token == null || token.isBlank()) ? externalAuthController.getCachedToken() : token;
        if (esbToken == null || esbToken.isBlank()) {
            throw new IllegalStateException("获取外部认证 token 失败");
        }

        // 必传照片按救援项目而定：调度技师时报的 realRescueCategory 已经把订单的项目覆盖成
        // 实际调度的项目，所以直接读订单当前的值，搭电/换胎的单就不会按拖车那套传
        CaseInfo caseInfo = queryCaseInfo(caseId, esbToken);
        log.info("[photo] caseId={} 救援项目={} 取必传照片配置", caseId, caseInfo.rescueCategory());
        List<Map<String, Object>> imageConfigList = querySampleImageConfig(caseInfo.rescueCategory(), esbToken);
        if (imageConfigList.isEmpty()) {
            return "救援项目 " + caseInfo.rescueCategory() + " 没有配置必传照片，无需上传";
        }

        File[] photos = new File(photoDir).listFiles();
        if (photos == null || photos.length == 0) {
            throw new IllegalStateException("服务端没有找到可用的照片 (目录: " + photoDir + ")");
        }

        int successCount = 0;
        int totalRequired = 0;
        Random random = new Random();

        for (Map<String, Object> config : imageConfigList) {
            Object requiredFlag = config.get("requiredFlag");
            if (requiredFlag == null || !"1".equals(String.valueOf(requiredFlag))) continue;

            totalRequired++;
            String pictureType = String.valueOf(config.get("pictureType"));
            File photo = photos[random.nextInt(photos.length)];

            try {
                Thread.sleep(UPLOAD_GAP_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }

            try {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.MULTIPART_FORM_DATA);
                headers.set("esb-token", esbToken);

                MultiValueMap<String, Object> uploadBody = new LinkedMultiValueMap<>();
                uploadBody.add("imgFile", new FileSystemResource(photo));
                uploadBody.add("caseId", caseId);
                uploadBody.add("taskId", workId);
                uploadBody.add("caseFromOrgId", caseInfo.caseFromOrgId());
                uploadBody.add("fileType", pictureType);

                ResponseEntity<Map> resp = restTemplate.exchange(
                    baseUrl + "/api/oms/caseFile/uploadImage",
                    HttpMethod.POST, new HttpEntity<>(uploadBody, headers), Map.class);

                Map<String, Object> respBody = resp.getBody();
                if (respBody != null && isRetCodeSuccess(respBody.get("retCode"))) {
                    successCount++;
                } else {
                    log.warn("[photo] pictureType={} 上传被拒: {}", pictureType, respBody);
                }
            } catch (Exception e) {
                log.error("[photo] pictureType={} 上传异常: {}", pictureType, e.getMessage());
            }
        }

        if (totalRequired == 0) {
            return "救援项目 " + caseInfo.rescueCategory() + " 没有必传照片，无需上传";
        }
        return "成功上传 " + successCount + " / " + totalRequired + " 张必传照片";
    }

    /** 上传照片要用到的订单信息：归属机构 + 当前（即调度后的）救援项目 */
    private record CaseInfo(String caseFromOrgId, String rescueCategory) {}

    @SuppressWarnings({"unchecked", "rawtypes"})
    private CaseInfo queryCaseInfo(String caseId, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        try {
            ResponseEntity<Map> resp = restTemplate.exchange(
                baseUrl + "/api/order/queryOrderByCaseId/" + caseId,
                HttpMethod.GET, new HttpEntity<>(headers), Map.class);
            Map<String, Object> body = resp.getBody();
            if (body != null && isRetCodeSuccess(body.get("retCode"))) {
                Map<String, Object> detail = (Map<String, Object>) body.get("detail");
                if (detail != null) {
                    String orgId = String.valueOf(detail.get("caseFromOrgId"));
                    Object category = detail.get("rescueCategory");
                    if (!"null".equals(orgId)) {
                        return new CaseInfo(orgId, category == null
                                ? FALLBACK_RESCUE_CATEGORY
                                : String.valueOf(category));
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("查询订单信息获取 caseFromOrgId 失败: " + e.getMessage());
        }
        throw new IllegalStateException("无法获取 caseFromOrgId, 订单可能不存在或查询失败");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> querySampleImageConfig(String rescueCategory, String token) {
        String url = baseUrl + "/api/oms/getRescueSampleImage"
                + "?companyId=2200&rescueCategory=" + rescueCategory + "&rescueResult=36";
        HttpHeaders headers = new HttpHeaders();
        headers.set("esb-token", token);

        Exception last = null;
        for (int attempt = 1; attempt <= SAMPLE_IMAGE_RETRIES; attempt++) {
            try {
                ResponseEntity<Object> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), Object.class);
                Object body = resp.getBody();
                if (body instanceof Map<?, ?> map) {
                    Map<String, Object> respMap = (Map<String, Object>) map;
                    if (isRetCodeSuccess(respMap.get("retCode")) && respMap.get("list") instanceof List<?> list) {
                        return (List<Map<String, Object>>) list;
                    }
                }
                return new ArrayList<>();
            } catch (Exception e) {
                last = e;
                log.warn("[photo] getRescueSampleImage 第 {} 次失败，重试中", attempt);
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new IllegalStateException("获取需要上传的照片配置失败: " + (last == null ? "未知错误" : last.getMessage()));
    }

    private static boolean isRetCodeSuccess(Object retCode) {
        return ExternalRetCode.isSuccess(retCode);
    }
}
