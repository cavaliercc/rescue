package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.PreDispatchController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.AmapService;
import com.rescue.service.CaseFileService;
import com.rescue.util.ExternalRetCode;
import com.rescue.util.PlatformTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 订单在途与预约/追加类平台操作（纯接口写操作，不含本地传图；语义对齐平台前端 v3.0）：
 * <ul>
 *   <li><b>修改服务项目</b>（{@link #planCategory} / {@link #runCategory}）：
 *       订单状态 0/10/20（未派单 / 已派单未签收 / 供应商已签收未调度）走订单级
 *       {@code POST /api/order/updateRescueCategory}；
 *       已调度且任务状态 22（技师未签收）走任务级 {@code POST /api/rms/updateRescueCategory}。
 *       用客服账号（{@code 100101}），若平台提示未绑定案件则自动绑定后重试一次。</li>
 *   <li><b>调度端 / 客服提前到达</b>（{@link #planArrive} / {@link #runArrive}）：
 *       调度端到达走 {@code POST /api/rms/jis/dispatcherArrive}（供应商调度账号 {@code 209901}，需任务
 *       {@code allowDispatcherArrive != 0}）；客服介入到达走 {@code POST /api/rms/jisArrive}
 *       （客服账号 {@code 100101}，任务状态 30）。人保系订单（{@code caseFromFlag=30} 或来源 5489/5478/1129）照平台前端
 *       （jis-arrive-picc-modal / intervene-modal）先用同一个账号传现场照（{@link CaseFileService#uploadLiveImage}），
 *       等 3 秒再点到达，并带上到达时间 / 地点；其它订单若平台回「没有现场照片」也补传后重试一次。</li>
 *   <li><b>转预约 / 修改预约时间</b>（{@link #planBookTime} / {@link #runBookTime}）：
 *       {@code POST /api/order/updateBookRescueTime}，限故障单（{@code rescueType=1}）且订单支持变更预约
 *       （{@code isSupportChangeBookRescue=1}）。</li>
 *   <li><b>追加救援</b>（{@link #planAddRescue} / {@link #runAddRescue}）：
 *       {@code GET /api/rms/additionRescueProcess?caseId=&targetType=&caseToOrgId=}，
 *       迪迪自营运营账号，预检 {@code showAddRescueButton=1}。</li>
 * </ul>
 */
@Slf4j
@Component
public class OrderOperations {

    /** 人保系来源机构（v3.0 jis-arrive-modal / intervene-modal 同源：5489 飞马、5478 爱保科技、1129 车友部落） */
    static final Set<Integer> PICC_ORG_IDS = Set.of(5489, 5478, 1129);
    static final int PICC_FROM_FLAG = 30;
    private static final DateTimeFormatter DT_SEC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DT_MIN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ExternalOrderController orders;
    private final ExternalCaller caller;
    private final PreDispatchController preDispatch;
    private final OrderDispatch dispatch;
    private final AmapService amap;
    private final RestTemplate http;
    private final String baseUrl;
    /** 人保系现场照；单测里可以不给（人保系预检会拒） */
    private CaseFileService caseFiles;
    private long liveImageGapMs = 3000;

    @Autowired(required = false)
    void setCaseFiles(CaseFileService caseFiles) {
        this.caseFiles = caseFiles;
    }

    void setLiveImageGapMs(long ms) {
        this.liveImageGapMs = ms;
    }

    /** 读后台账号角色（客服类操作选账号）；单测里可以不给，就照用客服账号 */
    private ExternalAuthController auth;

    @Autowired(required = false)
    void setAuth(ExternalAuthController auth) {
        this.auth = auth;
    }

    private PlatformAccounts.Pick pickCs(PlatformAccounts.Need need) {
        return PlatformAccounts.pickCs(auth, need);
    }

    /** 确认卡上的账号说明：读得到就写账号名，否则写「客服账号」 */
    static String csText(PlatformAccounts.Pick cs) {
        return cs == null || cs.note() == null && "客服账号".equals(cs.loginName()) ? "客服账号" : "账号 " + cs.loginName();
    }

    static void csNote(List<String> lines, PlatformAccounts.Pick cs) {
        if (cs != null && cs.note() != null) lines.add("· 换账号：" + cs.note());
    }

    private static ExternalAuthController.Account acct(PlatformAccounts.Pick cs) {
        return cs == null ? ExternalAuthController.Account.CS : cs.account();
    }

    @Autowired
    public OrderOperations(ExternalOrderController orders,
                           ExternalCaller caller,
                           PreDispatchController preDispatch,
                           OrderDispatch dispatch,
                           AmapService amap,
                           RestTemplate http,
                           @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.orders = orders;
        this.caller = caller;
        this.preDispatch = preDispatch;
        this.dispatch = dispatch;
        this.amap = amap;
        this.http = http;
        this.baseUrl = baseUrl;
    }

    // ═══════════════════════════════════════════════════════════════
    // 1. 修改服务项目（订单级 / 任务级）
    // ═══════════════════════════════════════════════════════════════

    public record CategoryPlan(String caseId, String statusName, boolean taskLevel, String workId,
                               Integer oldCategory, String oldCategoryName,
                               int newCategory, String newCategoryName,
                               String projectUnit, Integer dragFloorNum, Integer wheelGroupNum,
                               PlatformAccounts.Pick cs) {

        public String title() {
            return "修改服务项目 " + caseId + " → " + newCategoryName;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "）");
            String from = oldCategoryName == null || oldCategoryName.isBlank()
                    ? (oldCategory == null ? "未知" : String.valueOf(oldCategory))
                    : oldCategoryName + (oldCategory == null ? "" : "（" + oldCategory + "）");
            lines.add("· 服务项目：从「" + from + "」改为「" + newCategoryName + "（" + newCategory + "）」");
            if (taskLevel) {
                lines.add("· 级别：任务级修改（救援任务 " + workId + "，技师未签收，调用 rms/updateRescueCategory）");
                if (projectUnit != null && !projectUnit.isBlank()) lines.add("· 项目单位：" + projectUnit);
                if (dragFloorNum != null) lines.add("· 地库层数：" + dragFloorNum);
                if (wheelGroupNum != null) lines.add("· 小轮组数：" + wheelGroupNum);
            } else {
                lines.add("· 级别：订单级修改（签收中/未调度，无需退回案件，调用 order/updateRescueCategory）");
            }
            lines.add("· 使用 " + csText(cs) + " 执行；如平台开启同步，变更后会自动同步上游");
            csNote(lines, cs);
            return String.join("\n", lines);
        }
    }

    public CategoryPlan planCategory(String caseId, Object rawCategory,
                                     String projectUnit, Integer dragFloorNum, Integer wheelGroupNum) {
        String id = requireCaseId(caseId);
        Integer newCat = OrderMock.categoryOf(rawCategory);
        if (newCat == null) {
            throw new IllegalArgumentException("不认识的服务项目「" + rawCategory + "」，请提供编号或常见名称（如 1 拖车、2 换胎、3 搭电）");
        }
        String newCatName = OrderMock.CATEGORIES.getOrDefault(newCat, String.valueOf(newCat));

        Map<String, Object> order = queryOrderOrThrow(id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        Integer fromOrgId = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
        Integer rescueType = OrderSimulation.intOrNull(order.get("rescueType"));

        if (fromOrgId != null && fromOrgId == 888) {
            throw new IllegalStateException("订单 " + id + " 来源机构为 888，平台不允许修改服务项目");
        }
        if (rescueType != null && rescueType == 14) {
            throw new IllegalStateException("订单 " + id + " 服务类型（14）不支持修改服务项目");
        }
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，不能修改服务项目");
        }

        Integer oldCat = OrderSimulation.intOrNull(order.get("rescueCategory"));
        String oldCatName = OrderSimulation.str(order.get("rescueCategoryName"));
        if (oldCat != null && oldCat == newCat) {
            throw new IllegalStateException("订单 " + id + " 当前服务项目已经是「" + newCatName + "」，无需修改");
        }

        if (status == 0 || status == 10 || status == 20) {
            return new CategoryPlan(id, statusName, false, null, oldCat, oldCatName, newCat, newCatName,
                    null, null, null, pickCs(PlatformAccounts.zuoxi("修改服务项目")));
        }
        if (status == 22) {
            if (rescueType != null && rescueType == 9) {
                throw new IllegalStateException("订单 " + id + " 为代驾单（rescueType=9），不支持任务级修改服务项目");
            }
            TaskRow task = activeTask(id);
            if (task == null) {
                throw new IllegalStateException("订单 " + id + " 已调度但查不到有效救援任务，无法修改服务项目");
            }
            if (task.taskStatus() != 22) {
                throw new IllegalStateException("救援任务 " + task.taskId() + " 当前状态为 " + task.taskStatus()
                        + "（非「技师未签收」22），平台不允许直接修改服务项目");
            }
            Integer floor = (newCat == 6 || newCat == 12) ? (dragFloorNum == null ? 0 : dragFloorNum) : null;
            boolean needWheel = newCat == 10 || newCat == 11 || newCat == 12
                    || ((newCat == 4 || newCat == 13) && "D01".equals(projectUnit));
            Integer wheel = needWheel ? (wheelGroupNum == null ? 1 : wheelGroupNum) : null;
            String unit = (projectUnit == null || projectUnit.isBlank()) ? null : projectUnit.trim();
            return new CategoryPlan(id, statusName, true, task.taskId(), oldCat, oldCatName, newCat, newCatName,
                    unit, floor, wheel, pickCs(PlatformAccounts.zuoxi("修改服务项目")));
        }
        throw new IllegalStateException("订单 " + id + " 当前状态为「" + statusName + "」（" + status
                + "），仅未派单/已派单/供应商已签收（0/10/20）或技师未签收（22）时支持修改服务项目");
    }

    public Map<String, Object> runCategory(CategoryPlan plan) {
        String path = plan.taskLevel() ? "/api/rms/updateRescueCategory" : "/api/order/updateRescueCategory";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", plan.caseId());
        body.put("rescueCategory", plan.newCategory());
        if (plan.taskLevel()) {
            body.put("taskId", plan.workId());
            if (plan.projectUnit() != null) body.put("projectUnit", plan.projectUnit());
            if (plan.dragFloorNum() != null) body.put("dragFloorNum", plan.dragFloorNum());
            if (plan.wheelGroupNum() != null) body.put("wheelGroupNum", plan.wheelGroupNum());
        }

        ApiResponse<Map<String, Object>> res = postWithCsAutoBind(acct(plan.cs()), "修改服务项目", path, plan.caseId(), body);
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? "修改服务项目无响应" : res.getMsg());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        if (plan.workId() != null) out.put("workId", plan.workId());
        out.put("rescueCategory", plan.newCategory());
        out.put("rescueCategoryName", plan.newCategoryName());
        String afterCategory = readOrderField(plan.caseId(), "rescueCategoryName");
        if (afterCategory != null) out.put("platformCategoryName", afterCategory);
        out.put("done", "已修改服务项目为「" + plan.newCategoryName() + "」"
                + (afterCategory == null ? "" : "，平台当前项目：" + afterCategory));
        log.info("[agent] 修改服务项目 caseId={} taskLevel={} -> {}", plan.caseId(), plan.taskLevel(), plan.newCategory());
        return out;
    }

    // ═══════════════════════════════════════════════════════════════
    // 2. 调度端 / 客服提前操作抵达（人保系先传现场照）
    // ═══════════════════════════════════════════════════════════════

    public enum ArriveMode { DISPATCHER, CS }

    public record ArrivePlan(String caseId, String statusName, ArriveMode mode,
                             Integer orgId, String orgName, String workId, String techName, int taskStatus,
                             String lon, String lat, String address, String handleTime, boolean piccPhoto,
                             PlatformAccounts.Pick cs) {

        public ArrivePlan(String caseId, String statusName, ArriveMode mode,
                          Integer orgId, String orgName, String workId, String techName, int taskStatus,
                          String lon, String lat, String address, String handleTime, boolean piccPhoto) {
            this(caseId, statusName, mode, orgId, orgName, workId, techName, taskStatus, lon, lat, address, handleTime, piccPhoto, null);
        }

        public ArrivePlan(String caseId, String statusName, ArriveMode mode,
                          Integer orgId, String orgName, String workId, String techName, int taskStatus,
                          String lon, String lat, String address, String handleTime) {
            this(caseId, statusName, mode, orgId, orgName, workId, techName, taskStatus, lon, lat, address, handleTime, false);
        }

        public String title() {
            return (mode == ArriveMode.DISPATCHER ? "调度端到达 " : "客服介入到达 ") + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "，救援任务 " + workId + "，技师 "
                    + (techName.isBlank() ? "未写" : techName) + "）");
            if (mode == ArriveMode.DISPATCHER) {
                lines.add("· 操作方式：供应商调度端提前到达（rms/jis/dispatcherArrive，使用 "
                        + (orgName.isBlank() ? "机构 " + orgId : orgName + "（" + orgId + "）") + " 调度账号）");
                lines.add("· 到达时间：" + handleTime);
                lines.add("· 到达地点：" + address + "（" + lon + ", " + lat + "）");
                if (!piccPhoto) lines.add("· 非人保单到达后由平台自动回传师傅信息并通知上游；后续师傅在 H5 操作到达不会重复同步");
            } else {
                lines.add("· 操作方式：客服介入到达（rms/jisArrive，使用" + csText(cs) + "）");
                csNote(lines, cs);
                if (piccPhoto) {
                    lines.add("· 到达时间：" + handleTime);
                    lines.add("· 到达地点：" + address + "（" + lon + ", " + lat + "）");
                }
            }
            if (piccPhoto) {
                lines.add("· 人保系订单：先用同一个账号上传一张现场照（fileType 13101，图库随机一张，水印带上面的时间 / 地点 / 技师），"
                        + "3 秒后再点到达——照片会随订单发给甲方");
            }
            return String.join("\n", lines);
        }
    }

    public ArrivePlan planArrive(String caseId, String modeArg, String handleTimeArg) {
        String id = requireCaseId(caseId);
        Map<String, Object> order = queryOrderOrThrow(id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，不能操作到达");
        }

        boolean picc = isPiccOrder(order);
        if (picc && caseFiles == null) {
            throw new IllegalStateException("订单 " + id + " 属于人保系案件，平台要求先上传现场照片才能操作到达，但本系统没有启用传图");
        }

        TaskRow task = activeTask(id);
        if (task == null) {
            throw new IllegalStateException("订单 " + id + " 当前没有有效救援任务（未调度或已取消），无法操作到达");
        }
        if (task.taskStatus() >= 32) {
            throw new IllegalStateException("救援任务 " + task.taskId() + " 当前状态为 " + task.taskStatus()
                    + "，已到达或已进入后续流程，无需重复操作到达");
        }

        Integer orgId = OrderSimulation.intOrNull(order.get("caseToOrgId"));
        String orgName = OrderSimulation.str(order.get("caseToOrgName"));
        boolean hasSupplier = orgId != null && preDispatch.hasAccount(orgId);
        boolean allowDispatcher = task.allowDispatcherArrive() == null || task.allowDispatcherArrive() == 1;

        String rawMode = modeArg == null ? "auto" : modeArg.trim().toLowerCase();
        ArriveMode mode;
        switch (rawMode) {
            case "", "auto" -> {
                if (hasSupplier && allowDispatcher) {
                    mode = ArriveMode.DISPATCHER;
                } else if (task.taskStatus() == 30) {
                    mode = ArriveMode.CS;
                } else if (!allowDispatcher) {
                    throw new IllegalStateException("救援任务 " + task.taskId()
                            + " 平台未开放调度端提前到达（allowDispatcherArrive=0），且技师尚未签收出车（当前状态 "
                            + task.taskStatus() + "），无法客服介入到达");
                } else {
                    throw new IllegalStateException("订单 " + id + " 所属救援公司"
                            + (orgId == null ? "未知" : " " + orgId)
                            + " 未在本系统配置调度账号，且任务状态为 " + task.taskStatus() + "（非已签收 30，无法走客服介入到达）");
                }
            }
            case "dispatcher" -> {
                if (orgId == null) {
                    throw new IllegalStateException("订单 " + id + " 未派给救援公司，不能走调度端到达");
                }
                if (!hasSupplier) {
                    throw new IllegalStateException("未配置救援公司 " + orgId + " 的调度账号（.env 的 EXTERNAL_RESCUE_SUPPLIER_ACCOUNTS），无法走调度端到达");
                }
                if (!allowDispatcher) {
                    throw new IllegalStateException("救援任务 " + task.taskId() + " 平台未开放调度端提前到达（allowDispatcherArrive=0）");
                }
                mode = ArriveMode.DISPATCHER;
            }
            case "cs" -> {
                if (task.taskStatus() != 30) {
                    throw new IllegalStateException("客服介入到达仅在技师已签收出车（任务状态 30）时可用，当前任务状态为 "
                            + task.taskStatus());
                }
                mode = ArriveMode.CS;
            }
            default -> throw new IllegalArgumentException("mode 只能是 auto / dispatcher / cs，收到：" + modeArg);
        }

        String handleTime = normalizeDateTime(handleTimeArg, false);
        String lon = OrderSimulation.str(order.get("rescueLon"));
        String lat = OrderSimulation.str(order.get("rescueLat"));
        String fullAddress = fullRescueAddress(order);
        if ((mode == ArriveMode.DISPATCHER || picc) && (lon.isBlank() || lat.isBlank() || fullAddress.isBlank())) {
            throw new IllegalStateException("订单 " + id + " 缺少救援地点坐标或地址，无法提交"
                    + (picc ? "人保系现场照和到达" : "调度端到达"));
        }
        PlatformAccounts.Pick cs = mode == ArriveMode.CS ? pickCs(PlatformAccounts.zuoxi("客服介入到达")) : null;
        return new ArrivePlan(id, statusName, mode, orgId, orgName, task.taskId(), task.techName(),
                task.taskStatus(), lon, lat, fullAddress, handleTime, picc, cs);
    }

    public Map<String, Object> runArrive(ArrivePlan plan) {
        boolean photo = false;
        if (plan.piccPhoto()) {
            uploadLivePhoto(plan);
            photo = true;
        }
        ApiResponse<Map<String, Object>> res = submitArrive(plan, photo);
        if (!photo && caseFiles != null && res != null && res.getCode() != 200
                && String.valueOf(res.getMsg()).contains("现场照片")) {
            // 不在人保系名单里、平台却要现场照：补传后再点一次
            log.info("[agent] 操作到达 {} 平台要现场照，补传后重试", plan.caseId());
            uploadLivePhoto(plan);
            photo = true;
            res = submitArrive(plan, true);
        }
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? "操作到达无响应" : res.getMsg());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("workId", plan.workId());
        out.put("mode", plan.mode().name().toLowerCase());
        if (photo) out.put("livePhoto", true);
        String afterStatus = readOrderField(plan.caseId(), "caseStatusName");
        if (afterStatus != null) out.put("caseStatusName", afterStatus);
        out.put("done", (photo ? "已上传人保系现场照，" : "")
                + (plan.mode() == ArriveMode.DISPATCHER ? "调度端已操作到达" : "客服介入已操作到达")
                + "（任务 " + plan.workId() + "）"
                + (afterStatus == null ? "" : "，平台当前状态：" + afterStatus));
        log.info("[agent] 操作到达 caseId={} workId={} mode={} photo={}", plan.caseId(), plan.workId(), plan.mode(), photo);
        return out;
    }

    /** 现场照用点到达的同一个账号传（调度端 = 救援公司调度账号，客服介入 = 客服账号），传完等 3 秒（照片先发甲方） */
    private void uploadLivePhoto(ArrivePlan plan) {
        if (caseFiles == null) throw new IllegalStateException("本系统没有启用传图，传不了人保系现场照");
        ExternalCaller.Attempt<CaseFileService.LiveSpot> up =
                token -> ApiResponse.ok(caseFiles.uploadLiveImage(plan.caseId(), plan.workId(), token, plan.handleTime()));
        ApiResponse<CaseFileService.LiveSpot> r = plan.mode() == ArriveMode.DISPATCHER
                ? preDispatch.callAsSupplier(plan.orgId(), "上传现场照", up)
                : PlatformAccounts.call(caller, acct(plan.cs()), "上传现场照", up);
        if (r == null || r.getCode() != 200) {
            throw new IllegalStateException("人保系现场照上传失败，没有点到达：" + (r == null ? "无响应" : r.getMsg()));
        }
        try {
            Thread.sleep(liveImageGapMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** withPlace：客服介入也带上到达时间 / 地点（传过现场照时，与平台前端 callInterveneArrive 一致） */
    private ApiResponse<Map<String, Object>> submitArrive(ArrivePlan plan, boolean withPlace) {
        ApiResponse<Map<String, Object>> res;
        if (plan.mode() == ArriveMode.DISPATCHER) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("caseId", plan.caseId());
            body.put("taskId", plan.workId());
            body.put("rescueRealAddressLon", plan.lon());
            body.put("rescueRealAddressLat", plan.lat());
            body.put("rescueRealAddress", plan.address());
            body.put("handleTime", plan.handleTime());
            res = preDispatch.callAsSupplier(plan.orgId(), "调度端到达",
                    token -> postExternal("/api/rms/jis/dispatcherArrive", body, token, "调度端到达"));
        } else {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("caseId", plan.caseId());
            body.put("taskId", plan.workId());
            body.put("jsStatue", "jisArrive");
            body.put("dataTransMethod", 0);
            body.put("remark", "AI助手客服介入到达");
            if (withPlace) {
                body.put("handleTime", plan.handleTime());
                body.put("rescueRealAddressLon", plan.lon());
                body.put("rescueRealAddressLat", plan.lat());
                body.put("rescueRealAddress", plan.address());
            }
            res = postWithCsAutoBind(acct(plan.cs()), "客服介入到达", "/api/rms/jisArrive", plan.caseId(), body);
        }
        return res;
    }

    // ═══════════════════════════════════════════════════════════════
    // 3. 转预约 / 修改预约时间
    // ═══════════════════════════════════════════════════════════════

    public record BookTimePlan(String caseId, String statusName, String oldBookTime, String newBookTime,
                               Integer supplierOrgId, String supplierOrgName, PlatformAccounts.Pick cs) {

        public String title() {
            return "设置预约时间 " + caseId + " → " + newBookTime;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "）");
            if (oldBookTime != null && !oldBookTime.isBlank()) {
                lines.add("· 原预约时间：" + oldBookTime);
            }
            lines.add("· 新预约时间：" + newBookTime);
            lines.add("· 调用 order/updateBookRescueTime（使用"
                    + (supplierOrgId != null ? "供应商调度账号 " + supplierOrgId : csText(cs)) + "）");
            csNote(lines, cs);
            return String.join("\n", lines);
        }
    }

    public BookTimePlan planBookTime(String caseId, String bookRescueTime) {
        return planBookTime(caseId, bookRescueTime, "cs");
    }

    public BookTimePlan planBookTime(String caseId, String bookRescueTime, String mode) {
        String id = requireCaseId(caseId);
        if (bookRescueTime == null || bookRescueTime.isBlank()) {
            throw new IllegalArgumentException("请提供预约时间，格式 yyyy-MM-dd HH:mm 或 yyyy-MM-dd HH:mm:ss");
        }
        String normalized = normalizeDateTime(bookRescueTime, true);

        Map<String, Object> order = queryOrderOrThrow(id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，不能转预约或修改预约时间");
        }

        Integer rescueType = OrderSimulation.intOrNull(order.get("rescueType"));
        if (rescueType != null && rescueType != 1) {
            throw new IllegalStateException("订单 " + id + " 不是故障单（rescueType=" + rescueType + "），平台仅故障单支持转预约");
        }
        Integer support = OrderSimulation.intOrNull(order.get("isSupportChangeBookRescue"));
        if (support != null && support != 1) {
            throw new IllegalStateException("订单 " + id
                    + " 来源渠道不支持通过订单变更接口修改预约时间（isSupportChangeBookRescue=" + support
                    + "）；预约时间需在下单时携带，或改用 submit_report 提交「转预约」报备");
        }

        String m = mode == null ? "cs" : mode.trim().toLowerCase();
        Integer supplierOrgId = null;
        String supplierOrgName = "";
        if ("supplier".equals(m) || "dispatcher".equals(m)) {
            Integer toOrgId = OrderSimulation.intOrNull(order.get("caseToOrgId"));
            if (toOrgId == null || !preDispatch.hasAccount(toOrgId)) {
                throw new IllegalStateException("订单 " + id + " 未配置所属救援公司的调度账号，请改用坐席模式（mode=cs）转预约");
            }
            Integer fromOrgId = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
            if (fromOrgId != null && Boolean.FALSE.equals(supplierBookedEnabled(fromOrgId))) {
                String from = OrderSimulation.str(order.get("caseFromOrgName"));
                throw new IllegalStateException("订单 " + id + " 的客户「" + (from.isBlank() ? "" : from) + "（" + fromOrgId
                        + "）」没开「供应商转预约」（平台 保险异常设置 → 订单 → 供应商转预约），供应商调度账号转预约平台会回"
                        + "「您没有转预约的操作权限」；请改用坐席客服（mode=cs，默认），或先请平台管理员打开这个开关");
            }
            supplierOrgId = toOrgId;
            supplierOrgName = OrderSimulation.str(order.get("caseToOrgName"));
        } else if (!"cs".equals(m) && !"auto".equals(m) && !m.isEmpty()) {
            throw new IllegalArgumentException("mode 只能是 cs（坐席客服，默认）或 supplier（供应商调度），收到：" + mode);
        }
        return new BookTimePlan(id, statusName, OrderSimulation.str(order.get("bookRescueTime")),
                normalized, supplierOrgId, supplierOrgName,
                supplierOrgId == null ? pickCs(PlatformAccounts.zuoxi("转预约")) : null);
    }

    /**
     * 客户的「供应商转预约」开关（{@code GET /api/oms/company/business/abnormalCfg/{客户}} 的 {@code orderGroup.supplierBookedEnable}，
     * 平台 保险异常设置 页）。没开时供应商调度账号转预约平台回 [99]「您没有转预约的操作权限」（2026-12-01 实测 2612012700021，
     * 客户 4098 没配 → 连续 3 次失败，坐席账号成功）。读成功：开 = true，0 或没配 = false；读失败 = null（不拦，交给平台）。
     */
    Boolean supplierBookedEnabled(int customerOrgId) {
        try {
            ApiResponse<Map<String, Object>> res = caller.call("读客户异常配置",
                    token -> getExternal("/api/oms/company/business/abnormalCfg/" + customerOrgId, token, "读客户异常配置"));
            if (res == null || res.getCode() != 200 || res.getData() == null) return null;
            Object group = res.getData().get("orderGroup");
            Integer on = group instanceof Map<?, ?> g ? OrderSimulation.intOrNull(g.get("supplierBookedEnable")) : null;
            return on != null && on == 1;
        } catch (RuntimeException e) {
            log.warn("[agent] 读客户 {} 异常配置失败，不拦供应商转预约: {}", customerOrgId, e.getMessage());
            return null;
        }
    }

    public Map<String, Object> runBookTime(BookTimePlan plan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", plan.caseId());
        body.put("bookRescueTime", plan.newBookTime());

        ApiResponse<Map<String, Object>> res = plan.supplierOrgId() != null
                ? preDispatch.callAsSupplier(plan.supplierOrgId(), "修改预约时间",
                token -> postExternal("/api/order/updateBookRescueTime", body, token, "修改预约时间"))
                : postWithCsAutoBind(acct(plan.cs()), "修改预约时间", "/api/order/updateBookRescueTime", plan.caseId(), body);
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? "修改预约时间无响应" : res.getMsg());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("bookRescueTime", plan.newBookTime());
        String after = readOrderField(plan.caseId(), "bookRescueTime");
        if (after != null && !after.isBlank()) out.put("platformBookRescueTime", after);
        out.put("done", "已设置预约时间：" + plan.newBookTime());
        log.info("[agent] 修改预约时间 caseId={} -> {}", plan.caseId(), plan.newBookTime());
        return out;
    }

    // ═══════════════════════════════════════════════════════════════
    // 4. 追加救援（additionRescueProcess）
    // ═══════════════════════════════════════════════════════════════

    public record AddRescuePlan(String caseId, String statusName, int targetType,
                                int caseToOrgId, String caseToOrgName) {

        public String title() {
            return "追加救援 " + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "）");
            lines.add("· 追加目标：" + (targetType == 0 ? "救援公司（0）" : "技师（1）"));
            lines.add("· 救援公司：" + (caseToOrgName.isBlank() ? String.valueOf(caseToOrgId)
                    : caseToOrgName + "（" + caseToOrgId + "）"));
            lines.add("· 调用 rms/additionRescueProcess（迪迪自营运营账号）");
            return String.join("\n", lines);
        }
    }

    public AddRescuePlan planAddRescue(String caseId, String targetTypeArg, String companyArg) {
        String id = requireCaseId(caseId);
        Map<String, Object> order = queryOrderOrThrow(id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));

        Integer showBtn = OrderSimulation.intOrNull(order.get("showAddRescueButton"));
        if (showBtn == null || showBtn != 1) {
            throw new IllegalStateException("订单 " + id + " 当前未开放「追加救援」权限（showAddRescueButton="
                    + showBtn + "）；如需补加附加服务项目，请先用 submit_report 报备，再用 reorder_case 按原单重新下单");
        }

        String rawTarget = targetTypeArg == null ? "company" : targetTypeArg.trim().toLowerCase();
        int targetType = switch (rawTarget) {
            case "", "company", "0" -> 0;
            case "technician", "tech", "jis", "1" -> 1;
            default -> throw new IllegalArgumentException("targetType 只能是 company（0）或 technician（1），收到：" + targetTypeArg);
        };

        Integer orderOrgId = OrderSimulation.intOrNull(order.get("caseToOrgId"));
        String orderOrgName = OrderSimulation.str(order.get("caseToOrgName"));
        int targetOrgId;
        String targetOrgName;
        if (targetType == 1) {
            if (orderOrgId == null || orderOrgId <= 0) {
                throw new IllegalStateException("订单 " + id + " 尚无救援公司，不能按「技师」追加救援");
            }
            targetOrgId = orderOrgId;
            targetOrgName = orderOrgName;
        } else if (companyArg != null && !companyArg.isBlank()) {
            OrderDispatch.Company c = dispatch.resolveCompany(companyArg.trim());
            targetOrgId = c.id();
            targetOrgName = c.name();
        } else if (orderOrgId != null && orderOrgId > 0) {
            targetOrgId = orderOrgId;
            targetOrgName = orderOrgName;
        } else {
            throw new IllegalArgumentException("订单 " + id + " 当前没有救援公司，请指定要追加给哪家救援公司（company）");
        }
        return new AddRescuePlan(id, statusName, targetType, targetOrgId, targetOrgName);
    }

    public Map<String, Object> runAddRescue(AddRescuePlan plan) {
        String path = "/api/rms/additionRescueProcess?caseId=" + plan.caseId()
                + "&targetType=" + plan.targetType()
                + "&caseToOrgId=" + plan.caseToOrgId();
        ApiResponse<Map<String, Object>> res = caller.call("追加救援",
                token -> getExternal(path, token, "追加救援"));
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? "追加救援无响应" : res.getMsg());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("targetType", plan.targetType());
        out.put("caseToOrgId", plan.caseToOrgId());
        out.put("done", "追加救援已提交（目标：" + (plan.targetType() == 0 ? "救援公司" : "技师")
                + " " + (plan.caseToOrgName().isBlank() ? plan.caseToOrgId() : plan.caseToOrgName()) + "）");
        log.info("[agent] 追加救援 caseId={} targetType={} org={}", plan.caseId(), plan.targetType(), plan.caseToOrgId());
        return out;
    }

    // ═══════════════════════════════════════════════════════════════
    // 5. 修改救援地点 / 拖车目的地
    // ═══════════════════════════════════════════════════════════════

    public enum AddressTarget { RESCUE, DESTINATION }

    public record AddressPlan(String caseId, String statusName, AddressTarget target,
                              String oldAddress, String newAddress, String lon, String lat,
                              String provinceCode, String cityCode, String countyCode,
                              String userName, String userPhone, String vehNo, PlatformAccounts.Pick cs) {

        public String title() {
            return (target == AddressTarget.RESCUE ? "修改救援地点 " : "修改拖车目的地 ") + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "）");
            String kind = target == AddressTarget.RESCUE ? "救援地点" : "拖车目的地";
            lines.add("· 原" + kind + "：" + (oldAddress.isBlank() ? "无" : oldAddress));
            lines.add("· 新" + kind + "：" + newAddress);
            lines.add("· 坐标：" + lon + ", " + lat + "（区县编码 " + countyCode + "）");
            lines.add(target == AddressTarget.RESCUE
                    ? "· 调用 order/updateRescueBaseInfo（" + csText(cs) + "）"
                    : "· 调用 rms/updateRescueBaseDestAddressForWeb（" + csText(cs) + "）");
            csNote(lines, cs);
            return String.join("\n", lines);
        }
    }

    public AddressPlan planAddress(String caseId, String targetArg, String addressArg,
                                   String lonArg, String latArg, String cityArg) {
        String id = requireCaseId(caseId);
        String rawTarget = targetArg == null ? "rescue" : targetArg.trim().toLowerCase();
        AddressTarget target = switch (rawTarget) {
            case "", "rescue", "origin", "pickup" -> AddressTarget.RESCUE;
            case "destination", "dest", "target" -> AddressTarget.DESTINATION;
            default -> throw new IllegalArgumentException("target 只能是 rescue（救援地点）或 destination（目的地），收到：" + targetArg);
        };

        Map<String, Object> order = queryOrderOrThrow(id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        if (status == 36 || status == 38 || status == 40) {
            throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，不能修改地址");
        }
        if (target == AddressTarget.RESCUE && status != 0 && status != 10 && status != 20 && status != 22) {
            throw new IllegalStateException("订单 " + id + " 当前是「" + statusName + "」（" + status
                    + "），平台仅允许在未派单/已派单/已签收/已调度未签收（0/10/20/22）时修改救援地点");
        }

        boolean hasCoords = lonArg != null && !lonArg.isBlank() && latArg != null && !latArg.isBlank();
        boolean hasAddr = addressArg != null && !addressArg.isBlank();
        if (!hasCoords && !hasAddr) {
            throw new IllegalArgumentException("请提供新地址（address）或经纬度（lon/lat）");
        }

        String lon;
        String lat;
        String resolvedAddr;
        String adcode;
        if (hasCoords) {
            AmapService.Point pt = OrderSimulation.point(lonArg, latArg);
            if (pt == null) throw new IllegalArgumentException("经纬度格式不对：" + lonArg + ", " + latArg);
            lon = pt.lon();
            lat = pt.lat();
            AmapService.Geo geo = amap.configured() ? amap.regeoDetail(pt) : null;
            resolvedAddr = hasAddr ? addressArg.trim() : (geo == null ? "" : geo.address());
            adcode = geo == null ? "" : geo.adcode();
            if (resolvedAddr.isBlank()) {
                throw new IllegalStateException("只给了经纬度但逆地理没查到地址，请同时提供中文地址");
            }
            if (adcode.isBlank()) {
                adcode = target == AddressTarget.RESCUE
                        ? OrderSimulation.str(order.get("rescueCountyCode"))
                        : OrderSimulation.str(order.get("destCountyCode"));
            }
        } else {
            if (!amap.configured()) {
                throw new IllegalStateException("未配置高德 Web 服务 key（AMAP_SERVICE_KEY），无法按地址解析经纬度；可以直接提供 lon/lat");
            }
            String cityHint = cityArg != null && !cityArg.isBlank()
                    ? cityArg.trim()
                    : OrderSimulation.str(order.get("rescueCityName"));
            AmapService.Located loc = amap.geocode(addressArg.trim(), cityHint);
            if (loc == null) {
                throw new IllegalArgumentException("高德地图找不到地址「" + addressArg.trim() + "」，请写得更具体一些（带城市/区县名）");
            }
            lon = loc.point().lon();
            lat = loc.point().lat();
            resolvedAddr = loc.address();
            adcode = loc.adcode();
            if (adcode == null || adcode.length() < 6) {
                AmapService.Geo geo = amap.regeoDetail(loc.point());
                if (geo != null && geo.adcode() != null && !geo.adcode().isBlank()) adcode = geo.adcode();
            }
        }

        if (adcode == null || adcode.length() < 6) {
            throw new IllegalStateException("无法解析出 6 位区县行政编码（adcode），请把地址写完整到区县");
        }
        String provinceCode = adcode.substring(0, 2) + "0000";
        String cityCode = adcode.substring(0, 4) + "00";
        String oldAddr = target == AddressTarget.RESCUE
                ? fullRescueAddress(order)
                : firstNonBlank(OrderSimulation.str(order.get("expdestAddress")), OrderSimulation.str(order.get("destAddress")));

        return new AddressPlan(id, statusName, target, oldAddr, resolvedAddr, lon, lat,
                provinceCode, cityCode, adcode,
                OrderSimulation.str(order.get("userName")),
                OrderSimulation.str(order.get("userPhone")),
                OrderSimulation.str(order.get("vehNo")),
                pickCs(PlatformAccounts.address()));
    }

    public Map<String, Object> runAddress(AddressPlan plan) {
        String path;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("caseId", plan.caseId());
        if (plan.target() == AddressTarget.RESCUE) {
            path = "/api/order/updateRescueBaseInfo";
            if (!plan.userName().isBlank()) body.put("userName", plan.userName());
            if (!plan.userPhone().isBlank()) body.put("userPhone", plan.userPhone());
            if (!plan.vehNo().isBlank()) body.put("vehNo", plan.vehNo());
            body.put("rescueLon", plan.lon());
            body.put("rescueLat", plan.lat());
            body.put("rescueAddress", plan.newAddress());
            body.put("rescueCountyCode", plan.countyCode());
        } else {
            path = "/api/rms/updateRescueBaseDestAddressForWeb";
            body.put("destLon", plan.lon());
            body.put("destLat", plan.lat());
            body.put("destAddress", plan.newAddress());
            body.put("destProvinceCode", plan.provinceCode());
            body.put("destCityCode", plan.cityCode());
            body.put("destCountyCode", plan.countyCode());
        }

        String label = plan.target() == AddressTarget.RESCUE ? "修改救援地点" : "修改拖车目的地";
        ApiResponse<Map<String, Object>> res = postWithCsAutoBind(acct(plan.cs()), label, path, plan.caseId(), body);
        if (res == null || res.getCode() != 200) {
            throw new IllegalStateException(res == null ? label + "无响应" : res.getMsg());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", plan.caseId());
        out.put("target", plan.target().name().toLowerCase());
        out.put("address", plan.newAddress());
        out.put("lon", plan.lon());
        out.put("lat", plan.lat());
        String after = readOrderField(plan.caseId(),
                plan.target() == AddressTarget.RESCUE ? "rescueAddress" : "expdestAddress");
        if (after != null && !after.isBlank()) out.put("platformAddress", after);
        out.put("done", "已" + label + "为「" + plan.newAddress() + "」");
        log.info("[agent] {} caseId={} -> {} ({},{})", label, plan.caseId(), plan.newAddress(), plan.lon(), plan.lat());
        return out;
    }

    private static String firstNonBlank(String a, String b) {
        return (a != null && !a.isBlank()) ? a : (b == null ? "" : b);
    }

    // ═══════════════════════════════════════════════════════════════
    // 公共工具
    // ═══════════════════════════════════════════════════════════════

    static boolean isPiccOrder(Map<String, Object> order) {
        Integer fromFlag = OrderSimulation.intOrNull(order.get("caseFromFlag"));
        if (fromFlag != null && fromFlag == PICC_FROM_FLAG) return true;
        Integer fromOrgId = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
        return fromOrgId != null && PICC_ORG_IDS.contains(fromOrgId);
    }

    static String normalizeDateTime(String raw, boolean mustBeFuture) {
        if (raw == null || raw.isBlank()) {
            return PlatformTime.now().format(DT_SEC);
        }
        String s = raw.trim().replace('T', ' ');
        LocalDateTime dt;
        try {
            dt = s.length() == 16 ? LocalDateTime.parse(s, DT_MIN) : LocalDateTime.parse(s, DT_SEC);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("时间格式不对「" + raw + "」，需要 yyyy-MM-dd HH:mm 或 yyyy-MM-dd HH:mm:ss");
        }
        if (mustBeFuture && !dt.isAfter(PlatformTime.now())) {
            throw new IllegalArgumentException("预约时间必须晚于当前时间（" + PlatformTime.now().format(DT_MIN) + "）");
        }
        return dt.format(DT_SEC);
    }

    static String fullRescueAddress(Map<String, Object> order) {
        String addr = OrderSimulation.str(order.get("rescueAddress"));
        String p = OrderSimulation.str(order.get("rescueProvinceName"));
        String c = OrderSimulation.str(order.get("rescueCityName"));
        String d = OrderSimulation.str(order.get("rescueCountyName"));
        if (addr.isBlank()) return "";
        if (!p.isBlank() && addr.startsWith(p)) return addr;
        return p + c + d + addr;
    }

    private static String requireCaseId(String caseId) {
        String id = caseId == null ? "" : caseId.trim();
        if (!id.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + caseId);
        return id;
    }

    private Map<String, Object> queryOrderOrThrow(String caseId) {
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);
        return order;
    }

    private String readOrderField(String caseId, String field) {
        try {
            Map<String, Object> o = OrderSimulation.unwrap(orders.queryOrder(caseId), "回查订单");
            return o == null ? null : OrderSimulation.str(o.get(field));
        } catch (RuntimeException e) {
            return null;
        }
    }

    record TaskRow(String taskId, int taskStatus, String techName, Integer allowDispatcherArrive) {
    }

    @SuppressWarnings("unchecked")
    TaskRow activeTask(String caseId) {
        ApiResponse<Object> resp = orders.queryRescueTaskListByCaseId(caseId);
        if (resp == null || resp.getCode() != 200) return null;
        for (Object item : RescueAgentTools.rowsOf(resp.getData())) {
            if (!(item instanceof Map<?, ?> t)) continue;
            Integer stObj = OrderSimulation.intOrNull(t.get("taskStatus"));
            int st = stObj == null ? -1 : stObj;
            if (st == 40 || st == 44) continue;
            String taskId = OrderSimulation.str(t.get("taskId"));
            if (taskId.isBlank()) continue;
            return new TaskRow(taskId, st, OrderSimulation.str(t.get("dispatchJisName")),
                    OrderSimulation.intOrNull(t.get("allowDispatcherArrive")));
        }
        return null;
    }

    private ApiResponse<Map<String, Object>> postWithCsAutoBind(ExternalAuthController.Account account, String label, String path,
                                                                String caseId, Map<String, Object> body) {
        ApiResponse<Map<String, Object>> first = PlatformAccounts.call(caller, account, label,
                token -> postExternal(path, body, token, label));
        if (first != null && first.getCode() == 200) return first;
        String msg = first == null ? "" : String.valueOf(first.getMsg());
        if (msg.contains("绑定") || msg.contains("认领")) {
            log.info("[agent] {} 提示未绑定案件 {}，先自动绑定后重试", label, caseId);
            PlatformAccounts.call(caller, account, "绑定案件",
                    token -> postExternal("/api/cdms/customerService/bindCase", Map.of("caseId", caseId), token, "绑定案件"));
            return PlatformAccounts.call(caller, account, label, token -> postExternal(path, body, token, label));
        }
        return first;
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> postExternal(String path, Object body, String token, String label) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
        return checkResponse(resp.getBody(), label);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> getExternal(String path, String token, String label) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("esb-token", token);
        ResponseEntity<Map> resp = http.exchange(baseUrl + path, HttpMethod.GET, new HttpEntity<>(headers), Map.class);
        return checkResponse(resp.getBody(), label);
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<Map<String, Object>> checkResponse(Map<?, ?> body, String label) {
        if (body == null) return ApiResponse.fail(label + "：外部接口无响应");
        if (!ExternalRetCode.isSuccess(body.get("retCode"))) {
            return ApiResponse.fail(label + "失败：[" + body.get("retCode") + "] " + body.get("retMsg"));
        }
        return ApiResponse.ok((Map<String, Object>) body);
    }
}
