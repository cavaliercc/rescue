package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.dto.ApiResponse;
import com.rescue.service.AmapService;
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
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 坐席异常订单查询与响应（对齐平台前端 v3.0 {@code AbnormalOrderList.vue}、{@code RespondOrdersModal.vue}
 * 与 {@code CommonRespondOrdersModal.vue}）：
 * <ul>
 *   <li>始终使用坐席客服账号（{@link ExternalCaller#callAsCustomerService}，默认 {@code kefugm@1000}，含 {@code 100101} 权限）；</li>
 *   <li>查订单异常任务清单：{@code POST /api/cdms/customerService/queryAbnormalTaskList}；</li>
 *   <li>特殊通用异常（{@code abnormalType} 为 55 电话 / 60 大灾 / 61 代驾无代步车 / 66 搭电完成 / 67 代驾完成 / 68 预约到达）：
 *       调用 {@code POST /api/cdms/commonAbnormal/updateCommonAbnormalInfo}；</li>
 *   <li>普通异常（未派单 20、未调度 21、未到达 22、未完成 23、沟通 24、催单 14、事故无目的地 29 等）：
 *       先调 {@code POST /api/cdms/customerService/addResponse}，成功后再自动调用
 *       {@code POST /api/oms/caseDuty/addCaseDutyInfo} 补写值班记录（与前端 {@code doAddResponse} 一致）。</li>
 * </ul>
 */
@Slf4j
@Component
public class OrderRespond {

    /** 与 AbnormalOrderList.vue line 166-190 保持一致：走 CommonRespondOrdersModal 的特殊异常类型 */
    static final Set<Integer> COMMON_ABNORMAL_TYPES = Set.of(55, 60, 61, 66, 67, 68);
    /** 平台列表隐藏响应按钮的异常类型（AbnormalOrderList.vue line 59） */
    static final int UNRESPONDABLE_TYPE = 17;
    static final int ABNORMAL_URGE = 14;
    static final int ABNORMAL_NO_DEST = 29;
    static final int ABNORMAL_PHONE = 55;
    static final String DEFAULT_REMARK = "已联系核实，正常跟进处理";
    static final int MAX_PROCESS_DESC_LEN = 250;

    private final ExternalCaller caller;
    private final ExternalAuthController auth;
    private final OrderDuty duty;
    private final AmapService amap;
    private final RestTemplate http;
    private final String baseUrl;

    @Autowired
    public OrderRespond(ExternalCaller caller,
                        ExternalAuthController auth,
                        OrderDuty duty,
                        AmapService amap,
                        RestTemplate http,
                        @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.caller = caller;
        this.auth = auth;
        this.duty = duty;
        this.amap = amap;
        this.http = http;
        this.baseUrl = baseUrl;
    }

    public record AbnormalItem(String recordId,
                               int abnormalType,
                               String abnormalDesc,
                               String abnormalDetail,
                               String currentTime,
                               String dispatchUserName,
                               int handleResult,
                               String handleUserName,
                               String handleTime) {
        boolean pending() {
            return handleResult != 1 && abnormalType != UNRESPONDABLE_TYPE;
        }

        boolean isCommon() {
            return COMMON_ABNORMAL_TYPES.contains(abnormalType);
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            if (recordId != null && !recordId.isBlank()) m.put("recordId", recordId);
            m.put("abnormalType", abnormalType);
            m.put("abnormalDesc", abnormalDesc);
            if (abnormalDetail != null && !abnormalDetail.isBlank()) m.put("abnormalDetail", abnormalDetail);
            if (currentTime != null && !currentTime.isBlank()) m.put("currentTime", currentTime);
            if (dispatchUserName != null && !dispatchUserName.isBlank()) m.put("dispatchUserName", dispatchUserName);
            m.put("handleResult", handleResult);
            m.put("statusName", handleResult == 1 ? "已处理" : (abnormalType == UNRESPONDABLE_TYPE ? "不可响应" : "待响应"));
            if (handleUserName != null && !handleUserName.isBlank()) m.put("handleUserName", handleUserName);
            if (handleTime != null && !handleTime.isBlank()) m.put("handleTime", handleTime);
            return m;
        }
    }

    public record Params(String caseId,
                         Object abnormalType,
                         String recordId,
                         String remark,
                         Object remarkType,
                         Object secondRemarkType,
                         String processDesc,
                         Integer closeAbnormalMinutes,
                         String responseResults,
                         String destAddress,
                         boolean respondAll) {
    }

    public record Plan(String caseId,
                       String vehNo,
                       String csAccount,
                       List<AbnormalItem> targets,
                       String remark,
                       String processDesc,
                       int closeAbnormalMinutes,
                       String responseResults,
                       Integer remarkType,
                       String remarkTypeName,
                       String secondRemarkType,
                       String secondRemarkTypeName,
                       AmapService.Located destLocated,
                       ExternalAuthController.Account account,
                       String accountNote) {

        public String title() {
            if (targets.size() == 1) {
                return "异常响应 " + caseId + "（" + targets.get(0).abnormalDesc() + "）";
            }
            return "批量异常响应 " + caseId + "（" + targets.size() + " 条）";
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            StringBuilder head = new StringBuilder("订单 ").append(caseId);
            if (vehNo != null && !vehNo.isBlank()) head.append("  ").append(vehNo);
            lines.add(head.toString());
            lines.add("· 操作身份：" + (account == ExternalAuthController.Account.ADMIN ? "管理员账号" : "坐席客服")
                    + "（" + csAccount + "）");
            if (accountNote != null) lines.add("· 换账号：" + accountNote);
            String targetText = targets.stream().map(t -> {
                String s = t.abnormalDesc() + "（" + t.abnormalType() + "）";
                if (t.dispatchUserName() != null && !t.dispatchUserName().isBlank()) {
                    s += "〔分配：" + t.dispatchUserName() + "〕";
                }
                return s;
            }).collect(Collectors.joining("、"));
            lines.add("· 响应异常（" + targets.size() + " 条）：" + targetText);
            boolean hasNormal = targets.stream().anyMatch(t -> !t.isCommon());
            boolean hasPhone = targets.stream().anyMatch(t -> t.abnormalType() == ABNORMAL_PHONE);
            if (hasPhone) {
                lines.add("· 电话响应结果：" + responseResults);
            }
            if (hasNormal && remarkType != null) {
                String rt = remarkTypeName + "（" + remarkType + "）";
                if (secondRemarkType != null && !secondRemarkType.isBlank()) {
                    rt += " / 子类型：" + (secondRemarkTypeName != null && !secondRemarkTypeName.isBlank()
                            ? secondRemarkTypeName + "（" + secondRemarkType + "）" : secondRemarkType);
                }
                lines.add("· 联动值班记录类型：" + rt);
                if (closeAbnormalMinutes > 0) {
                    lines.add("· 关闭异常提醒：" + closeAbnormalMinutes + " 分钟");
                }
            }
            if (destLocated != null) {
                lines.add("· 补填拖车目的地：" + destLocated.address()
                        + "（" + destLocated.point().lon() + "," + destLocated.point().lat() + "）");
            }
            lines.add("· 响应描述：" + remark);
            if (processDesc != null && !processDesc.isBlank() && !processDesc.equals(remark)) {
                lines.add("· 处理说明：" + processDesc);
            }
            return String.join("\n", lines);
        }
    }

    // ── 只读：查订单异常任务清单 ───────────────────────────────────

    public Map<String, Object> listAbnormals(String caseId) {
        String id = requireCaseId(caseId);
        AbnormalQueryResult qr = queryAbnormalTasks(id);
        List<AbnormalItem> all = qr.items();
        long pendingCount = all.stream().filter(AbnormalItem::pending).count();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", id);
        if (!qr.vehNo().isBlank()) out.put("vehNo", qr.vehNo());
        out.put("total", all.size());
        out.put("pendingCount", pendingCount);
        out.put("records", all.stream().map(AbnormalItem::toMap).toList());
        return out;
    }

    // ── 预检 ───────────────────────────────────────────────────────

    public Plan plan(Params params) {
        String id = requireCaseId(params.caseId());
        AbnormalQueryResult qr = queryAbnormalTasks(id);
        List<AbnormalItem> pending = qr.items().stream().filter(AbnormalItem::pending).toList();
        if (pending.isEmpty()) {
            long handled = qr.items().stream().filter(i -> i.handleResult() == 1).count();
            throw new IllegalStateException("订单 " + id + " 当前没有待响应的异常记录"
                    + (handled > 0 ? "（已有 " + handled + " 条已处理异常）" : ""));
        }

        List<AbnormalItem> targets = selectTargets(pending, params.abnormalType(), params.recordId(), params.respondAll());

        String remark = params.remark() == null || params.remark().isBlank()
                ? DEFAULT_REMARK : params.remark().trim();
        if (remark.length() > OrderDuty.MAX_REMARK_LEN) {
            throw new IllegalArgumentException("响应描述不能超过 " + OrderDuty.MAX_REMARK_LEN + " 字");
        }

        String processDesc = params.processDesc() == null ? "" : params.processDesc().trim();
        if (processDesc.length() > MAX_PROCESS_DESC_LEN) {
            throw new IllegalArgumentException("处理说明不能超过 " + MAX_PROCESS_DESC_LEN + " 字");
        }

        int closeMin = params.closeAbnormalMinutes() == null ? 0 : Math.max(0, params.closeAbnormalMinutes());

        String phoneResult = "未接通".equals(params.responseResults() == null ? "" : params.responseResults().trim())
                ? "未接通" : "已接通";

        boolean hasNormal = targets.stream().anyMatch(t -> !t.isCommon());
        Integer remarkTypeCode = null;
        String remarkTypeName = null;
        String secondKey = null;
        String secondLabel = null;

        if (hasNormal) {
            List<OrderDuty.RemarkTypeOption> available = duty.queryRemarkTypes(id);
            if (available.isEmpty()) {
                throw new IllegalStateException("平台未返回订单 " + id + " 可用的值班记录类型，无法完成异常响应");
            }
            OrderDuty.RemarkTypeOption chosen = OrderDuty.resolveRemarkType(params.remarkType(), available);
            if (chosen.remarkType() == OrderDuty.REMARK_TYPE_SUBSIDY) {
                throw new IllegalArgumentException("异常响应暂不支持联动「补贴（3）」值班记录，请选「沟通（8）」等非补贴类型，补贴请单独用 add_duty_record");
            }
            remarkTypeCode = chosen.remarkType();
            remarkTypeName = chosen.remarkName();

            if (params.secondRemarkType() != null && !String.valueOf(params.secondRemarkType()).isBlank()) {
                String dictType = OrderDuty.SECOND_TYPE_DICTS.get(remarkTypeCode);
                if (dictType == null) {
                    throw new IllegalArgumentException("值班记录类型「" + remarkTypeName + "」不需要子类型");
                }
                List<OrderDuty.DictOption> subs = duty.queryDict(dictType);
                OrderDuty.DictOption matched = OrderDuty.resolveDictOption(
                        String.valueOf(params.secondRemarkType()).trim(), subs, "子类型");
                secondKey = matched.key();
                secondLabel = matched.label();
            }
        }

        AmapService.Located destLocated = null;
        boolean needDest = targets.stream().anyMatch(t -> t.abnormalType() == ABNORMAL_NO_DEST);
        if (needDest) {
            String rawDest = params.destAddress() == null ? "" : params.destAddress().trim();
            if (rawDest.isEmpty()) {
                throw new IllegalArgumentException("事故无目的地异常（29）响应时必须提供拖车目的地中文地址（destAddress）");
            }
            destLocated = amap.geocode(rawDest, qr.cityName());
        }

        // 响应要坐席 / 监管员，普通异常还要能写值班记录：默认客服账号，没有就换管理员账号
        PlatformAccounts.Pick pick = PlatformAccounts.pick(auth, PlatformAccounts.respond(hasNormal, qr.caseStatus()),
                ExternalAuthController.Account.CS, ExternalAuthController.Account.ADMIN);

        return new Plan(
                id,
                qr.vehNo(),
                pick.loginName(),
                targets,
                remark,
                processDesc,
                closeMin,
                phoneResult,
                remarkTypeCode,
                remarkTypeName,
                secondKey,
                secondLabel,
                destLocated,
                pick.account(),
                pick.note()
        );
    }

    // ── 执行 ───────────────────────────────────────────────────────

    public Map<String, Object> run(Plan plan) {
        String acctId = null;
        boolean hasNormal = plan.targets().stream().anyMatch(t -> !t.isCommon());
        if (hasNormal) {
            acctId = PlatformAccounts.acctId(auth, plan.account());
            if (acctId == null || acctId.isBlank()) {
                throw new IllegalStateException("获取账号（" + plan.csAccount() + "）的 acctId 失败，请检查账号登录配置");
            }
        }

        List<String> done = new ArrayList<>();
        for (AbnormalItem target : plan.targets()) {
            if (target.isCommon()) {
                runCommonAbnormal(target, plan);
                done.add("✓ 已响应「" + target.abnormalDesc() + "」（commonAbnormal）");
            } else {
                runNormalAbnormal(target, plan, acctId);
                done.add("✓ 已响应「" + target.abnormalDesc() + "」并写入「" + plan.remarkTypeName() + "」值班记录");
            }
        }

        log.info("[agent] 坐席异常响应完成 caseId={} count={}", plan.caseId(), plan.targets().size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("respondedCount", plan.targets().size());
        out.put("done", done);
        return out;
    }

    private void runCommonAbnormal(AbnormalItem target, Plan plan) {
        String handleRemark = target.abnormalType() == ABNORMAL_PHONE
                ? plan.responseResults() + plan.remark()
                : plan.remark();
        String procDesc = plan.processDesc().isBlank() ? plan.remark() : plan.processDesc();
        if (procDesc.length() > MAX_PROCESS_DESC_LEN) {
            procDesc = procDesc.substring(0, MAX_PROCESS_DESC_LEN);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("recordId", target.recordId());
        body.put("handleRemark", handleRemark);
        body.put("processDesc", procDesc);

        ApiResponse<Map<String, Object>> res = PlatformAccounts.call(caller, plan.account(), "响应特殊异常",
                token -> postJson("/api/cdms/commonAbnormal/updateCommonAbnormalInfo", body, token, "响应异常"));
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? "响应异常无响应" : res.getMsg());
        }
    }

    private void runNormalAbnormal(AbnormalItem target, Plan plan, String acctId) {
        Map<String, Object> pa = new LinkedHashMap<>();
        pa.put("acctId", acctId);
        pa.put("caseId", plan.caseId());
        pa.put("abnormalType", target.abnormalType());
        pa.put("remark", plan.remark());
        pa.put("processDesc", plan.processDesc());
        pa.put("closeAbnormalMinutes", plan.closeAbnormalMinutes());

        if (target.abnormalType() == ABNORMAL_NO_DEST && plan.destLocated() != null) {
            AmapService.Located loc = plan.destLocated();
            String ad = loc.adcode() == null ? "" : loc.adcode().trim();
            String provCode = ad.length() >= 2 ? ad.substring(0, 2) + "0000" : "";
            String cityCode = ad.length() >= 4 ? ad.substring(0, 4) + "00" : "";
            pa.put("destAddress", loc.address());
            pa.put("destLon", loc.point().lon());
            pa.put("destLat", loc.point().lat());
            pa.put("destProvinceCode", provCode);
            pa.put("destCityCode", cityCode);
            pa.put("destCountyCode", ad);
        }

        if (target.abnormalType() == ABNORMAL_URGE && target.recordId() != null && !target.recordId().isBlank()) {
            String reminderNo = queryReminderNo(target.recordId());
            if (reminderNo != null && !reminderNo.isBlank()) {
                pa.put("reminderNo", reminderNo);
            }
        }

        ApiResponse<Map<String, Object>> resp = PlatformAccounts.call(caller, plan.account(), "坐席异常响应",
                token -> postJson("/api/cdms/customerService/addResponse", pa, token, "异常响应"));
        if (resp == null || resp.getCode() != 200) {
            throw new IllegalStateException(resp == null ? "异常响应无响应" : resp.getMsg());
        }

        // 与 v3.0 RespondOrdersModal.vue doAddResponse() 一致：异常响应成功后紧接着补写值班记录
        MultiValueMap<String, Object> fd = new LinkedMultiValueMap<>();
        fd.add("caseId", plan.caseId());
        fd.add("remarkType", String.valueOf(plan.remarkType()));
        fd.add("remark", plan.remark());
        if (plan.secondRemarkType() != null && !plan.secondRemarkType().isBlank()) {
            fd.add("secondRemarkType", plan.secondRemarkType());
        }
        if (plan.remarkType() != null && plan.remarkType() == OrderDuty.REMARK_TYPE_COMMUNICATE) {
            fd.add("roleType", "0");
        }

        ApiResponse<Map<String, Object>> dutyRes = PlatformAccounts.call(caller, plan.account(), "异常响应写值班记录",
                token -> postMultipart("/api/oms/caseDuty/addCaseDutyInfo", fd, token, "写值班记录"));
        if (dutyRes == null || dutyRes.getCode() != 200) {
            throw new IllegalStateException("异常响应已提交，但写入值班记录失败："
                    + (dutyRes == null ? "无响应" : dutyRes.getMsg()));
        }
    }

    // ── 目标异常选择 ───────────────────────────────────────────────

    static List<AbnormalItem> selectTargets(List<AbnormalItem> pending, Object rawType,
                                            String recordId, boolean respondAll) {
        if (recordId != null && !recordId.isBlank()) {
            String rid = recordId.trim();
            List<AbnormalItem> hit = pending.stream().filter(i -> rid.equals(i.recordId())).toList();
            if (hit.isEmpty()) {
                throw new IllegalArgumentException("未找到待响应的异常记录 recordId=" + rid
                        + "；当前待响应：" + formatAbnormals(pending));
            }
            return hit;
        }
        if (rawType != null && !String.valueOf(rawType).isBlank()) {
            String q = String.valueOf(rawType).trim();
            Integer asInt = OrderSimulation.intOrNull(q);
            List<AbnormalItem> hit;
            if (asInt != null) {
                hit = pending.stream().filter(i -> i.abnormalType() == asInt).toList();
            } else {
                List<AbnormalItem> exact = pending.stream()
                        .filter(i -> i.abnormalDesc().equalsIgnoreCase(q)).toList();
                hit = !exact.isEmpty() ? exact : pending.stream()
                        .filter(i -> i.abnormalDesc().contains(q) || q.contains(i.abnormalDesc()))
                        .toList();
            }
            if (hit.isEmpty()) {
                throw new IllegalArgumentException("未找到待响应的「" + q + "」异常；当前待响应：" + formatAbnormals(pending));
            }
            if (hit.size() > 1 && !respondAll) {
                throw new IllegalArgumentException("「" + q + "」匹配到 " + hit.size()
                        + " 条待响应异常，请指定 recordId 或传 respondAll=true 全部响应：" + formatAbnormals(hit));
            }
            return hit;
        }
        if (pending.size() == 1 || respondAll) {
            return pending;
        }
        throw new IllegalArgumentException("该订单有 " + pending.size()
                + " 条待响应异常，请指定要响应哪一条（abnormalType 或 recordId），或说「全部响应」："
                + formatAbnormals(pending));
    }

    private static String formatAbnormals(List<AbnormalItem> list) {
        return list.stream()
                .map(i -> i.abnormalDesc() + "(" + i.abnormalType()
                        + (i.recordId() != null && !i.recordId().isBlank() ? ", recordId=" + i.recordId() : "") + ")")
                .collect(Collectors.joining("、"));
    }

    // ── 平台查询与 HTTP 封装 ───────────────────────────────────────

    /** caseStatus 取自 caseBaseInfo，取不到为 0（只用来判断监管员能不能写值班记录） */
    private record AbnormalQueryResult(List<AbnormalItem> items, String vehNo, String cityName, int caseStatus) {
    }

    private AbnormalQueryResult queryAbnormalTasks(String caseId) {
        ApiResponse<Map<String, Object>> res = caller.callAsCustomerService("查询异常任务列表",
                token -> postJson("/api/cdms/customerService/queryAbnormalTaskList",
                        Map.of("caseId", caseId), token, "查询异常任务列表"));
        if (res == null || res.getCode() != 200 || res.getData() == null) {
            throw new IllegalStateException(res == null ? "查询异常任务列表无响应" : res.getMsg());
        }
        Map<String, Object> data = res.getData();
        String vehNo = "";
        String cityName = "";
        int caseStatus = 0;
        if (data.get("caseBaseInfo") instanceof Map<?, ?> base) {
            vehNo = OrderSimulation.str(base.get("vehNo"));
            cityName = OrderSimulation.str(base.get("rescueCityName"));
            Integer st = OrderSimulation.intOrNull(base.get("caseStatus"));
            if (st != null) caseStatus = st;
        }

        List<AbnormalItem> items = new ArrayList<>();
        Object rawList = data.get("list");
        if (rawList instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) continue;
                Integer type = OrderSimulation.intOrNull(m.get("abnormalType"));
                if (type == null) continue;
                Integer handleResult = OrderSimulation.intOrNull(m.get("handleResult"));
                String desc = OrderSimulation.str(m.get("abnormalDesc"));
                if (desc.isBlank()) desc = "异常类型 " + type;
                items.add(new AbnormalItem(
                        OrderSimulation.str(m.get("recordId")),
                        type,
                        desc,
                        OrderSimulation.str(m.get("abnormalDetail")),
                        OrderSimulation.str(m.get("currentTime")),
                        OrderSimulation.str(m.get("dispatchUserName")),
                        handleResult == null ? 0 : handleResult,
                        OrderSimulation.str(m.get("handleUserName")),
                        OrderSimulation.str(m.get("handleTime"))
                ));
            }
        }
        return new AbnormalQueryResult(items, vehNo, cityName, caseStatus);
    }

    private String queryReminderNo(String recordId) {
        try {
            ApiResponse<Map<String, Object>> res = caller.callAsCustomerService("查询催单编号",
                    token -> getJson("/api/cdms/customerService/getReminderNo?recordId=" + recordId, token, "查询催单编号"));
            if (res == null || res.getCode() != 200 || res.getData() == null) return null;
            Object v = res.getData().get("reminderNo");
            if (v == null && res.getData().get("data") instanceof Map<?, ?> m) v = m.get("reminderNo");
            return v == null ? null : String.valueOf(v).trim();
        } catch (RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> postJson(String path, Object body, String token, String label) {
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.POST,
                new HttpEntity<>(body, jsonHeaders(token)), Map.class);
        return checkResp(resp.getBody(), label);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> getJson(String path, String token, String label) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.GET,
                new HttpEntity<>(headers), Map.class);
        return checkResp(resp.getBody(), label);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> postMultipart(String path, MultiValueMap<String, Object> body,
                                                           String token, String label) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.POST,
                new HttpEntity<>(body, headers), Map.class);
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
