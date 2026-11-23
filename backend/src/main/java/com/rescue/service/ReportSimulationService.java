package com.rescue.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.rescue.entity.ReportRecord;
import com.rescue.entity.ReportScene;
import com.rescue.entity.RescueTask;
import com.rescue.mapper.ReportRecordMapper;
import jakarta.annotation.PreDestroy;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 模拟一次供应商报备：按场景的录入类型生成供应商填的内容，然后按场景配置产出
 * 系统回复、报备客户信息（模板渲染）和客服沟通异常，落到 report_record。
 * 可选把这条报备**真的**提交到平台——走 {@link ProblemReportRecordService}
 * （`problemReport/record/add`，平台自己的问题报备记录）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportSimulationService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ReportSceneService sceneService;
    private final ReportRecordMapper recordMapper;
    private final ProblemReportRecordService platformRecordService;

    private final Random random = new Random();

    /** 同步平台是网络调用，别占上报调度线程 */
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "report-simulate");
        t.setDaemon(true);
        return t;
    });

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }

    /** 一次模拟报备的输入 */
    @Data
    public static class SimulateRequest {
        private String taskId;
        private String caseId;
        private String workId;
        private Long sceneId;
        private String triggerStage;
        /** 供应商填的说明文字，空则自动生成 */
        private String remark;
        /** 预约时间 / 金额等录入值，空则自动生成 */
        private String inputValue;
        /** 补贴类：补贴子类型 / 预估里程，空则同步平台时随机 */
        private Integer subType;
        private Double mile;
        private Boolean syncPlatform;
        /** 同步平台时用的 token（技师 App token 或坐席 token），空则用缓存的坐席 token */
        private String token;
        private String vehNo;
        private String jisName;
        private String rescueCategoryName;
        private Integer caseFromOrgId;
        private Integer rescueType;
    }

    public static SimulateRequest fromTask(RescueTask task, String stage) {
        SimulateRequest r = new SimulateRequest();
        r.setTaskId(task.getTaskId());
        r.setCaseId(task.getCaseId());
        r.setWorkId(task.getWorkId());
        r.setSceneId(task.getReportSceneId());
        r.setTriggerStage(stage);
        r.setRemark(task.getReportRemark());
        r.setInputValue(task.getReportInputValue());
        r.setSubType(task.getReportSubType());
        r.setMile(task.getReportMile());
        r.setSyncPlatform(task.getReportSyncPlatform());
        r.setToken(task.getEsbToken());
        r.setVehNo(task.getVehNo());
        r.setJisName(task.getJisName());
        r.setRescueCategoryName(task.getRescueCategoryName());
        r.setCaseFromOrgId(task.getCompanyId());
        r.setRescueType(task.getRescueType());
        return r;
    }

    public void simulateAsync(SimulateRequest req, java.util.function.Consumer<ReportRecord> onDone) {
        executor.submit(() -> {
            try {
                ReportRecord rec = simulate(req);
                if (onDone != null) onDone.accept(rec);
            } catch (Exception e) {
                log.error("[report] 模拟报备失败 caseId={}: {}", req.getCaseId(), e.getMessage());
            }
        });
    }

    public ReportRecord simulate(SimulateRequest req) {
        ReportScene scene = sceneService.getScene(req.getSceneId());
        if (scene == null) throw new IllegalArgumentException("报备场景不存在: " + req.getSceneId());
        if (req.getCaseId() == null || req.getCaseId().isBlank()) throw new IllegalArgumentException("缺少订单号");
        // 指定的是场景，实际规则按这单的来源 / 服务类型落到同名场景的某条客户分支上
        ReportScene branch = sceneService.resolveBranch(scene, req.getCaseFromOrgId(), req.getRescueType());
        String branchName = branch != null ? ReportSceneService.branchName(branch) : "本地无适用分支";
        if (branch != null) scene = branch;

        String inputType = scene.getInputType() == null ? ReportSceneService.INPUT_NONE : scene.getInputType();
        String inputValue = blank(req.getInputValue()) ? generateInput(inputType) : req.getInputValue();
        String remark = buildRemark(scene, inputType, inputValue, req.getRemark());

        ReportRecord rec = new ReportRecord();
        rec.setTaskId(req.getTaskId());
        rec.setCaseId(req.getCaseId());
        rec.setWorkId(req.getWorkId());
        rec.setSceneId(scene.getId());
        rec.setScenePath(sceneService.scenePath(scene));
        rec.setBranchName(branchName);
        rec.setTriggerStage(req.getTriggerStage() == null ? "manual" : req.getTriggerStage());
        rec.setInputType(inputType);
        rec.setInputValue(inputValue);
        rec.setRemark(remark);
        rec.setSystemReply(blank(scene.getSystemReply()) ? ReportSceneService.DEFAULT_REPLY : scene.getSystemReply());
        rec.setVehNo(req.getVehNo());
        rec.setJisName(req.getJisName());
        rec.setRescueCategoryName(req.getRescueCategoryName());
        rec.setCaseFromOrgId(req.getCaseFromOrgId());
        rec.setRescueType(req.getRescueType());

        boolean notify = Boolean.TRUE.equals(scene.getNotifyCustomer());
        rec.setNotifyCustomer(notify);
        if (notify) {
            String tpl = blank(scene.getCustomerTemplate()) ? ReportSceneService.DEFAULT_CUSTOMER_TEMPLATE : scene.getCustomerTemplate();
            rec.setCustomerMessage(render(tpl, req, scene, remark, inputValue, rec.getScenePath()));
        }

        boolean cs = Boolean.TRUE.equals(scene.getCsIntervene());
        rec.setCsIntervene(cs);
        if (cs) {
            rec.setCsAbnormal("客服沟通异常｜" + rec.getScenePath() + "｜订单 " + req.getCaseId()
                    + (blank(req.getVehNo()) ? "" : "｜车牌 " + req.getVehNo())
                    + "｜供应商报备：" + remark);
            rec.setStatus("cs_pending");
        } else {
            rec.setStatus("recorded");
        }

        boolean sync = Boolean.TRUE.equals(req.getSyncPlatform());
        rec.setPlatformSync(sync);
        if (sync) {
            ProblemReportRecordService.SubmitResult res = submitToPlatform(req, scene, remark, inputValue);
            rec.setPlatformResult(res.summary());
            Map<String, Object> cr = res.customerRecord();
            if (cr != null) {
                rec.setCustomerRecordId(str(cr.get("recordId")));
                rec.setCustomerSendStatus(str(cr.get("sendStatusDesc")));
                rec.setCustomerSendMsg(str(cr.get("sendMsg")));
            }
        }

        rec.setCreatedAt(LocalDateTime.now());
        recordMapper.insert(rec);
        log.info("[report] caseId={} 场景「{}」 回复「{}」 报备客户={} 客服介入={} 平台={}",
                req.getCaseId(), rec.getScenePath(), rec.getSystemReply(), notify, cs, rec.getPlatformResult());
        return rec;
    }

    // ── 记录查询 / 处理 ─────────────────────────────────────────

    public Map<String, Object> listRecords(String caseId, String status, String customer, int page, int limit) {
        long total = recordMapper.selectCount(recordFilter(caseId, status, customer));
        // PostgreSQL 不接受 COUNT 带 ORDER BY，排序和分页只加在取列表的那条上
        LambdaQueryWrapper<ReportRecord> q = recordFilter(caseId, status, customer);
        q.orderByDesc(ReportRecord::getId)
                .last("LIMIT " + Math.max(1, limit) + " OFFSET " + Math.max(0, (page - 1) * limit));
        List<ReportRecord> list = recordMapper.selectList(q);
        return Map.of("total", total, "list", list);
    }

    /** customer：yes = 本地规则要报备客户 或 平台生成了反馈客户记录；no = 两边都没有 */
    private LambdaQueryWrapper<ReportRecord> recordFilter(String caseId, String status, String customer) {
        LambdaQueryWrapper<ReportRecord> q = new LambdaQueryWrapper<>();
        if (!blank(caseId)) q.like(ReportRecord::getCaseId, caseId.trim());
        if (!blank(status)) q.eq(ReportRecord::getStatus, status);
        if ("yes".equals(customer)) {
            q.and(w -> w.eq(ReportRecord::getNotifyCustomer, true).or().isNotNull(ReportRecord::getCustomerRecordId));
        } else if ("no".equals(customer)) {
            q.and(w -> w.and(x -> x.isNull(ReportRecord::getNotifyCustomer).or().eq(ReportRecord::getNotifyCustomer, false))
                    .isNull(ReportRecord::getCustomerRecordId));
        }
        return q;
    }

    public ReportRecord getRecord(Long id) {
        return recordMapper.selectById(id);
    }

    public ReportRecord markHandled(Long id) {
        ReportRecord rec = recordMapper.selectById(id);
        if (rec == null) throw new IllegalArgumentException("记录不存在");
        rec.setStatus("cs_handled");
        rec.setHandledAt(LocalDateTime.now());
        recordMapper.updateById(rec);
        return rec;
    }

    public void deleteRecord(Long id) {
        recordMapper.deleteById(id);
    }

    public long countPendingCs() {
        return recordMapper.selectCount(new LambdaQueryWrapper<ReportRecord>().eq(ReportRecord::getStatus, "cs_pending"));
    }

    // ── 内容生成 ────────────────────────────────────────────────

    /** 按录入类型随机一个供应商会填的值 */
    String generateInput(String inputType) {
        switch (inputType) {
            case ReportSceneService.INPUT_BOOK_TIME:
                return LocalDateTime.now().plusHours(1 + random.nextInt(24)).withMinute(random.nextBoolean() ? 0 : 30).format(FMT);
            case ReportSceneService.INPUT_SUBSIDY:
                return String.valueOf(50 + 50 * random.nextInt(6));          // 50 ~ 300
            case ReportSceneService.INPUT_CRANE_QUOTE:
                return String.valueOf(800 + 200 * random.nextInt(12));       // 800 ~ 3000
            case ReportSceneService.INPUT_TRAP_BARGAIN:
                return String.valueOf(200 + 100 * random.nextInt(7));        // 200 ~ 800
            default:
                return null;
        }
    }

    static String inputLabel(String inputType) {
        switch (inputType) {
            case ReportSceneService.INPUT_BOOK_TIME: return "预约时间";
            case ReportSceneService.INPUT_SUBSIDY: return "补贴";
            case ReportSceneService.INPUT_CRANE_QUOTE: return "吊车报价";
            case ReportSceneService.INPUT_TRAP_BARGAIN: return "困境议价";
            default: return "";
        }
    }

    /** 供应商提交的完整报备内容：录入值 + 说明文字 */
    private String buildRemark(ReportScene scene, String inputType, String inputValue, String userRemark) {
        String text = blank(userRemark) ? "【模拟报备】" + scene.getName() : userRemark.trim();
        String label = inputLabel(inputType);
        if (!label.isEmpty() && !blank(inputValue)) {
            boolean money = !ReportSceneService.INPUT_BOOK_TIME.equals(inputType);
            text = label + "：" + inputValue + (money ? "元" : "") + "；说明：" + text;
        }
        return text;
    }

    private String render(String tpl, SimulateRequest req, ReportScene scene, String remark, String inputValue, String scenePath) {
        String amount = ReportSceneService.INPUT_BOOK_TIME.equals(scene.getInputType()) ? "" : nvl(inputValue);
        String bookTime = ReportSceneService.INPUT_BOOK_TIME.equals(scene.getInputType()) ? nvl(inputValue) : "";
        return tpl
                .replace("{workId}", nvl(req.getWorkId()))
                .replace("{caseId}", nvl(req.getCaseId()))
                .replace("{vehNo}", nvl(req.getVehNo()))
                .replace("{category}", nvl(req.getRescueCategoryName()))
                .replace("{jisName}", nvl(req.getJisName()))
                .replace("{remark}", remark)
                .replace("{scene}", nvl(scene.getName()))
                .replace("{scenePath}", nvl(scenePath))
                .replace("{amount}", amount)
                .replace("{bookTime}", bookTime)
                .replace("{now}", LocalDateTime.now().format(FMT));
    }

    // ── 同步到平台 ──────────────────────────────────────────────

    /**
     * 把这条模拟报备真的提交到平台。老的值班记录接口
     * （`caseDuty/addCaseDutyInfoBySupply`）现在会回 `[-1] recordId不可空`，
     * 平台侧的供应商报备已经改成 `problemReport/record/add`，见 ProblemReportRecordService。
     * 失败只记结果，不影响本地模拟。
     */
    private ProblemReportRecordService.SubmitResult submitToPlatform(SimulateRequest req, ReportScene scene, String remark, String inputValue) {
        ProblemReportRecordService.Submission sub = new ProblemReportRecordService.Submission();
        sub.setCaseId(req.getCaseId());
        sub.setCompanyId(req.getCaseFromOrgId());
        sub.setRescueType(req.getRescueType());
        sub.setScenePath(sceneService.scenePath(scene));
        // 名字逐级传过去：场景名里可能带斜杠，拆路径字符串会把名字劈开
        com.rescue.entity.ReportCategory second = sceneService.getCategory(scene.getCategoryId());
        com.rescue.entity.ReportCategory first = second == null ? null : sceneService.getCategory(second.getParentId());
        sub.setSceneName(scene.getName());
        sub.setSecondName(second == null ? null : second.getName());
        sub.setFirstName(first == null ? null : first.getName());
        // 平台的预约时间 / 金额 / 里程各有自己的字段，remark 只放供应商填的说明；没填才用拼好的那句
        sub.setRemark(blank(req.getRemark()) ? remark : req.getRemark().trim());
        sub.setInputValue(inputValue);
        sub.setSubType(req.getSubType());
        sub.setMile(req.getMile());
        return platformRecordService.submitWithRecord(sub);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
