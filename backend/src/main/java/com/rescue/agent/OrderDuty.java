package com.rescue.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 坐席新增 / 查询值班记录（对齐平台前端 v3.0 {@code add-duty-modal.vue} 与 {@code flow-info.vue}）：
 * <ul>
 *   <li>始终使用坐席客服账号（{@link ExternalCaller#callAsCustomerService}，默认 {@code kefugm@1000}，含 {@code 100101} 权限）；</li>
 *   <li>查订单可用值班记录类型：{@code POST /api/oms/caseDuty/getRemarkType}；</li>
 *   <li>子类型字典（{@code remarkType} 为 1/12/13 时可选）：{@code POST /api/oms/getDictItemList}；</li>
 *   <li>补贴类型（{@code remarkType=3}）：自动查 {@code GET /api/oms/allowanceSubTypeList} 与区域议价限价表
 *       {@code POST /api/oms/regionalPriceLimit/queryRegionalPriceLimit}，组装 {@code allowanceDetail}；</li>
 *   <li>沟通类型（{@code remarkType=8}）：自动附带 {@code roleType=0}（平台坐席客服，{@code companyType=3}）；</li>
 *   <li>提交：{@code POST /api/oms/caseDuty/addCaseDutyInfo}（{@code multipart/form-data}）；</li>
 *   <li>查订单已有值班记录：{@code POST /api/oms/flow/orderFlow}（{@code flowTypeList=[3]}）。</li>
 * </ul>
 */
@Slf4j
@Component
public class OrderDuty {

    static final int REMARK_TYPE_SUBSIDY = 3;
    static final int REMARK_TYPE_COMMUNICATE = 8;
    static final int ALLOWANCE_HALF_MILEAGE = 2;
    static final int ALLOWANCE_ROAD_CONDITION = 21;
    static final int MAX_REMARK_LEN = 1000;

    /** 路况补贴按 2 元/公里计价的救援项目（与 add-duty-modal.vue line 705 完全一致） */
    static final Set<Integer> ROAD_SUBSIDY_TWO_YUAN_CATEGORIES = Set.of(1, 11, 13, 14, 22, 24, 26, 33, 4, 7);

    static final Map<Integer, String> SECOND_TYPE_DICTS = Map.of(
            1, "SECOND_REMARK_TYPE",
            12, "DUTY_REMARK_TYPE_MAN_AUDIT",
            13, "DUTY_REMARK_TYPE_VAS"
    );

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final ExternalAuthController auth;
    private final RestTemplate http;
    private final ObjectMapper mapper;
    private final String baseUrl;

    @Autowired
    public OrderDuty(ExternalOrderController orders,
                     ExternalCaller caller,
                     ExternalAuthController auth,
                     RestTemplate http,
                     ObjectMapper mapper,
                     @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.orders = orders;
        this.caller = caller;
        this.auth = auth;
        this.http = http;
        this.mapper = mapper;
        this.baseUrl = baseUrl;
    }

    public record RemarkTypeOption(int remarkType, String remarkName) {
    }

    public record DictOption(String key, String label) {
    }

    public record AllowanceInput(Object subType, Double cost, Double mileage) {
    }

    public record AllowanceEntry(int type, String label, Double cost, Double mileage) {
        Map<String, Object> toPayload() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type);
            if (mileage != null) m.put("mileage", trimNumber(mileage));
            m.put("cost", cost == null ? 0 : trimNumber(cost));
            return m;
        }
    }

    public record Params(String caseId,
                         Object remarkType,
                         String remark,
                         Object secondRemarkType,
                         Double estimatedMileage,
                         List<AllowanceInput> allowances) {
    }

    public record Plan(String caseId,
                       String vehNo,
                       String statusName,
                       String csAccount,
                       int remarkType,
                       String remarkTypeName,
                       String secondRemarkType,
                       String secondRemarkTypeName,
                       String remark,
                       List<AllowanceEntry> allowanceEntries,
                       Double allowanceTotalCost,
                       String priceLimitTip,
                       boolean exceedsPriceLimit,
                       ExternalAuthController.Account account,
                       String accountNote) {

        public String title() {
            return "新增值班记录 " + caseId + "（" + remarkTypeName + "）";
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            StringBuilder head = new StringBuilder("订单 ").append(caseId);
            if (statusName != null && !statusName.isBlank()) head.append("（").append(statusName).append("）");
            if (vehNo != null && !vehNo.isBlank()) head.append("  ").append(vehNo);
            lines.add(head.toString());
            lines.add("· 操作身份：" + (account == ExternalAuthController.Account.ADMIN ? "管理员账号" : "坐席客服")
                    + "（" + csAccount + "）");
            if (accountNote != null) lines.add("· 换账号：" + accountNote);
            String typeLine = "· 记录类型：" + remarkTypeName + "（" + remarkType + "）";
            if (secondRemarkType != null && !secondRemarkType.isBlank()) {
                typeLine += " / 子类型：" + (secondRemarkTypeName != null && !secondRemarkTypeName.isBlank()
                        ? secondRemarkTypeName + "（" + secondRemarkType + "）"
                        : secondRemarkType);
            }
            lines.add(typeLine);
            if (remarkType == REMARK_TYPE_COMMUNICATE) {
                lines.add("· 沟通角色：客服（roleType=0）");
            }
            if (allowanceEntries != null && !allowanceEntries.isEmpty()) {
                String detail = allowanceEntries.stream().map(e -> {
                    if (e.type() == ALLOWANCE_HALF_MILEAGE) {
                        return e.label() + "（预估里程 " + fmtNum(e.mileage()) + " 公里）";
                    }
                    if (e.type() == ALLOWANCE_ROAD_CONDITION) {
                        return e.label() + "（" + fmtNum(e.mileage()) + " 公里 = " + fmtNum(e.cost()) + " 元）";
                    }
                    return e.label() + " " + fmtNum(e.cost()) + " 元";
                }).collect(Collectors.joining("、"));
                lines.add("· 补贴明细：" + detail);
                lines.add("· 补贴总费用：" + fmtNum(allowanceTotalCost) + " 元");
                if (priceLimitTip != null && !priceLimitTip.isBlank()) {
                    lines.add((exceedsPriceLimit ? "· ⚠ 超出议价限价：" : "· 议价限价参考：") + priceLimitTip);
                }
            }
            lines.add("· 记录描述：" + remark);
            return String.join("\n", lines);
        }
    }

    // ── 只读：查订单的值班记录与可用类型 ────────────────────────────

    public Map<String, Object> listDutyInfo(String caseId) {
        String id = requireCaseId(caseId);
        List<RemarkTypeOption> types = queryRemarkTypes(id);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", id);
        out.put("availableTypes", types.stream().map(t -> Map.of(
                "remarkType", t.remarkType(),
                "remarkName", t.remarkName()
        )).toList());

        try {
            List<Map<String, Object>> records = queryDutyRecords(id);
            out.put("count", records.size());
            out.put("records", records);
        } catch (RuntimeException e) {
            out.put("recordsError", e.getMessage());
        }
        return out;
    }

    // ── 预检 ───────────────────────────────────────────────────────

    public Plan plan(Params params) {
        String id = requireCaseId(params.caseId());
        Map<String, Object> order = queryOrderOrThrow(id);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        String vehNo = OrderSimulation.str(order.get("vehNo"));

        List<RemarkTypeOption> available = queryRemarkTypes(id);
        if (available.isEmpty()) {
            throw new IllegalStateException("平台未返回订单 " + id + " 可用的值班记录类型，可能当前坐席账号无操作权限");
        }

        RemarkTypeOption chosenType = resolveRemarkType(params.remarkType(), available);

        // 写值班记录要坐席 / 核算员（或订单完成后的监管员）：默认客服账号，没有就换管理员账号
        PlatformAccounts.Pick pick = PlatformAccounts.pick(auth, PlatformAccounts.duty(OrderSimulation.statusOf(order)),
                ExternalAuthController.Account.CS, ExternalAuthController.Account.ADMIN);

        String secondKey = null;
        String secondLabel = null;
        if (params.secondRemarkType() != null && !String.valueOf(params.secondRemarkType()).isBlank()) {
            String dictType = SECOND_TYPE_DICTS.get(chosenType.remarkType());
            if (dictType == null) {
                throw new IllegalArgumentException("值班记录类型「" + chosenType.remarkName() + "（"
                        + chosenType.remarkType() + "）」不需要子类型");
            }
            List<DictOption> subOptions = queryDict(dictType);
            DictOption matchedSub = resolveDictOption(String.valueOf(params.secondRemarkType()).trim(), subOptions, "子类型");
            secondKey = matchedSub.key();
            secondLabel = matchedSub.label();
        }

        List<AllowanceEntry> allowanceEntries = List.of();
        Double allowanceTotalCost = null;
        String priceLimitTip = null;
        boolean exceedsPriceLimit = false;

        if (chosenType.remarkType() == REMARK_TYPE_SUBSIDY) {
            SubsidyResolved subsidy = resolveSubsidy(params, order);
            allowanceEntries = subsidy.entries();
            allowanceTotalCost = subsidy.totalCost();
            priceLimitTip = subsidy.priceLimitTip();
            exceedsPriceLimit = subsidy.exceedsPriceLimit();
        }

        String remark = params.remark() == null ? "" : params.remark().trim();
        if (remark.isEmpty()) {
            if (chosenType.remarkType() == REMARK_TYPE_SUBSIDY && allowanceTotalCost != null && allowanceTotalCost > 0) {
                remark = "补贴" + fmtNum(allowanceTotalCost) + "元";
            } else {
                throw new IllegalArgumentException("请提供值班记录描述内容（remark）");
            }
        }
        if (remark.length() > MAX_REMARK_LEN) {
            throw new IllegalArgumentException("值班记录描述不能超过 " + MAX_REMARK_LEN + " 字（当前 " + remark.length() + " 字）");
        }

        return new Plan(
                id,
                vehNo,
                statusName,
                pick.loginName(),
                chosenType.remarkType(),
                chosenType.remarkName(),
                secondKey,
                secondLabel,
                remark,
                allowanceEntries,
                allowanceTotalCost,
                priceLimitTip,
                exceedsPriceLimit,
                pick.account(),
                pick.note()
        );
    }

    // ── 执行 ───────────────────────────────────────────────────────

    public Map<String, Object> run(Plan plan) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("caseId", plan.caseId());
        form.add("remarkType", String.valueOf(plan.remarkType()));
        form.add("remark", plan.remark());

        if (plan.secondRemarkType() != null && !plan.secondRemarkType().isBlank()) {
            form.add("secondRemarkType", plan.secondRemarkType());
        }
        if (plan.remarkType() == REMARK_TYPE_COMMUNICATE) {
            // 平台坐席（companyType=3）对应 roleType=0
            form.add("roleType", "0");
        }
        if (plan.allowanceEntries() != null && !plan.allowanceEntries().isEmpty()) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("caseId", plan.caseId());
            detail.put("list", plan.allowanceEntries().stream().map(AllowanceEntry::toPayload).toList());
            detail.put("totalCost", plan.allowanceTotalCost() == null ? 0 : trimNumber(plan.allowanceTotalCost()));
            try {
                form.add("allowanceDetail", mapper.writeValueAsString(detail));
            } catch (Exception e) {
                throw new IllegalStateException("序列化补贴明细失败：" + e.getMessage());
            }
        }

        ApiResponse<Map<String, Object>> res = PlatformAccounts.call(caller, plan.account(), "新增值班记录",
                token -> postMultipart("/api/oms/caseDuty/addCaseDutyInfo", form, token, "新增值班记录"));
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? "新增值班记录无响应" : res.getMsg());
        }

        log.info("[agent] 坐席新增值班记录成功 caseId={} remarkType={}({})",
                plan.caseId(), plan.remarkType(), plan.remarkTypeName());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("remarkType", plan.remarkType());
        out.put("remarkTypeName", plan.remarkTypeName());
        if (plan.secondRemarkType() != null) {
            out.put("secondRemarkType", plan.secondRemarkType());
            out.put("secondRemarkTypeName", plan.secondRemarkTypeName());
        }
        if (plan.allowanceTotalCost() != null) {
            out.put("allowanceTotalCost", trimNumber(plan.allowanceTotalCost()));
        }
        out.put("remark", plan.remark());
        out.put("done", "✓ " + plan.csAccount() + " 已新增「" + plan.remarkTypeName() + "」值班记录：" + plan.remark());
        return out;
    }

    // ── 补贴校验与计算 ─────────────────────────────────────────────

    private record SubsidyResolved(List<AllowanceEntry> entries, double totalCost,
                                   String priceLimitTip, boolean exceedsPriceLimit) {
    }

    private SubsidyResolved resolveSubsidy(Params params, Map<String, Object> order) {
        List<AllowanceInput> inputs = params.allowances();
        if (inputs == null || inputs.isEmpty()) {
            throw new IllegalArgumentException("类型为「补贴（3）」时，必须指定至少一项补贴子类型及金额/公里数");
        }
        List<DictOption> subTypes = queryAllowanceSubTypes();
        if (subTypes.isEmpty()) {
            throw new IllegalStateException("平台未返回补贴子类型列表，无法新增补贴值班记录");
        }

        Integer rescueCategory = OrderSimulation.intOrNull(order.get("rescueCategory"));
        boolean basePriceTwo = rescueCategory != null && ROAD_SUBSIDY_TWO_YUAN_CATEGORIES.contains(rescueCategory);

        List<AllowanceEntry> entries = new ArrayList<>();
        double totalCost = 0;
        for (AllowanceInput in : inputs) {
            if (in == null || in.subType() == null || String.valueOf(in.subType()).isBlank()) {
                throw new IllegalArgumentException("补贴子类型不能为空");
            }
            DictOption opt = resolveDictOption(String.valueOf(in.subType()).trim(), subTypes, "补贴子类型");
            int typeCode = Integer.parseInt(opt.key());
            if (typeCode == ALLOWANCE_HALF_MILEAGE) {
                Double est = in.mileage() != null ? in.mileage() : params.estimatedMileage();
                if (est == null || est <= 0) {
                    throw new IllegalArgumentException("补贴子类型「" + opt.label() + "」需先填写大于 0 的预估里程（estimatedMileage）");
                }
                entries.add(new AllowanceEntry(typeCode, opt.label(), 0.0, est));
            } else if (typeCode == ALLOWANCE_ROAD_CONDITION) {
                Double km = in.mileage() != null ? in.mileage() : in.cost();
                if (km == null || km <= 0) {
                    throw new IllegalArgumentException("补贴子类型「" + opt.label() + "」需填写大于 0 的公里数");
                }
                double cost = basePriceTwo ? km * 2 : km * 1;
                totalCost += cost;
                entries.add(new AllowanceEntry(typeCode, opt.label(), cost, km));
            } else {
                Double cost = in.cost();
                if (cost == null || cost <= 0) {
                    throw new IllegalArgumentException("补贴子类型「" + opt.label() + "」需填写大于 0 的金额（元）");
                }
                if (cost > 10000) {
                    throw new IllegalArgumentException("补贴子类型「" + opt.label() + "」金额不能超过 10000 元");
                }
                totalCost += cost;
                entries.add(new AllowanceEntry(typeCode, opt.label(), cost, null));
            }
        }

        boolean onlyHalfMileage = entries.size() == 1 && entries.get(0).type() == ALLOWANCE_HALF_MILEAGE;
        if (totalCost <= 0 && !onlyHalfMileage) {
            throw new IllegalArgumentException("补贴总费用必须大于 0");
        }

        String priceLimitTip = null;
        boolean exceeds = false;
        Double estMileage = params.estimatedMileage();
        if (estMileage != null && estMileage > 0) {
            PriceLimitInfo limit = queryPriceLimit(order, estMileage);
            if (limit != null) {
                priceLimitTip = limit.tip();
                if (limit.maxAmount() != null && totalCost > limit.maxAmount()) {
                    exceeds = true;
                }
            }
        }

        return new SubsidyResolved(entries, totalCost, priceLimitTip, exceeds);
    }

    private record PriceLimitInfo(String tip, Double maxAmount) {
    }

    private PriceLimitInfo queryPriceLimit(Map<String, Object> order, double estimatedMileage) {
        String prov = OrderSimulation.str(order.get("rescueProvinceCode"));
        String city = OrderSimulation.str(order.get("rescueCityCode"));
        String county = OrderSimulation.str(order.get("rescueCountyCode"));
        Integer cat = OrderSimulation.intOrNull(order.get("rescueCategory"));
        if (prov.isBlank() || city.isBlank() || cat == null) return null;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("provinceCode", prov);
        body.put("cityCode", city);
        body.put("countyCode", county);
        body.put("rescueCategory", cat);

        ApiResponse<Map<String, Object>> res = caller.callAsCustomerService("查询区域议价限价",
                token -> postJson("/api/oms/regionalPriceLimit/queryRegionalPriceLimit", body, token, "查议价限价"));
        if (res == null || res.getCode() != 200 || res.getData() == null) return null;
        Object rawDetail = res.getData().get("detail");
        if (!(rawDetail instanceof Map<?, ?> detail) || detail.get("createAcctId") == null) return null;

        String key;
        String rangeLabel;
        if (estimatedMileage <= 20) {
            key = "km20Price";
            rangeLabel = "结算里程 <= 20公里";
        } else if (estimatedMileage <= 30) {
            key = "km30Price";
            rangeLabel = "20公里 < 结算里程 <= 30公里";
        } else if (estimatedMileage <= 40) {
            key = "km40Price";
            rangeLabel = "30公里 < 结算里程 <= 40公里";
        } else if (estimatedMileage <= 50) {
            key = "km50Price";
            rangeLabel = "40公里 < 结算里程 <= 50公里";
        } else {
            key = "km51Price";
            rangeLabel = "结算里程 > 50公里";
        }

        Object rawVal = detail.get(key);
        if (rawVal == null) return null;
        Double num = doubleOrNull(rawVal);
        if (num == null) return null;
        if (num < 0) {
            return new PriceLimitInfo(rangeLabel + "：不议价", null);
        }
        return new PriceLimitInfo(rangeLabel + "：" + fmtNum(num) + "元", num);
    }

    // ── 选项匹配 ───────────────────────────────────────────────────

    static RemarkTypeOption resolveRemarkType(Object raw, List<RemarkTypeOption> available) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            for (RemarkTypeOption opt : available) {
                if (opt.remarkType() == REMARK_TYPE_COMMUNICATE) return opt;
            }
            for (RemarkTypeOption opt : available) {
                if ("沟通".equals(opt.remarkName()) || "备注".equals(opt.remarkName())) return opt;
            }
            throw new IllegalArgumentException("请指定值班记录类型，该订单可选：" + formatTypes(available));
        }
        String q = String.valueOf(raw).trim();
        Integer asInt = OrderSimulation.intOrNull(q);
        if (asInt != null) {
            for (RemarkTypeOption opt : available) {
                if (opt.remarkType() == asInt) return opt;
            }
            throw new IllegalArgumentException("该订单不支持值班记录类型「" + q + "」，可选：" + formatTypes(available));
        }
        for (RemarkTypeOption opt : available) {
            if (opt.remarkName().equalsIgnoreCase(q)) return opt;
        }
        List<RemarkTypeOption> partial = available.stream()
                .filter(o -> o.remarkName().contains(q) || q.contains(o.remarkName()))
                .toList();
        if (partial.size() == 1) return partial.get(0);
        if (partial.size() > 1) {
            throw new IllegalArgumentException("值班记录类型「" + q + "」匹配到多个选项，请说具体一点：" + formatTypes(partial));
        }
        throw new IllegalArgumentException("未找到值班记录类型「" + q + "」，该订单可选：" + formatTypes(available));
    }

    static DictOption resolveDictOption(String q, List<DictOption> options, String fieldLabel) {
        if (options.isEmpty()) {
            throw new IllegalArgumentException("平台未返回可用的" + fieldLabel + "选项");
        }
        for (DictOption opt : options) {
            if (opt.key().equalsIgnoreCase(q) || opt.label().equalsIgnoreCase(q)) return opt;
        }
        List<DictOption> partial = options.stream()
                .filter(o -> o.label().contains(q) || q.contains(o.label()))
                .toList();
        if (partial.size() == 1) return partial.get(0);
        if (partial.size() > 1) {
            throw new IllegalArgumentException(fieldLabel + "「" + q + "」匹配到多个选项，请说具体一点：" + formatDict(partial));
        }
        throw new IllegalArgumentException("未找到" + fieldLabel + "「" + q + "」，可选：" + formatDict(options));
    }

    private static String formatTypes(List<RemarkTypeOption> list) {
        return list.stream().map(t -> t.remarkName() + "(" + t.remarkType() + ")").collect(Collectors.joining("、"));
    }

    private static String formatDict(List<DictOption> list) {
        return list.stream().map(d -> d.label() + "(" + d.key() + ")").collect(Collectors.joining("、"));
    }

    // ── 平台只读查询与 HTTP 封装 ───────────────────────────────────

    private Map<String, Object> queryOrderOrThrow(String caseId) {
        ApiResponse<Map<String, Object>> resp = orders.queryOrder(caseId);
        if (resp == null || resp.getCode() != 200) {
            throw new IllegalStateException(resp == null ? "查询订单无响应" : resp.getMsg());
        }
        Map<String, Object> data = resp.getData();
        if (data == null || data.isEmpty()) {
            throw new IllegalArgumentException("平台查不到订单 " + caseId);
        }
        return data;
    }

    List<RemarkTypeOption> queryRemarkTypes(String caseId) {
        ApiResponse<Map<String, Object>> res = caller.callAsCustomerService("获取值班记录类型",
                token -> postJson("/api/oms/caseDuty/getRemarkType", Map.of("caseId", caseId), token, "获取值班记录类型"));
        if (res == null || res.getCode() != 200 || res.getData() == null) {
            throw new IllegalStateException(res == null ? "获取值班记录类型无响应" : res.getMsg());
        }
        List<RemarkTypeOption> out = new ArrayList<>();
        Object rawList = res.getData().get("list");
        if (rawList instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) continue;
                Integer code = OrderSimulation.intOrNull(m.get("remarkType"));
                String name = OrderSimulation.str(m.get("remarkName"));
                if (code != null && !name.isBlank()) {
                    out.add(new RemarkTypeOption(code, name));
                }
            }
        }
        return out;
    }

    List<DictOption> queryDict(String dictType) {
        ApiResponse<Map<String, Object>> res = caller.callAsCustomerService("查询字典 " + dictType,
                token -> postJson("/api/oms/getDictItemList", Map.of("dictType", dictType), token, "查字典 " + dictType));
        if (res == null || res.getCode() != 200 || res.getData() == null) {
            throw new IllegalStateException(res == null ? "查询字典无响应" : res.getMsg());
        }
        return parseDictOptions(res.getData().get("list"));
    }

    List<DictOption> queryAllowanceSubTypes() {
        ApiResponse<Map<String, Object>> res = caller.callAsCustomerService("查询补贴子类型",
                token -> getJson("/api/oms/allowanceSubTypeList", token, "查询补贴子类型"));
        if (res == null || res.getCode() != 200 || res.getData() == null) {
            throw new IllegalStateException(res == null ? "查询补贴子类型无响应" : res.getMsg());
        }
        return parseDictOptions(res.getData().get("list"));
    }

    List<Map<String, Object>> queryDutyRecords(String caseId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", caseId);
        body.put("flowTypeList", List.of(3));
        ApiResponse<Map<String, Object>> res = caller.callAsCustomerService("查询值班记录",
                token -> postJson("/api/oms/flow/orderFlow", body, token, "查询值班记录"));
        if (res == null || res.getCode() != 200 || res.getData() == null) {
            throw new IllegalStateException(res == null ? "查询值班记录无响应" : res.getMsg());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        Object rawList = res.getData().get("list");
        if (rawList instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                for (String k : List.of("time", "companyName", "createUserName", "flowTypeDesc", "secondTypeDesc", "desc")) {
                    Object v = m.get(k);
                    if (v != null && !String.valueOf(v).isBlank()) row.put(k, v);
                }
                if (!row.isEmpty()) out.add(row);
            }
        }
        return out;
    }

    private static List<DictOption> parseDictOptions(Object rawList) {
        List<DictOption> out = new ArrayList<>();
        if (rawList instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) continue;
                Object rawKey = m.get("key");
                if (rawKey == null) continue;
                String key = String.valueOf(rawKey).trim();
                String label = OrderSimulation.str(m.get("label"));
                if (label.isBlank()) label = OrderSimulation.str(m.get("value"));
                if (!key.isBlank() && !label.isBlank()) {
                    out.add(new DictOption(key, label));
                }
            }
        }
        return out;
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

    private static Double doubleOrNull(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Object trimNumber(Double v) {
        if (v == null) return 0;
        if (Math.floor(v) == v && !Double.isInfinite(v)) return v.longValue();
        return BigDecimal.valueOf(v).stripTrailingZeros();
    }

    private static String fmtNum(Double v) {
        if (v == null) return "0";
        return String.valueOf(trimNumber(v));
    }
}
