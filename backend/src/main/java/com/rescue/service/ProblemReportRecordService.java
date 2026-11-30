package com.rescue.service;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.dto.ApiResponse;
import com.rescue.util.ExternalRetCode;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 往平台提交一条**真实的**问题报备记录（`POST oms/problemReport/record/add`）。
 *
 * 入参按《新增问题报备-各录入类型入参变更记录-20260927》的 v3：
 * 公共字段 `caseId` + 分类 / 场景编号 + `problemType` + `detailId`，再按录入类型补
 * `remark`(-1) / `bookTime`(0) / `subType`+`problemCost`+`mile`+`remark`(>0，补贴类)。
 * 2026-11-04 平台去掉了一级：现在是 **分类 → 场景 → 客户分支**，`categoryId`=分类，
 * `secondCategoryId` 填场景编号；2026-11-09 平台删了 `third_category_id`，**不能再传 `thirdCategoryId`**（传了回 SQL 异常）。
 *
 * 分类 / 场景编号和 `detailId` 不是本系统的编号，要从平台按客户 + 服务类型算好的那棵树上取
 * （`problem/detail/listCategoryByCompanyIdForApp`），所以这里按**本地场景路径的名字**去树上匹配
 * ——本地配置得先「导入到平台」，名字才对得上。`problemType` 以平台分支的 `typeInCategory` 为准，
 * 本地那套录入类型（吊车报价 / 困境议价）平台字典里并没有。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProblemReportRecordService {

    private static final DateTimeFormatter BOOK_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 报备内容最长 200 字 */
    private static final int REMARK_MAX = 200;
    /** 分类树按客户 + 服务类型缓存，一批模拟里几十单不必每单都拉 */
    private static final Duration TREE_TTL = Duration.ofMinutes(5);

    private final RestTemplate restTemplate;
    /** 取坐席 token + 401 刷新重试，与订单 / 车辆 / 报备配置的代理共用 */
    private final ExternalCaller externalCaller;
    /** 提交报备用救援公司账号（见 {@link ExternalAuthController#getSupplierToken}），查树 / 查记录仍用坐席 */
    private final ExternalAuthController externalAuthController;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    private final Random random = new Random();
    private final Map<String, CachedTree> treeCache = new ConcurrentHashMap<>();

    /** 一次提交要的东西：场景路径用来在平台树上定位，remark / inputValue 是模拟出来的录入内容 */
    @Data
    public static class Submission {
        private String caseId;
        /** 订单来源机构 caseFromOrgId，平台按它算适用的配置 */
        private Integer companyId;
        /** 0 事故 1 故障 */
        private Integer rescueType;
        /** 「一级 / 二级 / 场景」（本地路径），只用来写失败说明——**别拿它去拆名字**，场景名里本身就带斜杠
         *  （「修改项目/增加项目（需报备机构）」这种），拆出来的名字对不上平台 */
        private String scenePath;
        /** 本地一级 = 平台分类、场景名 = 平台场景；本地二级平台上已没有对应层，只是保留字段不参与匹配 */
        private String firstName;
        private String secondName;
        private String sceneName;
        private String remark;
        /** 模拟出来的录入值：预约时间或金额，按平台的录入类型取用 */
        private String inputValue;
        /** 补贴类：补贴子类型 / 预估里程（公里），空则随机 */
        private Integer subType;
        private Double mile;
    }

    /**
     * 提交结果：summary 给 report_record.platform_result；customerRecord 是这次提交在平台
     * 「报备甲方消息」里新生成的那条（recordId / sendStatusDesc / sendMsg / createTime…），不报备甲方的场景为 null
     */
    public record SubmitResult(String summary, Map<String, Object> customerRecord) {}

    /** 平台上某客户 + 服务类型能报的一个场景（取第一条客户分支，与平台前端一致） */
    public record SceneOption(String categoryName, String sceneName, int problemType, String typeDesc,
                              boolean hasBranch, String branchName) {
    }

    /** 场景清单 + 补贴子类型（key → 名称），只读，给 AI助手预览报备用 */
    public record Catalog(List<SceneOption> scenes, Map<Integer, String> subTypes) {
    }

    @SuppressWarnings("unchecked")
    public Catalog catalog(int companyId, int rescueType) {
        ApiResponse<Catalog> res = externalCaller.call("查平台报备场景", token -> {
            CachedTree tree = loadTree(companyId, rescueType, token);
            List<SceneOption> out = new ArrayList<>();
            for (Map<String, Object> cat : tree.list) {
                for (Map<String, Object> scene : children(cat)) {
                    Target t = toTarget(cat, scene);
                    String desc = "";
                    String branch = "";
                    if (scene.get("detailList") instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> b) {
                        desc = str(b.get("typeInCategoryDesc"));
                        branch = str(b.get("branchName"));
                    }
                    out.add(new SceneOption(name(cat), t.sceneName(), t.problemType(),
                            desc.isEmpty() ? typeLabel(t.problemType()) : desc, !blank(t.detailId()), branch));
                }
            }
            return ApiResponse.ok(new Catalog(out, tree.subTypeNames));
        });
        if (res.getData() == null) throw new IllegalStateException("查平台报备场景失败：" + res.getMsg());
        return res.getData();
    }

    /** 返回一句给 report_record.platform_result 用的说明 */
    public String submit(Submission sub) {
        return submitWithRecord(sub).summary();
    }

    public SubmitResult submitWithRecord(Submission sub) {
        if (blank(sub.getCaseId())) return new SubmitResult("失败：缺少订单号", null);
        if (sub.getCompanyId() == null) return new SubmitResult("失败：订单没有来源机构(caseFromOrgId)，平台按它算适用配置", null);
        AtomicReference<Map<String, Object>> customerRecord = new AtomicReference<>();

        int rescueType = sub.getRescueType() == null ? 1 : sub.getRescueType();
        ApiResponse<String> res = externalCaller.call("提交平台报备", token -> {
            CachedTree tree = loadTree(sub.getCompanyId(), rescueType, token);
            Target target = locate(tree, sub);
            if (target == null) {
                return ApiResponse.ok("失败：平台上没有「" + sub.getScenePath()
                        + "」，先在报备场景配置里把它导入到平台");
            }
            if (blank(target.detailId())) {
                return ApiResponse.ok("失败：平台场景「" + target.sceneName()
                        + "」下没有客户分支，规则不生效也没法报备");
            }
            // record/pageList 是「报备甲方消息」列表，只收需要报备客户的分支生成的记录（2026-11-09 实测：
            // 一单报 14 条、其中 3 条报备甲方，列表就只有这 3 条，平台上 14 条都在）。所以它不能用来判断落库，
            // 只在查到新编号时补一句「报备甲方记录已生成」；没查到照样算已提交
            Map<String, Map<String, Object>> before = customerRecords(sub.getCaseId(), token);
            Map<String, Object> resp = postAsSupplier(buildBody(sub, target, tree), token);
            Object retCode = resp.get("retCode");
            if (retCode != null && !ExternalRetCode.isSuccess(retCode)) {
                return ApiResponse.ok("失败 [" + retCode + "] " + resp.getOrDefault("retMsg", "") + reassignHint(resp));
            }
            // 成功的 retMsg 形如「新增报备记录成功，自动回复:<系统回复>」，带出来方便核对规则
            String msg = String.valueOf(resp.getOrDefault("retMsg", ""));
            int at = msg.indexOf("自动回复:");
            String reply = at >= 0 ? "，自动回复：" + msg.substring(at + "自动回复:".length()).trim() : "";
            String suffix = "（" + typeLabel(target.problemType()) + "，detailId=" + target.detailId() + "）" + reply;
            Map<String, Map<String, Object>> after = customerRecords(sub.getCaseId(), token);
            if (before != null && after != null) {
                after.keySet().removeAll(before.keySet());
                if (!after.isEmpty()) {
                    customerRecord.set(after.values().iterator().next());
                    return ApiResponse.ok("已提交" + suffix + "，报备甲方记录已生成");
                }
            }
            return ApiResponse.ok("已提交" + suffix);
        });
        // 网络 / token 这类整体失败由 ExternalCaller 兜底，它的 msg 就是失败原因
        return new SubmitResult(res.getData() != null ? res.getData() : "失败：" + res.getMsg(), customerRecord.get());
    }

    // ── 入参 ────────────────────────────────────────────────────

    /**
     * 按平台分支的录入类型组装入参。**以平台的 typeInCategory 为准**，
     * 本地场景的录入类型只用来提供已经模拟好的值（预约时间 / 金额），对不上就现生成一个。
     */
    private Map<String, Object> buildBody(Submission sub, Target target, CachedTree tree) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", sub.getCaseId());
        body.put("categoryId", target.categoryId());
        // 平台只剩 分类 → 场景 两级：secondCategoryId 填场景编号（不带报 second_category_id 不能为空）。
        // 2026-11-09 平台删了 third_category_id 列，再带 thirdCategoryId 会让 INSERT 列数与值个数不一致，
        // 回 [-1] 系统异常 BadSqlGrammarException，所以不能再传
        body.put("secondCategoryId", target.sceneId());
        body.put("detailId", target.detailId());
        body.put("problemType", target.problemType());

        String remark = trim(blank(sub.getRemark()) ? "【模拟报备】" + target.sceneName() : sub.getRemark());
        if (target.problemType() == 0) {
            body.put("bookTime", bookTime(sub.getInputValue()));
        } else if (target.problemType() > 0) {
            // 补贴类：subType / problemCost / mile / remark 都必填，金额与里程必须大于 0
            body.put("subType", sub.getSubType() != null ? sub.getSubType() : pickSubType(tree));
            body.put("problemCost", amount(sub.getInputValue()));
            body.put("mile", sub.getMile() != null && sub.getMile() > 0 ? positive(sub.getMile()) : 5 + random.nextInt(46));
            body.put("remark", remark);
        } else {
            body.put("remark", remark);
        }
        return body;
    }

    /** 预约时间：模拟值形如 yyyy-MM-dd HH:mm，补秒；取不到就现在 +1~24h 的整/半点 */
    private String bookTime(String inputValue) {
        String v = inputValue == null ? "" : inputValue.trim();
        if (v.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}")) return v + ":00";
        if (v.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")) return v;
        return com.rescue.util.PlatformTime.now().plusHours(1 + random.nextInt(24))
                .withMinute(random.nextBoolean() ? 0 : 30).withSecond(0).withNano(0).format(BOOK_TIME);
    }

    /** 金额：模拟值是正数就用它（可带两位小数），否则 50~300 */
    private Number amount(String inputValue) {
        String v = inputValue == null ? "" : inputValue.trim();
        try {
            double n = Double.parseDouble(v);
            if (n > 0) return positive(n);
        } catch (NumberFormatException ignored) {
            // 不是数字就随机
        }
        return 50 + 50 * random.nextInt(6);
    }

    /** 整数就按整数传，否则保留两位小数 */
    private static Number positive(double n) {
        if (n == Math.rint(n)) return (long) n;
        return Math.round(n * 100) / 100.0;
    }

    /** 补贴子类型：取分类接口一起回传的 AllowanceSubType，随机一个 */
    private Object pickSubType(CachedTree tree) {
        if (tree.subTypes.isEmpty()) return 3;   // 兜底：3=路桥费承担
        return tree.subTypes.get(random.nextInt(tree.subTypes.size()));
    }

    private static String typeLabel(int problemType) {
        if (problemType == 0) return "预约时间";
        if (problemType > 0) return "补贴类 problemType=" + problemType;
        return "文本说明";
    }

    // ── 在平台树上定位场景 ──────────────────────────────────────

    /** 平台分类 + 场景 + 客户分支明细 */
    private record Target(String categoryId, String sceneId,
                          String detailId, int problemType, String sceneName) {
    }

    /**
     * 按场景名找；分类名（本地一级）也对得上的优先，只有场景名对得上时退而求其次
     * （本地改过分类名，或平台把场景挪到了别的分类下）。同一分类下有重名场景时，先取带客户分支的
     */
    @SuppressWarnings("unchecked")
    private Target locate(CachedTree tree, Submission sub) {
        String sceneName = str(sub.getSceneName()).trim();
        String firstName = str(sub.getFirstName()).trim();
        if (sceneName.isEmpty()) return null;

        Target exact = null;
        Target loose = null;
        for (Map<String, Object> cat : tree.list) {
            for (Map<String, Object> scene : children(cat)) {
                if (!sceneName.equals(name(scene))) continue;
                Target t = toTarget(cat, scene);
                boolean sameCat = firstName.isEmpty() || firstName.equals(name(cat));
                if (sameCat) exact = better(exact, t);
                else loose = better(loose, t);
            }
        }
        return exact != null ? exact : loose;
    }

    /** 两个候选里优先有客户分支的那个 */
    private static Target better(Target cur, Target next) {
        if (cur == null) return next;
        return blank(cur.detailId()) && !blank(next.detailId()) ? next : cur;
    }

    @SuppressWarnings("unchecked")
    private Target toTarget(Map<String, Object> cat, Map<String, Object> scene) {
        Object details = scene.get("detailList");
        String detailId = null;
        int problemType = -1;
        // 录入类型取该场景的第一条客户分支，与平台前端一致
        if (details instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> first) {
            Map<String, Object> branch = (Map<String, Object>) first;
            detailId = str(branch.get("detailId"));
            Object type = branch.get("typeInCategory");
            if (type instanceof Number n) problemType = n.intValue();
            else if (type != null) {
                try {
                    problemType = Integer.parseInt(String.valueOf(type).trim());
                } catch (NumberFormatException ignored) {
                    problemType = -1;
                }
            }
        }
        return new Target(str(cat.get("categoryId")), str(scene.get("categoryId")),
                detailId, problemType, name(scene));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> children(Map<String, Object> node) {
        Object c = node.get("children");
        return c instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    private static String name(Map<String, Object> node) {
        return str(node.get("categoryName")).trim();
    }

    // ── 平台调用 ────────────────────────────────────────────────

    private record CachedTree(List<Map<String, Object>> list, List<Object> subTypes, Map<Integer, String> subTypeNames,
                              long fetchedAt) {
    }

    @SuppressWarnings("unchecked")
    private CachedTree loadTree(int companyId, int rescueType, String token) {
        String key = companyId + ":" + rescueType;
        CachedTree cached = treeCache.get(key);
        if (cached != null && System.currentTimeMillis() - cached.fetchedAt < TREE_TTL.toMillis()) {
            return cached;
        }
        String url = baseUrl + "/api/oms/problem/detail/listCategoryByCompanyIdForApp"
                + "?companyId=" + companyId + "&rescueType=" + rescueType;
        Map<String, Object> body = exchange(HttpMethod.GET, url, null, token);
        List<Map<String, Object>> list = body.get("list") instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of();
        List<Object> subTypes = new ArrayList<>();
        Map<Integer, String> subTypeNames = new LinkedHashMap<>();
        if (body.get("AllowanceSubType") instanceof List<?> subs) {
            for (Object o : subs) {
                if (o instanceof Map<?, ?> m && m.get("key") != null) {
                    subTypes.add(m.get("key"));
                    try {
                        subTypeNames.put(Integer.parseInt(str(m.get("key")).trim()), str(m.get("value")));
                    } catch (NumberFormatException ignored) {
                        // 非数字 key 只进 subTypes
                    }
                }
            }
        }
        CachedTree tree = new CachedTree(list, subTypes, subTypeNames, System.currentTimeMillis());
        treeCache.put(key, tree);
        return tree;
    }

    /**
     * 该订单在「报备甲方消息」列表里的记录，按 recordId；查不到（接口出错）返回 null，调用方就跳过，
     * 不会因为查询本身失败把一次成功的提交误报成失败
     */
    private Map<String, Map<String, Object>> customerRecords(String caseId, String token) {
        try {
            Map<String, Object> resp = exchange(HttpMethod.POST,
                    baseUrl + "/api/oms/problemReport/record/pageList",
                    Map.of("caseId", caseId, "startRow", 0, "maxSize", 50), token);
            Map<String, Map<String, Object>> records = new LinkedHashMap<>();
            if (resp.get("list") instanceof List<?> list) {
                for (Object o : list) {
                    if (o instanceof Map<?, ?> m && m.get("recordId") != null) {
                        Map<String, Object> r = new LinkedHashMap<>();
                        m.forEach((k, v) -> r.put(String.valueOf(k), v));
                        records.put(str(m.get("recordId")), r);
                    }
                }
            }
            return records;
        } catch (Exception e) {
            log.warn("[report] 查订单 {} 的平台报备记录失败，跳过落库校验: {}", caseId, e.getMessage());
            return null;
        }
    }

    /**
     * 用救援公司账号提交：2026-10-14 起平台只认订单当前所属救援公司的账号，坐席提交回「订单已改派,无法问题报备」，
     * 技师 App 账号回成功却不落库。没配救援公司账号就退回坐席 token。token 失效（401）时刷新一次。
     */
    private Map<String, Object> postAsSupplier(Map<String, Object> body, String operatorToken) {
        String url = baseUrl + "/api/oms/problemReport/record/add";
        String token = externalAuthController.getSupplierToken(false);
        if (token == null) {
            if (externalAuthController.hasSupplierAccount()) {
                return Map.of("retCode", -1, "retMsg", "救援公司报备账号登录失败（"
                        + externalAuthController.supplierLoginName() + "），检查 .env 里的 EXTERNAL_RESCUE_SUPPLIER_*");
            }
            return exchange(HttpMethod.POST, url, body, operatorToken);
        }
        try {
            return exchange(HttpMethod.POST, url, body, token);
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() != 401) throw e;
            log.warn("[report] 救援公司账号 token 被拒，重新登录后重试");
            String fresh = externalAuthController.getSupplierToken(true);
            if (fresh == null) return Map.of("retCode", -1, "retMsg", "救援公司报备账号重新登录失败");
            return exchange(HttpMethod.POST, url, body, fresh);
        }
    }

    /** 「订单已改派」其实是报备账号不属于订单当前救援公司，补一句怎么处理 */
    private String reassignHint(Map<String, Object> resp) {
        if (!String.valueOf(resp.get("retMsg")).contains("改派")) return "";
        return externalAuthController.hasSupplierAccount()
                ? "（报备账号 " + externalAuthController.supplierLoginName() + " 不属于该订单当前的救援公司，订单要派给这个账号所属的救援公司）"
                : "（平台只认订单所属救援公司的账号报备，在 .env 配 EXTERNAL_RESCUE_SUPPLIER_LOGIN_NAME / PASSWORD）";
    }

    /** 平台偶尔 30s 超时，重试一次 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> exchange(HttpMethod method, String url, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        HttpEntity<Object> entity = body == null ? new HttpEntity<>(headers) : new HttpEntity<>(body, headers);
        RuntimeException last = null;
        for (int i = 0; i < 2; i++) {
            try {
                ResponseEntity<Map> resp = restTemplate.exchange(url, method, entity, Map.class);
                Map<String, Object> out = resp.getBody();
                return out == null ? Map.of() : out;
            } catch (RuntimeException e) {
                last = e;
                log.warn("[report] 调平台 {} 第 {} 次失败: {}", url, i + 1, e.getMessage());
            }
        }
        throw last == null ? new IllegalStateException("平台无响应") : last;
    }

    private static String trim(String s) {
        String v = s == null ? "" : s.trim();
        return v.length() > REMARK_MAX ? v.substring(0, REMARK_MAX) : v;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
