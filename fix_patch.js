const fs = require('fs');
const path = '/root/.openclaw/workspace-coding/rescue/backend/src/main/java/com/rescue/controller/ExternalOrderController.java';
let content = fs.readFileSync(path, 'utf8');

const importToAdd = `import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
`;
content = content.replace('import java.util.Map;', 'import java.util.Map;\n' + importToAdd);

const endpointToAdd = `
    @PostMapping("/caseFile/autoUpload")
    public ApiResponse<Object> autoUpload(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "X-Esb-Token", required = false) String token) {
        String caseId = body.get("caseId");
        String taskId = body.get("taskId");
        
        if (caseId == null || taskId == null) {
            return ApiResponse.fail("caseId and taskId are required");
        }

        if (token == null || token.isBlank()) {
            token = externalAuthController.getCachedToken();
        }
        if (token == null || token.isBlank()) {
            return ApiResponse.fail("获取外部认证 token 失败");
        }

        // 1. Get caseFromOrgId
        String caseFromOrgId = null;
        try {
            String queryOrderUrl = baseUrl + "/api/order/queryOrderByCaseId/" + caseId;
            ResponseEntity<Map> resp = doQueryOrder(queryOrderUrl, token);
            Map<String, Object> respBody = resp.getBody();
            if (respBody != null && isRetCodeSuccess(respBody.get("retCode"))) {
                Map<String, Object> detail = (Map<String, Object>) respBody.get("detail");
                if (detail != null) {
                    caseFromOrgId = String.valueOf(detail.get("caseFromOrgId"));
                }
            }
            if (caseFromOrgId == null || "null".equals(caseFromOrgId)) {
                return ApiResponse.fail("无法获取 caseFromOrgId, 订单可能不存在或查询失败");
            }
        } catch (Exception e) {
            log.error("Auto upload - query order error: {}", e.getMessage());
            return ApiResponse.fail("查询订单信息获取 caseFromOrgId 失败: " + e.getMessage());
        }

        // 2. Get rescue sample image list
        List<Map<String, Object>> imageConfigList = new ArrayList<>();
        try {
            String sampleUrl = baseUrl + "/api/oms/getRescueSampleImage?companyId=2200&rescueCategory=1&rescueResult=36";
            ResponseEntity<Object> resp = doGetSampleImage(sampleUrl, token);
            Object respBody = resp.getBody();
            if (respBody instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> respMap = (Map<String, Object>) respBody;
                if (isRetCodeSuccess(respMap.get("retCode"))) {
                    Object listObj = respMap.get("list");
                    if (listObj instanceof List) {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> list = (List<Map<String, Object>>) listObj;
                        imageConfigList = list;
                    }
                }
            }
        } catch (Exception e) {
            log.error("Auto upload - get sample image error: {}", e.getMessage());
            return ApiResponse.fail("获取需要上传的照片配置失败: " + e.getMessage());
        }

        if (imageConfigList.isEmpty()) {
            return ApiResponse.fail("不需要上传照片，或者获取配置为空");
        }

        // 3. For each required image, select a random photo and upload
        File photoDir = new File("/app/photo");
        File[] photos = photoDir.listFiles();
        if (photos == null || photos.length == 0) {
            return ApiResponse.fail("服务端没有找到可用的照片 (目录: /app/photo)");
        }

        int successCount = 0;
        int totalRequired = 0;
        
        for (Map<String, Object> config : imageConfigList) {
            Object requiredFlag = config.get("requiredFlag");
            if (requiredFlag != null && String.valueOf(requiredFlag).equals("1")) {
                totalRequired++;
                String pictureType = String.valueOf(config.get("pictureType"));
                
                File randomPhoto = photos[new java.util.Random().nextInt(photos.length)];
                
                try {
                    String uploadUrl = baseUrl + "/api/oms/caseFile/uploadImage";
                    HttpHeaders headers = new HttpHeaders();
                    headers.setContentType(MediaType.MULTIPART_FORM_DATA);
                    headers.set("esb-token", token);
                    
                    org.springframework.util.MultiValueMap<String, Object> uploadBody = new org.springframework.util.LinkedMultiValueMap<>();
                    uploadBody.add("file", new FileSystemResource(randomPhoto));
                    uploadBody.add("caseId", caseId);
                    uploadBody.add("taskId", taskId);
                    uploadBody.add("caseFromOrgId", caseFromOrgId);
                    uploadBody.add("pictureType", pictureType);
                    
                    @SuppressWarnings("rawtypes")
                    ResponseEntity<Map> uploadResp = restTemplate.exchange(
                        uploadUrl, HttpMethod.POST, new HttpEntity<>(uploadBody, headers), Map.class);
                        
                    @SuppressWarnings("unchecked")
                    Map<String, Object> uploadRespBody = uploadResp.getBody();
                    if (uploadRespBody != null && isRetCodeSuccess(uploadRespBody.get("retCode"))) {
                        successCount++;
                    } else {
                        log.warn("Failed to upload photo for pictureType {}: {}", pictureType, uploadRespBody);
                    }
                } catch (Exception e) {
                    log.error("Exception uploading photo for pictureType {}: {}", pictureType, e.getMessage());
                }
            }
        }
        
        return ApiResponse.ok("成功上传 " + successCount + " / " + totalRequired + " 张必传照片");
    }
`;

content = content.replace('public class ExternalOrderController {', 'public class ExternalOrderController {' + endpointToAdd);
fs.writeFileSync(path, content);
