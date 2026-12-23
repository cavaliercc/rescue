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
    /** 空驶照（空驶位置）——技师放空/空驶结算才拍，正常完成流程不上传 */
    private static final int PIC_TYPE_KONGSHI = 207;

    private final RestTemplate restTemplate;
    private final ExternalAuthController externalAuthController;
    private final H5RescueApiService h5Api;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    /** 容器内为 /app/photo（bind mount 到宿主机 ./photo），本地裸跑可用该配置改写 */
    @Value("${external.rescue.photo-dir:/app/photo}")
    private String photoDir;

    /** App 上传的 fileInfo（机型），与技师 App 登录用的 clientName 一致 */
    @Value("${external.rescue.app-login.client-name:HONOR(KOZ-AL00)}")
    private String appClientName;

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
            throw new IllegalStateException(externalAuthController.operatorLoginFailure());
        }

        // 必传照片按救援项目而定：调度技师时报的 realRescueCategory 已经把订单的项目覆盖成
        // 实际调度的项目，所以直接读订单当前的值，搭电/换胎的单就不会按拖车那套传
        CaseInfo caseInfo = queryCaseInfo(caseId, esbToken);
        log.info("[photo] caseId={} 救援项目={} 取必传照片配置", caseId, caseInfo.rescueCategory());
        List<Map<String, Object>> imageConfigList = querySampleImageConfig(caseInfo, esbToken);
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

    // ── 救援过程中按步骤上传（技师 App 的拍照节奏）────────────────────────────

    /** 拍照时的位置，取任务当前的 GPS 点（高德 GCJ-02） */
    public record PhotoSpot(String lon, String lat) {}

    /**
     * 一次分步上传的参数。{@code h5Id} 非空 = H5 通道：必拍清单走 H5 自己的
     * getSampleImageAndCasePicture/{h5Id}（而非 App 的 getRescueSampleImage）。
     */
    public record StepUpload(String caseId, String workId, String token, String jisName,
                             int minStep, int maxStep, String stageLabel, String h5Id, String jisId) {
        /** App 通道（无 h5Id） */
        public StepUpload(String caseId, String workId, String token, String jisName,
                          int minStep, int maxStep, String stageLabel) {
            this(caseId, workId, token, jisName, minStep, maxStep, stageLabel, null, null);
        }

        boolean isH5() {
            return h5Id != null && !h5Id.isBlank();
        }

        /** 技师 App 通道：不是 H5、且带了技师 acctId（operId）——走 App 的 appUploadSingleImage */
        boolean isApp() {
            return !isH5() && jisId != null && !jisId.isBlank();
        }
    }

    /**
     * 后台上传 stepIdx 落在 [minStep, maxStep] 之间的必拍照片，走 H5 的
     * caseFile/uploadImageAndDrawWatermark（带经纬度 / 地址 / 拍摄时间，平台打水印）。
     * 技师 App 里：到达后拍第 2 步才能点「开始」，开始后逐步拍第 3…N 步才能点「救援完成」，
     * TaskService 用返回的 Future 卡住下一个技师动作。
     *
     * @param spot     每张照片上传前取一次当前位置
     * @param progress 进度说明回调（「到场照片 2/3」之类），给任务状态展示
     */
    public java.util.concurrent.Future<?> uploadStepPhotosAsync(StepUpload req,
                                                                 java.util.function.Supplier<PhotoSpot> spot,
                                                                 java.util.function.Consumer<String> progress) {
        return uploadExecutor.submit(() -> {
            try {
                String result = uploadStepPhotos(req, spot, progress);
                progress.accept(result);
                log.info("[photo] {} caseId={}", result, req.caseId());
            } catch (Exception e) {
                progress.accept(req.stageLabel() + "上传失败：" + e.getMessage());
                log.error("[photo] {}上传失败 caseId={}: {}", req.stageLabel(), req.caseId(), e.getMessage());
            }
        });
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private String uploadStepPhotos(StepUpload req, java.util.function.Supplier<PhotoSpot> spot,
                                    java.util.function.Consumer<String> progress) {
        String operatorToken = externalAuthController.getCachedToken();
        String queryToken = operatorToken != null && !operatorToken.isBlank() ? operatorToken : req.token();
        String uploadToken = req.token() != null && !req.token().isBlank() ? req.token() : operatorToken;
        if (uploadToken == null || uploadToken.isBlank()) {
            throw new IllegalStateException("没有可用的 token");
        }

        // 必拍清单与 caseFromOrgId：H5 通道用 H5 自己的接口（按 h5Id），App 通道用 getRescueSampleImage
        String caseFromOrgId;
        List<Map<String, Object>> config;
        if (req.isH5()) {
            config = h5Api.getSampleImageAndCasePicture(req.h5Id());
            Object org = h5Api.getOrderInfo(req.h5Id()).get("caseFromOrgId");
            caseFromOrgId = org == null ? "" : String.valueOf(org);
        } else {
            CaseInfo caseInfo = queryCaseInfo(req.caseId(), queryToken);
            config = querySampleImageConfig(caseInfo, queryToken);
            caseFromOrgId = caseInfo.caseFromOrgId();
        }
        List<Map<String, Object>> todo = new ArrayList<>();
        for (Map<String, Object> c : config) {
            if (!"1".equals(String.valueOf(c.get("requiredFlag")))) continue;
            // 空驶照（pictureType=207）是技师放空/空驶结算才拍的，正常完成不传——与 H5 页面一致
            if (PIC_TYPE_KONGSHI == toInt(c.get("pictureType"), -1)) continue;
            int step = toInt(c.get("stepIdx"), -1);
            if (step >= req.minStep() && step <= req.maxStep()) todo.add(c);
        }
        todo.sort((a, b) -> Integer.compare(toInt(a.get("stepIdx"), 0), toInt(b.get("stepIdx"), 0)));
        if (todo.isEmpty()) {
            return req.stageLabel() + "：这一步没有必拍照片";
        }

        File[] photos = new File(photoDir).listFiles(File::isFile);
        if (photos == null || photos.length == 0) {
            throw new IllegalStateException("服务端没有找到可用的照片 (目录: " + photoDir + ")");
        }

        Random random = new Random();
        int ok = 0;
        List<String> failed = new ArrayList<>();
        for (int i = 0; i < todo.size(); i++) {
            Map<String, Object> c = todo.get(i);
            String label = String.valueOf(c.get("pictureLabel"));
            progress.accept(req.stageLabel() + "上传中 " + (i + 1) + "/" + todo.size() + "：" + label);
            try {
                Thread.sleep(UPLOAD_GAP_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
            PhotoSpot at = toPhotoWgs84(spot.get(), random);
            File img = photos[random.nextInt(photos.length)];
            // 平台和水印按北京时间；容器是 UTC，直接 LocalDateTime.now() 会差 8 小时
            String fileTime = com.rescue.util.PlatformTime.now().format(FILE_TIME);
            String via = null;
            if (req.isApp()) {
                // 技师 App 通道：与真机一样走 appUploadSingleImage（平台标记为 App 拍照，而不是 didisosJisH5）
                try {
                    Map<String, Object> rb = uploadViaApp(req, c, caseFromOrgId, at, img, fileTime, uploadToken);
                    if (rb != null && isRetCodeSuccess(rb.get("retCode"))) {
                        via = "App";
                        requestAiRecognition(req.caseId(), c, rb, uploadToken);
                    } else {
                        log.warn("[photo] {}({}) App 上传被拒，改走 H5 上传 caseId={}: {}", label, c.get("pictureType"), req.caseId(), rb);
                    }
                } catch (Exception e) {
                    log.warn("[photo] {}({}) App 上传异常，改走 H5 上传 caseId={}: {}", label, c.get("pictureType"), req.caseId(), e.getMessage());
                }
            }
            if (via == null) {
                try {
                    Map<String, Object> rb = uploadViaH5(req, c, label, caseFromOrgId, at, img, fileTime, uploadToken, queryToken);
                    if (rb != null && isRetCodeSuccess(rb.get("retCode"))) {
                        via = "H5";
                    } else {
                        log.warn("[photo] {}({}) 上传被拒 caseId={}: {}", label, c.get("pictureType"), req.caseId(), rb);
                    }
                } catch (Exception e) {
                    log.error("[photo] {}({}) 上传异常 caseId={}: {}", label, c.get("pictureType"), req.caseId(), e.getMessage());
                }
            }
            if (via != null) {
                ok++;
                log.info("[photo] {} {}({}) 已上传({}) caseId={} @{},{}",
                        req.stageLabel(), label, c.get("pictureType"), via, req.caseId(), at.lon(), at.lat());
            } else {
                failed.add(label);
            }
        }
        String result = req.stageLabel() + " " + ok + "/" + todo.size() + " 张已传";
        return failed.isEmpty() ? result : result + "，失败：" + String.join("、", failed);
    }

    /** 照片不需要 AI 识图的类型：确认书（真机 App 传完确认书不调识图） */
    private static final int PIC_TYPE_CONFIRM = 3;

    /**
     * 技师 App 的单张上传 {@code POST oms/caseFile/appUploadSingleImage}（multipart），字段取自平台 OMS 接口文档，
     * 与 2026-12-04 真机 iOS 日志（2612042700008）的 14 个参数逐一对上：imgFile、caseFromOrgId、caseId、taskId、
     * fileLon、fileLat、gpsType、fileTime、fileInfo（机型）、fileType、operId（技师 acctId）、thirdImgType、
     * fileFromClient（端）、aiCheckPoints。App 请求不带 from-where 头。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Map<String, Object> uploadViaApp(StepUpload req, Map<String, Object> c, String caseFromOrgId,
                                             PhotoSpot at, File img, String fileTime, String token) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("imgFile", new FileSystemResource(img));
        body.add("caseFromOrgId", caseFromOrgId);
        body.add("caseId", req.caseId());
        body.add("taskId", req.workId());
        body.add("fileLon", at.lon());
        body.add("fileLat", at.lat());
        body.add("gpsType", GPS_TYPE);
        body.add("fileTime", fileTime);
        body.add("fileInfo", appClientName);
        body.add("fileType", String.valueOf(c.get("pictureType")));
        body.add("operId", req.jisId() == null ? "" : req.jisId());
        if (c.get("thirdImgType") != null) body.add("thirdImgType", String.valueOf(c.get("thirdImgType")));
        body.add("fileFromClient", APP_FILE_FROM_CLIENT);
        body.add("aiCheckPoints", "");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = restTemplate.exchange(baseUrl + "/api/oms/caseFile/appUploadSingleImage",
                HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
        log.info("[photo] appUploadSingleImage {} 返回 {}", c.get("pictureType"), resp.getBody());
        return resp.getBody();
    }

    /** 技师 H5 的上传（平台打水印）：H5 通道一直用它；App 通道上传失败时兜底 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Map<String, Object> uploadViaH5(StepUpload req, Map<String, Object> c, String label, String caseFromOrgId,
                                            PhotoSpot at, File img, String fileTime, String uploadToken, String queryToken) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("imgFile", new FileSystemResource(img));
        body.add("openId", "H5");
        body.add("caseId", req.caseId());
        body.add("taskId", req.workId());
        body.add("caseFromOrgId", caseFromOrgId);
        body.add("lon", at.lon());
        body.add("lat", at.lat());
        body.add("addr", queryAddress(at, queryToken));
        body.add("gpsType", GPS_TYPE);
        body.add("fileType", String.valueOf(c.get("pictureType")));
        body.add("fileTypeDesc", label);
        body.add("jisName", req.jisName() == null ? "" : req.jisName());
        body.add("jisPhone", "");
        body.add("fileTime", fileTime);
        if (c.get("thirdImgType") != null) body.add("thirdImgType", String.valueOf(c.get("thirdImgType")));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.set("esb-token", uploadToken);
        // 平台按来源端校验，缺这个头直接回「Missing request header 'from-where'」；值照抄技师 H5
        headers.set("from-where", "didisosJisH5");
        ResponseEntity<Map> resp = restTemplate.exchange(baseUrl + "/api/oms/caseFile/uploadImageAndDrawWatermark",
                HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
        return resp.getBody();
    }

    /**
     * 真机 App 每张照片传完都会立刻 {@code GET oms/aiImageRecognition/caseAiImgRecognition/{caseId}/{fileId}}
     * 触发 AI 识图（确认书除外）。fileId 从上传返回里找；找不到或识图失败只记日志，不影响上传结果。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void requestAiRecognition(String caseId, Map<String, Object> c, Map<String, Object> uploadResp, String token) {
        if (toInt(c.get("pictureType"), -1) == PIC_TYPE_CONFIRM) return;
        String fileId = findFileId(uploadResp);
        if (fileId == null) {
            log.warn("[photo] 上传返回里没找到 fileId，跳过 AI 识图 caseId={} pictureType={}: {}", caseId, c.get("pictureType"), uploadResp);
            return;
        }
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("esb-token", token);
            ResponseEntity<Map> resp = restTemplate.exchange(
                    baseUrl + "/api/oms/aiImageRecognition/caseAiImgRecognition/{caseId}/{fileId}",
                    HttpMethod.GET, new HttpEntity<>(headers), Map.class, caseId, fileId);
            log.info("[photo] AI 识图 caseId={} fileId={} 返回 {}", caseId, fileId, resp.getBody());
        } catch (Exception e) {
            log.warn("[photo] AI 识图失败 caseId={} fileId={}: {}", caseId, fileId, e.getMessage());
        }
    }

    /** 上传返回里的 fileId：顶层 fileId / recordId，或 detail（对象里的 fileId，或直接是字符串） */
    @SuppressWarnings("unchecked")
    static String findFileId(Map<String, Object> resp) {
        if (resp == null) return null;
        for (String k : List.of("fileId", "recordId")) {
            Object v = resp.get(k);
            if (v != null && !String.valueOf(v).isBlank()) return String.valueOf(v);
        }
        for (String k : List.of("detail", "data")) {
            Object d = resp.get(k);
            if (d instanceof Map<?, ?> m) {
                String inner = findFileId((Map<String, Object>) m);
                if (inner != null) return inner;
            } else if (d != null && String.valueOf(d).matches("\\d{10,}")) {
                return String.valueOf(d);
            }
        }
        return null;
    }

    /** App 上传时报的端（平台列表里显示为「Android(即拍即传)」之类）；模拟技师用的是安卓 App 登录 */
    private static final String APP_FILE_FROM_CLIENT = "Android";

    /** 照片坐标系：与技师 App 一致报手机 GPS 原始坐标（WGS-84） */
    private static final String GPS_TYPE = "wgs84";
    /** 拍照点随机漂移上限（米）：真机原地连拍坐标也会差 1~3 米 */
    private static final double PHOTO_JITTER_METERS = 3.0;
    private static final double METERS_PER_DEG_LAT = 111_320.0;

    /** 任务路线点是高德 GCJ-02，转成 WGS-84 并加一点漂移后作为拍照位置；坐标解析失败原样返回 */
    static PhotoSpot toPhotoWgs84(PhotoSpot gcj, Random random) {
        try {
            double[] w = com.rescue.util.CoordUtil.gcj02ToWgs84(Double.parseDouble(gcj.lon()), Double.parseDouble(gcj.lat()));
            double r = PHOTO_JITTER_METERS * Math.sqrt(random.nextDouble());
            double theta = random.nextDouble() * 2 * Math.PI;
            double lat = w[1] + r * Math.cos(theta) / METERS_PER_DEG_LAT;
            double lon = w[0] + r * Math.sin(theta) / (METERS_PER_DEG_LAT * Math.cos(Math.toRadians(w[1])));
            return new PhotoSpot(String.format("%.14f", lon), String.format("%.14f", lat));
        } catch (RuntimeException e) {
            log.warn("[photo] 坐标转换失败，按原值上传 {},{}: {}", gcj.lon(), gcj.lat(), e.getMessage());
            return gcj;
        }
    }

    private static final java.time.format.DateTimeFormatter FILE_TIME =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 水印上的地址，与 H5 一样用平台的逆地理接口；失败就留空，不影响上传 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private String queryAddress(PhotoSpot at, String token) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("esb-token", token);
            ResponseEntity<Map> resp = restTemplate.exchange(
                    baseUrl + "/api/oms/caseFile/getAddressByLonLat?lat={lat}&lon={lon}&gpsType={t}",
                    HttpMethod.GET, new HttpEntity<>(headers), Map.class, at.lat(), at.lon(), GPS_TYPE);
            Object addr = resp.getBody() == null ? null : resp.getBody().get("address");
            return addr == null ? "" : String.valueOf(addr);
        } catch (Exception e) {
            log.warn("[photo] 逆地理失败 {},{}: {}", at.lon(), at.lat(), e.getMessage());
            return "";
        }
    }

    private static int toInt(Object v, int def) {
        if (v == null) return def;
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    // ── 人保系订单：客服介入到达前的现场照 ───────────────────────────────────

    /** 现场照上传后，到达接口要带的同一组时间 / 地点 */
    public record LiveSpot(String lon, String lat, String addr, String fileTime) {}

    /**
     * 人保系订单（人保 caseFromFlag=30、飞马 5489 / 车友部落 1129 / 爱保 5478…）客服「调度介入」点到达前，
     * 平台要先有一张现场照，否则回「没有现场照片，不允许进行到达操作」（2026-12-03 用 2612032700006 实测）。
     * 照平台前端 v3.0 {@code intervene-modal.vue} 的 handlePiccArrive：{@code POST oms/caseFile/uploadLiveImage}（multipart，
     * fileType=13101 + 水印字段：拍照时间 / 技师姓名电话 / 区域 / 到达地点），地点取订单的救援地址与坐标。
     * 技师 App 通道不需要（同一类单胡伟实测四步一次过）。
     */
    @SuppressWarnings("unchecked")
    public LiveSpot uploadLiveImage(String caseId, String workId, String token) {
        return uploadLiveImage(caseId, workId, token, null);
    }

    /** {@code fileTime}：拍照时间（yyyy-MM-dd HH:mm:ss），提前到达时与到达时间一致；null = 现在 */
    @SuppressWarnings("unchecked")
    public LiveSpot uploadLiveImage(String caseId, String workId, String token, String fileTime) {
        Map<String, Object> d = orderDetail(caseId, token);
        String lon = str(d.get("rescueLon"));
        String lat = str(d.get("rescueLat"));
        String addr = str(d.get("rescueProvinceName")) + str(d.get("rescueCityName")) + str(d.get("rescueCountyName"))
                + str(d.get("rescueAddress"));
        String area = java.util.stream.Stream.of(d.get("rescueProvinceCode"), d.get("rescueCityCode"), d.get("rescueCountyCode"))
                .map(CaseFileService::str).filter(v -> !v.isEmpty()).collect(java.util.stream.Collectors.joining(","));
        if (fileTime == null || fileTime.isBlank()) {
            fileTime = com.rescue.util.PlatformTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        }
        String jisName = "";
        String jisPhone = "";
        for (Map<String, Object> t : rescueTasks(caseId, token)) {
            if (workId.equals(str(t.get("taskId")))) {
                jisName = str(t.get("dispatchJisName"));
                jisPhone = str(t.get("dispatchJisPhone"));
            }
        }
        File[] photos = new File(photoDir).listFiles(f -> f.isFile() && f.getName().toLowerCase().matches(".*\\.(jpg|jpeg)$"));
        if (photos == null || photos.length == 0) {
            throw new IllegalStateException("服务端没有找到可用的 jpg 照片 (目录: " + photoDir + ")");
        }
        File photo = photos[new Random().nextInt(photos.length)];

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.set("esb-token", token);
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("imgFile", new FileSystemResource(photo));
        body.add("fileType", "13101");
        body.add("caseId", caseId);
        body.add("caseFromOrgId", str(d.get("caseFromOrgId")));
        body.add("userType", str(d.get("userType")));
        body.add("taskId", workId);
        body.add("fileTime", fileTime);
        body.add("jisName", jisName);
        body.add("jisPhone", jisPhone);
        body.add("areaCodeArr", area);
        body.add("addr", addr);
        body.add("lon", lon);
        body.add("lat", lat);
        Map<String, Object> resp;
        try {
            resp = restTemplate.exchange(baseUrl + "/api/oms/caseFile/uploadLiveImage",
                    HttpMethod.POST, new HttpEntity<>(body, headers), Map.class).getBody();
        } catch (Exception e) {
            throw new IllegalStateException("现场照上传失败：" + e.getMessage());
        }
        if (resp == null || !isRetCodeSuccess(resp.get("retCode"))) {
            throw new IllegalStateException("现场照上传被拒：" + (resp == null ? "无响应" : resp.get("retMsg")));
        }
        log.info("[photo] caseId={} 人保系现场照已传（{}）", caseId, photo.getName());
        return new LiveSpot(lon, lat, addr, fileTime);
    }

    /** 订单详情（queryOrderByCaseId 的 detail）；查不到就抛 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Map<String, Object> orderDetail(String caseId, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        try {
            Map<String, Object> body = restTemplate.exchange(baseUrl + "/api/order/queryOrderByCaseId/" + caseId,
                    HttpMethod.GET, new HttpEntity<>(headers), Map.class).getBody();
            if (body != null && isRetCodeSuccess(body.get("retCode")) && body.get("detail") instanceof Map<?, ?> d) {
                return (Map<String, Object>) d;
            }
            throw new IllegalStateException(body == null ? "无响应" : String.valueOf(body.get("retMsg")));
        } catch (IllegalStateException e) {
            throw new IllegalStateException("查订单 " + caseId + " 失败：" + e.getMessage());
        } catch (Exception e) {
            throw new IllegalStateException("查订单 " + caseId + " 失败：" + e.getMessage());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<Map<String, Object>> rescueTasks(String caseId, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        try {
            Map<String, Object> body = restTemplate.exchange(baseUrl + "/api/rms/queryRescueTaskListByCaseId",
                    HttpMethod.POST, new HttpEntity<>(Map.of("caseId", caseId), headers), Map.class).getBody();
            Object detail = body == null ? null : body.get("detail");
            Object list = detail instanceof Map<?, ?> m ? m.get("list") : body == null ? null : body.get("list");
            if (detail instanceof List<?> l) list = l;
            return list instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
        } catch (Exception e) {
            log.warn("[photo] 查救援任务失败（现场照水印不带技师）: {}", e.getMessage());
            return List.of();
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    /**
     * 上传照片要用到的订单信息：归属机构 + 当前（即调度后的）救援项目 + 查必拍清单用的机构。
     * sampleCompanyId 与平台 v3 订单详情「补传照片」(fill-photo-modal) 一致：订单 rescueType=2 用 caseToOrgId，
     * 其余用客户 caseFromOrgId。之前写死 2200 只能拿到默认清单，像 1016 江苏人保拖车要 12 种、默认只有 8 种。
     */
    private record CaseInfo(String caseFromOrgId, String rescueCategory, String sampleCompanyId) {}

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
                    Object toOrgId = detail.get("caseToOrgId");
                    String sampleCompanyId = "2".equals(String.valueOf(detail.get("rescueType"))) && toOrgId != null
                            ? String.valueOf(toOrgId) : orgId;
                    if (!"null".equals(orgId)) {
                        return new CaseInfo(orgId, category == null
                                ? FALLBACK_RESCUE_CATEGORY
                                : String.valueOf(category), sampleCompanyId);
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("查询订单信息获取 caseFromOrgId 失败: " + e.getMessage());
        }
        throw new IllegalStateException("无法获取 caseFromOrgId, 订单可能不存在或查询失败");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> querySampleImageConfig(CaseInfo caseInfo, String token) {
        // rescueResult 实测不影响清单，沿用 36；没有专属配置的机构平台会回默认清单
        String url = baseUrl + "/api/oms/getRescueSampleImage"
                + "?companyId=" + caseInfo.sampleCompanyId()
                + "&rescueCategory=" + caseInfo.rescueCategory() + "&rescueResult=36";
        log.info("[photo] 必拍清单 companyId={} rescueCategory={}", caseInfo.sampleCompanyId(), caseInfo.rescueCategory());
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
