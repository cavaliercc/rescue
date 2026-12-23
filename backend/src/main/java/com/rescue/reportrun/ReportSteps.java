package com.rescue.reportrun;

import com.rescue.agent.OrderClosing;
import com.rescue.agent.OrderCreation;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.entity.ReportCategory;
import com.rescue.entity.ReportRecord;
import com.rescue.entity.ReportScene;
import com.rescue.reportrun.ReportRun.Detail;
import com.rescue.reportrun.ReportRun.Pick;
import com.rescue.reportrun.ReportRun.Source;
import com.rescue.service.ProblemReportRecordService;
import com.rescue.service.ReportSceneService;
import com.rescue.service.ReportSimulationService;
import com.rescue.service.RescueCaseService;
import com.rescue.service.TaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 报备运行里要碰平台的几步（建单在 {@link TrialOrder}）。只管做和说清结果，状态和存库归 {@link ReportRunService} */
@Component
@RequiredArgsConstructor
public class ReportSteps {

    /** 建单备注：平台原样存着，取消时靠它认出是不是这两个页面建的单 */
    static final Map<String, String> REMARKS = Map.of(ReportRun.CASES, "报备用例批量自动建单", ReportRun.ADD, "新增报备自动建单");

    private final RescueCaseService rescueCases;
    private final ExternalAuthController auth;
    private final ReportSceneService scenes;
    private final ReportSimulationService simulations;
    private final ProblemReportRecordService platform;
    private final ExternalOrderController orders;
    private final OrderClosing closing;
    private final TaskService tasks;

    /** 派给救援公司（已经派过的再派一次没有影响）；成功返回 null，否则返回原因 */
    String assign(String caseId, int rescueOrgId) {
        try {
            try {
                rescueCases.agentAssign(caseId, rescueOrgId, auth.getCachedToken());
            } catch (RuntimeException e) {
                if (!OrderCreation.looksLikeTokenProblem(e.getMessage())) throw e;
                rescueCases.agentAssign(caseId, rescueOrgId, auth.getCachedToken(true));
            }
            return null;
        } catch (RuntimeException e) {
            // 没收到回答（超时、重启前刚派过）不等于没派成，看一眼订单现在归谁
            return belongsTo(caseId, rescueOrgId) ? null : String.valueOf(e.getMessage());
        }
    }

    private boolean belongsTo(String caseId, int rescueOrgId) {
        try {
            Map<String, Object> order = orders.queryOrder(caseId).getData();
            return order != null && String.valueOf(rescueOrgId).equals(text(order.get("caseToOrgId")))
                    && Set.of("10", "20", "22", "25").contains(text(order.get("caseStatus")));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ── 报备 ────────────────────────────────────────────────────

    /** 本地场景按「一级 / 二级 / 场景」名字定位——模拟报备跑的是本地场景，平台编号由 {@link ProblemReportRecordService} 再按名字匹配 */
    Map<List<String>, Long> sceneIndex() {
        Map<Long, ReportCategory> cats = scenes.listCategories().stream().collect(Collectors.toMap(ReportCategory::getId, Function.identity()));
        Map<List<String>, Long> index = new HashMap<>();
        for (ReportScene s : scenes.listScenes()) {
            ReportCategory second = cats.get(s.getCategoryId());
            ReportCategory first = second == null || second.getParentId() == null ? null : cats.get(second.getParentId());
            index.put(List.of(first == null ? "" : first.getName(), second == null ? "" : second.getName(), s.getName()), s.getId());
        }
        return index;
    }

    /**
     * 新增报备：这一单要报哪些。指定了场景，每个至少报一次，条数更多才轮流补；没指定就从平台对这个来源适用的场景里随机。
     * 每轮打乱后依次取，场景不够时会重复（平台大多只给 1~2 个场景）。
     */
    List<Detail> plan(ReportRun run, Source src) {
        List<Pick> pool = run.getPicks().isEmpty()
                ? platform.catalog(src.getOrgId(), src.getRescueType()).scenes().stream()
                        .map(s -> new Pick(s.categoryName(), s.sceneName(), s.hasBranch() ? s.typeDesc() : "无客户分支")).toList()
                : run.getPicks();
        int n = run.getPicks().isEmpty() ? run.getCount() : Math.max(run.getCount(), pool.size());
        List<Detail> out = new ArrayList<>();
        while (!pool.isEmpty() && out.size() < n) {
            List<Pick> round = new ArrayList<>(pool);
            Collections.shuffle(round);
            for (Pick p : round.subList(0, Math.min(round.size(), n - out.size()))) {
                Detail d = new Detail();
                d.setFirst(p.first());
                d.setScene(p.scene());
                d.setInputType(p.typeDesc());
                out.add(d);
            }
        }
        return out;
    }

    /** {@code unreachable}：不是平台不收这一条，是平台连不上 / 登录不了，后面的多半也一样 */
    record Reported(String state, String localResult, String platformResult, boolean unreachable) {
    }

    Reported report(ReportRun run, Source src, Detail d, Map<List<String>, Long> index) {
        try {
            if (ReportRun.ADD.equals(run.getKind())) return submit(run, src, d);
            Long sceneId = index.get(List.of(d.getFirst(), d.getSecond(), d.getScene()));
            if (sceneId == null) return new Reported(ReportRun.SKIP, "跳过：本地没有这个场景", "", false);
            ReportSimulationService.SimulateRequest q = new ReportSimulationService.SimulateRequest();
            q.setCaseId(src.getCaseId());
            q.setSceneId(sceneId);
            q.setTriggerStage("manual");
            q.setSyncPlatform(run.isSyncPlatform());
            q.setCaseFromOrgId(src.getOrgId());
            q.setRescueType(src.getRescueType());
            q.setRescueCategoryName(src.getCategoryName());
            q.setVehNo(src.getVehNo());
            ReportRecord rec = simulations.simulate(q);
            String result = text(rec.getPlatformResult());
            return new Reported(result.isEmpty() || submitted(result) ? ReportRun.OK : ReportRun.FAIL,
                    "已模拟 #" + rec.getId() + "：" + text(rec.getSystemReply()), result, unreachable(result));
        } catch (RuntimeException e) {
            return new Reported(ReportRun.FAIL, "失败：" + e.getMessage(), "", false);
        }
    }

    /** 新增报备不经本地场景，直接按平台的分类 / 场景名提交 */
    private Reported submit(ReportRun run, Source src, Detail d) {
        ProblemReportRecordService.Submission sub = new ProblemReportRecordService.Submission();
        sub.setCaseId(src.getCaseId());
        sub.setCompanyId(src.getOrgId());
        sub.setRescueType(src.getRescueType());
        sub.setFirstName(d.getFirst());
        sub.setSceneName(d.getScene());
        sub.setScenePath(d.getFirst() + " / " + d.getScene());
        sub.setRemark(run.getRemark());
        String result = platform.submit(sub);
        return new Reported(submitted(result) ? ReportRun.OK : ReportRun.FAIL, "", result, unreachable(result));
    }

    static boolean submitted(String platformResult) {
        return platformResult.startsWith("已提交");
    }

    /** {@code ExternalCaller} 自己给的原因：平台明确拒绝的写成「失败 [编号] …」，不算 */
    private static boolean unreachable(String result) {
        return result.startsWith("失败：") && (result.contains("外部服务") || result.contains("token") || result.contains("提交平台报备"));
    }

    // ── 取消测试单 ──────────────────────────────────────────────

    record Cancelled(String state, String result) {
    }

    /** 取消一张测试单（客服账号）；已经结束的、不是这两个页面建的、本系统正在模拟的都不动 */
    Cancelled cancel(String caseId) {
        if (!caseId.matches("\\d{6,20}")) return new Cancelled(ReportRun.FAIL, "订单号格式不对");
        try {
            ApiResponse<Map<String, Object>> r = orders.queryOrder(caseId);
            if (r.getCode() != 200 || r.getData() == null) return new Cancelled(ReportRun.FAIL, "查不到这一单：" + r.getMsg());
            Map<String, Object> order = r.getData();
            String status = text(order.get("caseStatus"));
            if ("40".equals(status)) return new Cancelled(ReportRun.OK, "之前已经取消了");
            if ("36".equals(status) || "38".equals(status)) {
                return new Cancelled(ReportRun.SKIP, "已经是「" + text(order.get("caseStatusName")) + "」，不用取消");
            }
            // 上传的表里可能填着别的单号，备注对不上就不能动。平台会在备注前面加「自费救援，未付款；」这类字
            String remark = text(order.get("remark"));
            if (REMARKS.values().stream().noneMatch(remark::contains)) {
                return new Cancelled(ReportRun.SKIP, "备注看不出是这里建的测试单，没有取消");
            }
            if (!tasks.activeTaskIds(caseId, null).isEmpty()) {
                return new Cancelled(ReportRun.SKIP, "本系统正在模拟这一单，先停掉模拟再取消");
            }
            List<?> done = closing.cancelNow(caseId, order, "报备测试单取消");
            String after = done.isEmpty() ? "" : text(done.get(done.size() - 1));
            if (after.startsWith("平台现在是") && !after.contains("（40）")) {
                return new Cancelled(ReportRun.FAIL, "平台回了成功，但" + after);
            }
            return new Cancelled(ReportRun.OK, "已取消");
        } catch (RuntimeException e) {
            return new Cancelled(ReportRun.FAIL, String.valueOf(e.getMessage()));
        }
    }

    private static String text(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
