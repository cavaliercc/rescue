package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.CaseFileService;
import com.rescue.util.ExternalRetCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 订单核算审核一条龙（语义对齐平台前端 v3.0，全程使用默认运营账号 {@code admin@1000}）：
 * <ol>
 *   <li>查核算信息（{@code POST /api/oms/commonCost/consoleCostInfo}）：无核算数据直接拒绝；</li>
 *   <li>查附件（{@code GET /api/oms/getCasePictures/v2/{caseId}}）：无有效照片时，执行阶段自动调用
 *       {@link CaseFileService#uploadRequiredPhotos} 从服务器图库补传必传照片；</li>
 *   <li>收入或支出核算状态不是「待审核（0）」时，调用 {@code POST /api/oms/recalculate/resetCostStatus}
 *       将收入与支出状态一并修改为 {@code 0}（待审核）；</li>
 *   <li>核算绑定该任务（{@code POST /api/oms/lockCase}，{@code lockMethod="0"} 审核；若已被他人绑定先
 *       {@code POST /api/oms/unlockCase}）；</li>
 *   <li>调用 {@code POST /api/oms/agentCost/agentCommit}（multipart/form-data）提交审核。</li>
 * </ol>
 */
@Slf4j
@Component
public class OrderAudit {

    /** 核算状态：0 = 待审核 */
    static final int STATUS_WAIT_AUDIT = 0;
    /** 核算绑定方式：0 = 审核，2 = 抽检 */
    static final String LOCK_METHOD_AUDIT = "0";
    /** 平台「未查询到满足条件的数据」 */
    private static final int RET_EMPTY = 4098;
    static final String DEFAULT_REMARK = "轨迹、操作、照片无异常";

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final ExternalAuthController auth;
    private final CaseFileService caseFileService;
    private final RestTemplate http;
    private final String baseUrl;

    @Autowired
    public OrderAudit(ExternalOrderController orders,
                      ExternalCaller caller,
                      ExternalAuthController auth,
                      CaseFileService caseFileService,
                      RestTemplate http,
                      @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.orders = orders;
        this.caller = caller;
        this.auth = auth;
        this.caseFileService = caseFileService;
        this.http = http;
        this.baseUrl = baseUrl;
    }

    public record Plan(String caseId, String statusName, String operatorLogin, String operatorAcctId,
                       Integer incomeStatus, String incomeStatusDesc, Object incomeTotalCost,
                       Integer expenseStatus, String expenseStatusDesc, Object expenseTotalCost,
                       int photoCount, boolean needUploadPhotos, String workId,
                       boolean needResetStatus, boolean needUnlock, boolean needBind, String boundToName,
                       int isSendRepair, String sendRepairCarDealer, String completedAddrCityCode,
                       String remark, ExternalAuthController.Account account, String accountNote) {

        public String title() {
            return "核算审核提交 " + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "，账号 " + operatorLogin + " / acctId=" + operatorAcctId + "）");
            if (accountNote != null) lines.add("· 账号：" + accountNote);
            lines.add("· 核算信息：已有数据（收入：" + statusText(incomeStatus, incomeStatusDesc)
                    + (incomeTotalCost == null ? "" : " " + incomeTotalCost + " 元")
                    + "；支出：" + statusText(expenseStatus, expenseStatusDesc)
                    + (expenseTotalCost == null ? "" : " " + expenseTotalCost + " 元") + "）");
            if (needUploadPhotos) {
                lines.add("· 附件检查：当前无有效照片 → 将先从服务器 photo/ 图库自动补传必传照片（任务 " + workId + "）");
            } else {
                lines.add("· 附件检查：已有 " + photoCount + " 张有效照片，无需补传");
            }
            if (needResetStatus) {
                lines.add("· 修改状态：将收入与支出核算状态均改为「待审核（0）」（resetCostStatus）");
            } else {
                lines.add("· 修改状态：收入与支出均已是「待审核（0）」，跳过");
            }
            if (needBind) {
                lines.add("· 核算绑定：" + (needUnlock ? "当前由「" + boundToName + "」绑定，先解绑再" : "")
                        + "绑定给 " + operatorLogin + "（lockMethod=0 审核）");
            } else {
                lines.add("· 核算绑定：已由当前账号绑定，跳过");
            }
            lines.add("· 提交审核：调用 oms/agentCost/agentCommit 提交（备注：「" + remark + "」）");
            return String.join("\n", lines);
        }

        private static String statusText(Integer code, String desc) {
            if (desc != null && !desc.isBlank()) return desc + (code == null ? "" : "(" + code + ")");
            return code == null ? "未知" : String.valueOf(code);
        }
    }

    // ── 预览（只读预检，不碰平台写接口） ───────────────────────────

    public Plan plan(String caseId, String remarkArg) {
        String id = requireCaseId(caseId);
        // 改状态 / 绑定 / 提交都要核算员角色：默认管理员账号，没有就换客服账号，都没有就拒
        PlatformAccounts.Pick pick = PlatformAccounts.pick(auth, PlatformAccounts.audit(),
                ExternalAuthController.Account.ADMIN, ExternalAuthController.Account.CS);
        String operatorLogin = pick.loginName();
        String acctId = PlatformAccounts.acctId(auth, pick.account());
        if (acctId == null || acctId.isBlank()) {
            throw new IllegalStateException("无法获取账号 " + operatorLogin + " 的 acctId（请确认自动登录可用）");
        }

        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(id), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + id);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));

        // 1. 查核算信息
        Map<String, Object> costDetail = queryCostDetail(id);
        if (costDetail == null || costDetail.isEmpty()) {
            throw new IllegalStateException("订单 " + id + " 暂无核算信息（consoleCostInfo 无数据），无法执行审核流程");
        }
        Integer incomeStatus = OrderSimulation.intOrNull(costDetail.get("incomeStatus"));
        Integer expenseStatus = OrderSimulation.intOrNull(costDetail.get("expenseStatus"));
        String incomeDesc = OrderSimulation.str(costDetail.get("incomeStatusDesc"));
        String expenseDesc = OrderSimulation.str(costDetail.get("expenseStatusDesc"));
        Object incomeTotal = costDetail.get("incomeTotalCost");
        Object expenseTotal = costDetail.get("expenseTotalCost");

        // 2. 查附件照片
        int photoCount = countValidPictures(id);
        boolean needUpload = photoCount == 0;
        String workId = null;
        if (needUpload) {
            workId = findWorkId(id);
            if (workId == null || workId.isBlank()) {
                throw new IllegalStateException("订单 " + id + " 附件为空，且查不到救援任务号（workId），无法自动补传照片");
            }
        }

        // 3. 判断是否需要改状态为待审核（收入=0 且 支出=0）
        boolean needReset = incomeStatus == null || incomeStatus != STATUS_WAIT_AUDIT
                || expenseStatus == null || expenseStatus != STATUS_WAIT_AUDIT;

        // 4. 判断是否需要核算绑定
        String boundAcctId = OrderSimulation.str(order.get("costAcctId"));
        if (boundAcctId.isBlank()) boundAcctId = OrderSimulation.str(costDetail.get("costAcctId"));
        String boundName = OrderSimulation.str(order.get("costRealName"));
        if (boundName.isBlank()) boundName = OrderSimulation.str(costDetail.get("costRealName"));
        boolean alreadyMine = !boundAcctId.isBlank() && boundAcctId.equals(acctId);
        boolean needBind = !alreadyMine;
        boolean needUnlock = !boundAcctId.isBlank() && !"0".equals(boundAcctId) && !alreadyMine;

        Integer sendRepairObj = OrderSimulation.intOrNull(costDetail.get("isSendRepair"));
        if (sendRepairObj == null) sendRepairObj = OrderSimulation.intOrNull(order.get("isSendRepair"));
        int isSendRepair = sendRepairObj != null && sendRepairObj == 1 ? 1 : 0;
        String dealer = OrderSimulation.str(costDetail.get("sendRepairCarDealer"));
        if (dealer.isBlank()) dealer = OrderSimulation.str(order.get("sendRepairCarDealer"));
        String completedCity = OrderSimulation.str(costDetail.get("completedAddrCityCode"));
        if (completedCity.isBlank()) completedCity = OrderSimulation.str(order.get("completedAddrCityCode"));

        String remark = (remarkArg == null || remarkArg.isBlank()) ? DEFAULT_REMARK : remarkArg.trim();
        return new Plan(id, statusName, operatorLogin, acctId,
                incomeStatus, incomeDesc, incomeTotal,
                expenseStatus, expenseDesc, expenseTotal,
                photoCount, needUpload, workId,
                needReset, needUnlock, needBind, boundName.isBlank() ? boundAcctId : boundName,
                isSendRepair, dealer, completedCity, remark, pick.account(), pick.note());
    }

    // ── 执行 ────────────────────────────────────────────────────

    public Map<String, Object> run(Plan plan) {
        List<String> done = new ArrayList<>();
        try {
            // 1. 附件为空时补传必传照片
            if (plan.needUploadPhotos()) {
                ApiResponse<String> up = PlatformAccounts.call(caller, plan.account(), "补传照片",
                        token -> ApiResponse.ok(caseFileService.uploadRequiredPhotos(plan.caseId(), plan.workId(), token)));
                if (up == null || up.getCode() != 200) {
                    throw new IllegalStateException("补传照片失败：" + (up == null ? "无响应" : up.getMsg()));
                }
                done.add("✓ 补传照片：" + up.getData());
            } else {
                done.add("· 附件已有 " + plan.photoCount() + " 张，跳过补传");
            }

            // 2. 收入与支出状态均改为待审核（0）
            if (plan.needResetStatus()) {
                Map<String, Object> resetBody = new LinkedHashMap<>();
                resetBody.put("caseId", List.of(plan.caseId()));
                resetBody.put("incomeStatus", STATUS_WAIT_AUDIT);
                resetBody.put("expenseStatus", STATUS_WAIT_AUDIT);
                resetBody.put("statusReason", -1);
                resetBody.put("remark", "AI助手审核流程修改为待审核");
                ApiResponse<Map<String, Object>> resetRes = PlatformAccounts.call(caller, plan.account(), "修改核算状态为待审核",
                        token -> postJson("/api/oms/recalculate/resetCostStatus", resetBody, token, "修改核算状态"));
                if (resetRes == null || resetRes.getCode() != 200) {
                    throw new IllegalStateException(resetRes == null ? "修改核算状态无响应" : resetRes.getMsg());
                }
                done.add("✓ 收入与支出状态已改为待审核（0）");
            } else {
                done.add("· 收入与支出已是待审核（0），跳过改状态");
            }

            // 3. 核算绑定（已被别人绑定时先解绑）
            if (plan.needUnlock()) {
                ApiResponse<Map<String, Object>> unlockRes = PlatformAccounts.call(caller, plan.account(), "核算解绑",
                        token -> postJson("/api/oms/unlockCase", Map.of("caseId", plan.caseId()), token, "核算解绑"));
                if (unlockRes == null || unlockRes.getCode() != 200) {
                    throw new IllegalStateException(unlockRes == null ? "核算解绑无响应" : unlockRes.getMsg());
                }
                done.add("✓ 已解绑原核算员（" + plan.boundToName() + "）");
            }
            if (plan.needBind()) {
                Map<String, Object> lockBody = new LinkedHashMap<>();
                lockBody.put("caseId", plan.caseId());
                lockBody.put("acctId", plan.operatorAcctId());
                lockBody.put("lockMethod", LOCK_METHOD_AUDIT);
                ApiResponse<Map<String, Object>> lockRes = PlatformAccounts.call(caller, plan.account(), "核算绑定",
                        token -> postJson("/api/oms/lockCase", lockBody, token, "核算绑定"));
                if (lockRes == null || lockRes.getCode() != 200) {
                    throw new IllegalStateException(lockRes == null ? "核算绑定无响应" : lockRes.getMsg());
                }
                done.add("✓ 已核算绑定给 " + plan.operatorLogin() + "（acctId=" + plan.operatorAcctId() + "）");
            } else {
                done.add("· 已由当前账号核算绑定，跳过");
            }

            // 4. 提交审核（multipart/form-data，与 v3.0 submit-ensure-modal.vue 一致）
            MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
            form.add("caseId", plan.caseId());
            form.add("attachmentDesc", plan.remark());
            form.add("isSendRepair", String.valueOf(plan.isSendRepair()));
            if (plan.isSendRepair() == 1) {
                form.add("sendRepairCarDealer", plan.sendRepairCarDealer());
                form.add("completedAddrCityCode", plan.completedAddrCityCode());
            }
            form.add("executeFlag", "");

            ApiResponse<Map<String, Object>> commitRes = PlatformAccounts.call(caller, plan.account(), "提交核算审核",
                    token -> postMultipart("/api/oms/agentCost/agentCommit", form, token, "提交审核"));
            if (commitRes == null || commitRes.getCode() != 200) {
                throw new IllegalStateException(commitRes == null ? "提交审核无响应" : commitRes.getMsg());
            }
            done.add("✓ 审核已提交（agentCommit）");
        } catch (RuntimeException e) {
            if (!done.isEmpty()) {
                throw new IllegalStateException(e.getMessage() + "（此前已完成：" + String.join("；", done) + "）");
            }
            throw e;
        }

        // 回查最新核算状态
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        try {
            Map<String, Object> after = queryCostDetail(plan.caseId());
            if (after != null) {
                String inDesc = OrderSimulation.str(after.get("incomeStatusDesc"));
                String exDesc = OrderSimulation.str(after.get("expenseStatusDesc"));
                if (!inDesc.isBlank()) out.put("incomeStatusDesc", inDesc);
                if (!exDesc.isBlank()) out.put("expenseStatusDesc", exDesc);
                if (!inDesc.isBlank() || !exDesc.isBlank()) {
                    done.add("当前核算状态：收入「" + inDesc + "」，支出「" + exDesc + "」");
                }
            }
        } catch (RuntimeException ignored) {
            // 回查失败不影响提交结果
        }
        out.put("done", done);
        log.info("[agent] 核算审核提交完成 caseId={} steps={}", plan.caseId(), done.size());
        return out;
    }

    // ── 平台只读查询与 HTTP 封装 ────────────────────────────────

    @SuppressWarnings("unchecked")
    Map<String, Object> queryCostDetail(String caseId) {
        ApiResponse<Map<String, Object>> res = caller.callAsAdmin("查询核算信息", token -> {
            HttpHeaders headers = jsonHeaders(token);
            ResponseEntity<Map> resp = http.exchange(baseUrl + "/api/oms/commonCost/consoleCostInfo",
                    HttpMethod.POST, new HttpEntity<>(Map.of("caseId", caseId), headers), Map.class);
            Map<?, ?> body = resp.getBody();
            if (body == null) return ApiResponse.fail("查询核算信息无响应");
            Object code = body.get("retCode");
            if (String.valueOf(RET_EMPTY).equals(String.valueOf(code))) {
                return ApiResponse.ok(Map.of());
            }
            if (!ExternalRetCode.isSuccess(code)) {
                return ApiResponse.fail("查询核算信息失败：[" + code + "] " + body.get("retMsg"));
            }
            Object detail = body.get("detail");
            if (detail instanceof Map<?, ?> m) return ApiResponse.ok((Map<String, Object>) m);
            return ApiResponse.ok(Map.of());
        });
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? "查询核算信息无响应" : res.getMsg());
        }
        return res.getData();
    }

    int countValidPictures(String caseId) {
        return pictures(caseId).valid();
    }

    /** 案件附件：有效照片张数 + 平台标了「-缺照片」的类型（必拍但还没传的） */
    record Pictures(int valid, List<String> missing) {
    }

    Pictures pictures(String caseId) {
        ApiResponse<Pictures> res = caller.callAsAdmin("查询案件附件", token -> {
            HttpHeaders headers = new HttpHeaders();
            headers.set("esb-token", token);
            ResponseEntity<Map> resp = http.exchange(baseUrl + "/api/oms/getCasePictures/v2/" + caseId,
                    HttpMethod.GET, new HttpEntity<>(headers), Map.class);
            Map<?, ?> body = resp.getBody();
            if (body == null) return ApiResponse.fail("查询案件附件无响应");
            Object code = body.get("retCode");
            if (String.valueOf(RET_EMPTY).equals(String.valueOf(code))) return ApiResponse.ok(new Pictures(0, List.of()));
            if (!ExternalRetCode.isSuccess(code)) {
                return ApiResponse.fail("查询案件附件失败：[" + code + "] " + body.get("retMsg"));
            }
            Object raw = body.get("list");
            if (!(raw instanceof List<?> list)) return ApiResponse.ok(new Pictures(0, List.of()));
            int count = 0;
            List<String> missing = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) continue;
                String desc = OrderSimulation.str(m.get("fileTypeDesc"));
                if (desc.contains("-缺照片")) {
                    missing.add(desc.replace("-缺照片", ""));
                    continue;
                }
                Integer recStatus = OrderSimulation.intOrNull(m.get("recStatus"));
                if (recStatus != null && recStatus == 0) continue;
                String url = OrderSimulation.str(m.get("fileUrl"));
                String fileId = OrderSimulation.str(m.get("fileId"));
                if (!url.isBlank() || !fileId.isBlank()) count++;
            }
            return ApiResponse.ok(new Pictures(count, missing));
        });
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? "查询案件附件无响应" : res.getMsg());
        }
        return res.getData() == null ? new Pictures(0, List.of()) : res.getData();
    }

    private String findWorkId(String caseId) {
        ApiResponse<Object> resp = orders.queryRescueTaskListByCaseId(caseId);
        if (resp == null || resp.getCode() != 200) return null;
        String fallback = null;
        for (Object item : RescueAgentTools.rowsOf(resp.getData())) {
            if (!(item instanceof Map<?, ?> t)) continue;
            String taskId = OrderSimulation.str(t.get("taskId"));
            if (taskId.isBlank()) continue;
            if (fallback == null) fallback = taskId;
            Integer st = OrderSimulation.intOrNull(t.get("taskStatus"));
            if (st == null || (st != 40 && st != 44)) return taskId;
        }
        return fallback;
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> postJson(String path, Object body, String token, String label) {
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.POST,
                new HttpEntity<>(body, jsonHeaders(token)), Map.class);
        return checkResp(resp.getBody(), label);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> postMultipart(String path, MultiValueMap<String, Object> body,
                                                           String token, String label) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
        return checkResp(resp.getBody(), label);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> checkResp(Map<?, ?> body, String label) {
        if (body == null) return ApiResponse.fail(label + "：外部接口无响应");
        if (!ExternalRetCode.isSuccess(body.get("retCode"))) {
            return ApiResponse.fail(label + "失败：[" + body.get("retCode") + "] " + body.get("retMsg"));
        }
        return ApiResponse.ok((Map<String, Object>) body);
    }

    private static HttpHeaders jsonHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        return headers;
    }

    private static String requireCaseId(String caseId) {
        String id = caseId == null ? "" : caseId.trim();
        if (!id.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + caseId);
        return id;
    }
}
