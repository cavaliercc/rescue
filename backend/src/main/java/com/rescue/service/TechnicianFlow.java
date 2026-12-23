package com.rescue.service;

import com.rescue.dto.rescue.TechnicianActionRequest;
import com.rescue.entity.RescueTask;
import com.rescue.util.PlatformTime;
import lombok.extern.slf4j.Slf4j;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.rescue.service.TaskContext.isH5;
import static com.rescue.service.TaskContext.isKefu;

/**
 * 自动技师流程：签收 → 到达 → 开始 → 完成（App / H5 / 客服介入三种通道），以及步骤之间的照片闸门和停止点。
 * 由 {@link TaskService} 建，它每报一个点就调一次 {@link #advanceTechnicianFlow}。
 */
@Slf4j
class TechnicianFlow {

    private final ExternalRescueApiService externalApi;
    private final H5RescueApiService h5Api;
    private final CaseFileService caseFileService;
    /** 步骤标志位变了：存库 */
    private final Consumer<TaskContext> saveProgress;
    /** 走成了一步（signed / arrived / started / completed）：该跑到点的报备和步骤钩子了 */
    private final BiConsumer<TaskContext, String> onStep;

    TechnicianFlow(ExternalRescueApiService externalApi, H5RescueApiService h5Api, CaseFileService caseFileService,
                   Consumer<TaskContext> saveProgress, BiConsumer<TaskContext, String> onStep) {
        this.externalApi = externalApi;
        this.h5Api = h5Api;
        this.caseFileService = caseFileService;
        this.saveProgress = saveProgress;
        this.onStep = onStep;
    }

    /** jis* 报错时回查平台是否已生效；单测里可以不设 */
    private StepLanded stepLanded;

    void setStepLanded(StepLanded stepLanded) {
        this.stepLanded = stepLanded;
    }

    /** 小鹏同组联动探测；单测里可以不设 */
    private XpengLink xpengLink;

    void setXpengLink(XpengLink xpengLink) {
        this.xpengLink = xpengLink;
    }

    /** KEFU 通道的技师步骤；单测里可以直接设 */
    private KefuIntervene kefu;

    void setKefu(KefuIntervene kefu) {
        this.kefu = kefu;
    }

    /** 非 H5 的技师动作：KEFU 通道走客服介入，APP 通道用技师自己的 App token */
    private Runnable techStep(TaskContext ctx, String step, Runnable app) {
        RescueTask e = ctx.getEntity();
        if (!isKefu(e)) return app;
        return () -> {
            if (kefu == null) throw new IllegalStateException("客服介入未启用");
            kefu.step(step, e.getCaseId(), e.getWorkId(), routeKm(ctx.getPoints()));
        };
    }

    /**
     * 小鹏同组联动（{@link XpengLink}）：签收 / 到达 / 开始之前看平台是不是已经替这单做了——做了就不再点（返回 true），
     * 该联动没联动就照常自己点；探测结果一步一行记进 link_note。不是这类单（没有 linkGroup）、H5 通道不查。
     */
    private boolean linkedAlready(TaskContext ctx, String jisStep) {
        RescueTask e = ctx.getEntity();
        if (xpengLink == null || isH5(e) || e.getLinkGroup() == null || e.getLinkGroup().isBlank()) return false;
        XpengLink.Step step = XpengLink.Step.of(jisStep);
        if (step == null) return false;
        XpengLink.Probe p = xpengLink.probe(step, e.getCaseId(), e.getWorkId(), e.getJisId(), e.getLinkGroup());
        if (p.note() != null) {
            String line = PlatformTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " " + p.note();
            e.setLinkNote(e.getLinkNote() == null || e.getLinkNote().isBlank() ? line : e.getLinkNote() + "\n" + line);
            log.info("[xpeng] {} caseId={} {}", jisStep, e.getCaseId(), p.note());
        }
        if (p.skip()) {
            ctx.setFlowError(null);
            saveProgress.accept(ctx);
        }
        return p.skip();
    }

    void triggerSign(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        Runnable action = isH5(e)
                ? () -> {
                    double[] p = currentLonLat(ctx);
                    h5Api.checkVerifyCode(e.getJisPhone(), ctx.getSno(), ctx.getVerifyCode(),
                            e.getCaseId(), e.getDeviceNumber(), resolveH5RescueCategory(ctx));
                    h5Api.checkDevice(e.getCaseId(), e.getDeviceNumber());
                    h5Api.jisSign(e.getH5Id(), e.getCaseId(), e.getJisName(), e.getJisPhone(), p[0], p[1]);
                }
                : techStep(ctx, "jisSign", () -> externalApi.technicianSign(e.getCaseId(), buildAutoActionRequest(ctx), e.getEsbToken()));
        if (linkedAlready(ctx, "jisSign") || tryWithRetry("jisSign", ctx, action)) {
            e.setSigned(true);
            saveProgress.accept(ctx);
            onStep.accept(ctx, "signed");
        }
    }

    private void triggerArrive(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        Runnable action = isH5(e)
                ? () -> {
                    double[] p = currentLonLat(ctx);
                    h5Api.checkDevice(e.getCaseId(), e.getDeviceNumber());
                    h5Api.jisArrive(e.getH5Id(), e.getCaseId(), e.getJisName(), p[0], p[1]);
                }
                : techStep(ctx, "jisArrive", () -> externalApi.technicianArrive(e.getCaseId(), buildAutoActionRequest(ctx), e.getEsbToken()));
        if (linkedAlready(ctx, "jisArrive") || tryWithRetry("jisArrive", ctx, action)) {
            e.setArrived(true);
            ctx.setArriveReportedCount(e.getCurrentPointIndex());
            saveProgress.accept(ctx);
            startStepPhotos(ctx, 2, 2, "到场照片");
            onStep.accept(ctx, "arrived");
        }
    }

    private void triggerStart(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        Runnable action = isH5(e)
                ? () -> {
                    double[] p = currentLonLat(ctx);
                    h5Api.checkDevice(e.getCaseId(), e.getDeviceNumber());
                    h5Api.jisStart(e.getH5Id(), e.getCaseId(), e.getJisName(), p[0], p[1]);
                }
                : techStep(ctx, "jisStart", () -> externalApi.technicianStart(e.getCaseId(), buildAutoActionRequest(ctx), e.getEsbToken()));
        if (linkedAlready(ctx, "jisStart") || tryWithRetry("jisStart", ctx, action)) {
            e.setStarted(true);
            saveProgress.accept(ctx);
            startStepPhotos(ctx, 3, 3, "施救照片");
            onStep.accept(ctx, "started");
        }
    }

    private void triggerComplete(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        Runnable action = isH5(e)
                ? () -> {
                    double[] p = currentLonLat(ctx);
                    h5Api.checkDevice(e.getCaseId(), e.getDeviceNumber());
                    h5Api.jisComplete(e.getH5Id(), e.getCaseId(), e.getJisName(), p[0], p[1], resolveH5RescueCategory(ctx));
                }
                : techStep(ctx, "jisComplete", () -> externalApi.technicianComplete(e.getCaseId(), buildAutoActionRequest(ctx), e.getEsbToken()));
        if (tryWithRetry("jisComplete", ctx, action)) {
            e.setCompleted(true);
            saveProgress.accept(ctx);
            // 技师 App 点完成后会把整段定位轨迹一次性传上去；H5 通道走技师 H5 页面、客服代点没有手机，都没有这一步
            if (!isH5(e) && !isKefu(e)) uploadAppTrack(ctx);
            onStep.accept(ctx, "completed");
        }
    }

    /** 完工整段轨迹：已上报的点按到达切两段，转 WGS-84、时间转北京时间，里程按轨迹累加；失败只记日志 */
    private void uploadAppTrack(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        try {
            int total = ctx.getPoints().size();
            int arrive = ctx.getArriveReportedCount() != null ? ctx.getArriveReportedCount()
                    : (int) Math.ceil(0.25 * total - 1e-9);
            AppTrack t = AppTrack.of(ctx.getLogs(), arrive, ZoneId.systemDefault());
            externalApi.uploadAppTrack(e.getCaseId(), e.getWorkId(), t.kilomiles(), t.signToArrive(), t.arriveToFinish(), e.getEsbToken());
            log.info("[auto] 完工轨迹已上传 caseId={} {} km，签收→到达 {} 点，到达→完成 {} 点",
                    e.getCaseId(), t.kilomiles(), t.signToArrive().size(), t.arriveToFinish().size());
        } catch (RuntimeException ex) {
            log.warn("[auto] 完工轨迹上传失败 caseId={}（不影响订单）: {}", e.getCaseId(), ex.getMessage());
        }
    }

    // ── 救援过程中传照片 ─────────────────────────────────────────

    /** 路线跑完后最多再等多久（照片传完 + 技师完成），超时就按已完成收尾 */
    private static final long END_WAIT_LIMIT_MS = 15 * 60 * 1000L;

    /**
     * 按进度推进技师动作。开了传照片时，上一步的照片没传完就先不点下一步，与技师 App（H5 app-signed.vue）一致：
     * 拍完第 1 步（到达里程照 / 到达现场照…）才能「到达」，到达后拍完第 2 步才能「开始」，
     * 开始后拍第 3 步（上板 / 施救），第 4 步起（目的地里程照 / 到达终点照 / 卸车 / 确认书…）拍完才能「救援完成」。
     * 所以第 1 步在到达点（25%）传、传完再点到达；第 4 步起在路线终点传、传完再点完成——照片的位置和时间都对得上。
     */
    void advanceTechnicianFlow(TaskContext ctx, double progress) {
        RescueTask entity = ctx.getEntity();
        if (!Boolean.TRUE.equals(entity.getAutoTechnicianFlow()) || ctx.getPoints().isEmpty()) return;
        if (heldByPhotos(ctx)) return;
        int limit = stepIndex(entity.getStopAfter());
        if (limit >= 2 && progress >= 0.25 && !Boolean.TRUE.equals(entity.getArrived())) {
            if (!ctx.isArrivePhotosQueued()) {
                ctx.setArrivePhotosQueued(true);
                startStepPhotos(ctx, 1, 1, "到达照片");
                if (heldByPhotos(ctx)) return;
            }
            triggerArrive(ctx);
            if (heldByPhotos(ctx)) return;
        }
        if (limit >= 3 && progress >= 0.50 && Boolean.TRUE.equals(entity.getArrived()) && !Boolean.TRUE.equals(entity.getStarted())) {
            triggerStart(ctx);
            if (heldByPhotos(ctx)) return;
        }
        if (limit >= 4 && progress >= 1.00 && Boolean.TRUE.equals(entity.getStarted()) && !Boolean.TRUE.equals(entity.getCompleted())) {
            if (!ctx.isFinishPhotosQueued()) {
                ctx.setFinishPhotosQueued(true);
                startStepPhotos(ctx, 4, Integer.MAX_VALUE, "完工照片");
                if (heldByPhotos(ctx)) return;
            }
            triggerComplete(ctx);
        }
    }

    /** 停止点：signed 1 / arrived 2 / started 3 / 其它（空、completed）4 = 走到完成 */
    static int stepIndex(String stopAfter) {
        if (stopAfter == null) return 4;
        return switch (stopAfter) {
            case "signed" -> 1;
            case "arrived" -> 2;
            case "started" -> 3;
            default -> 4;
        };
    }

    static String normalizeStopAfter(String v) {
        if (v == null) return null;
        String s = v.trim().toLowerCase();
        return switch (s) {
            case "signed", "arrived", "started" -> s;
            default -> null;
        };
    }

    /**
     * 设了停止点、且那一步已成功、它的照片也传完了：模拟到此为止。平台上订单就停在这一步，
     * 技师在平台上仍挂着这单（一位技师同时只能有一个执行中任务）
     */
    boolean stopPointReached(TaskContext ctx) {
        RescueTask e = ctx.getEntity();
        if (e.getStopAfter() == null || !Boolean.TRUE.equals(e.getAutoTechnicianFlow())) return false;
        boolean done = switch (stepIndex(e.getStopAfter())) {
            case 1 -> Boolean.TRUE.equals(e.getSigned());
            case 2 -> Boolean.TRUE.equals(e.getArrived());
            case 3 -> Boolean.TRUE.equals(e.getStarted());
            default -> false;
        };
        return done && photosIdle(ctx);
    }

    private static boolean photosIdle(TaskContext ctx) {
        Future<?> job = ctx.getPhotoJob();
        return job == null || job.isDone();
    }

    /** 照片还没传完，这一拍不往下走 */
    private static boolean heldByPhotos(TaskContext ctx) {
        boolean held = !photosIdle(ctx);
        ctx.setHeldByPhotos(held);
        return held;
    }

    /** 路线已跑完，但照片还在传（或传完还没来得及点完成）——任务先别结束 */
    boolean waitingForPhotos(TaskContext ctx) {
        RescueTask entity = ctx.getEntity();
        if (!Boolean.TRUE.equals(entity.getAutoTechnicianFlow()) || !Boolean.TRUE.equals(entity.getUploadPhotos())) return false;
        if (entity.getCurrentPointIndex() < ctx.getPoints().size()) return false;
        if (Boolean.TRUE.equals(entity.getCompleted())) return false;
        if (ctx.getEndWaitSince() == null) ctx.setEndWaitSince(System.currentTimeMillis());
        if (System.currentTimeMillis() - ctx.getEndWaitSince() > END_WAIT_LIMIT_MS) {
            log.warn("[photo] 任务 {} 跑完后等照片/完成超时，按已完成收尾", entity.getTaskId());
            return false;
        }
        // 不能看此刻照片传没传完：它可能刚好在「先不点完成」之后传完，那样就没有下一拍去点完成，单子停在救援中
        return ctx.isHeldByPhotos();
    }

    private void startStepPhotos(TaskContext ctx, int minStep, int maxStep, String label) {
        RescueTask entity = ctx.getEntity();
        // App 通道走技师 App 的 caseFile/appUploadSingleImage（失败兜底 H5），H5 通道走 uploadImageAndDrawWatermark
        // + from-where didisosJisH5；需要开了开关且拿到了救援任务号(workId)
        if (!Boolean.TRUE.equals(entity.getUploadPhotos()) || entity.getWorkId() == null) return;
        ctx.setPhotoMessage(label + "准备上传");
        ctx.setPhotoJob(caseFileService.uploadStepPhotosAsync(
                new CaseFileService.StepUpload(entity.getCaseId(), entity.getWorkId(), entity.getEsbToken(),
                        entity.getJisName(), minStep, maxStep, label, isH5(entity) ? entity.getH5Id() : null,
                        // 只有技师 App 通道带 operId 走 App 上传；客服代点（技师没 App 账号）仍按 H5 传
                        isH5(entity) || isKefu(entity) ? null : entity.getJisId()),
                () -> currentSpot(ctx),
                ctx::setPhotoMessage));
    }

    private CaseFileService.PhotoSpot currentSpot(TaskContext ctx) {
        List<TaskService.RoutePoint> pts = ctx.getPoints();
        int idx = Math.min(Math.max(0, ctx.getEntity().getCurrentPointIndex() - 1), pts.size() - 1);
        TaskService.RoutePoint p = pts.get(idx);
        return new CaseFileService.PhotoSpot(p.getLon(), p.getLat());
    }

    private boolean tryWithRetry(String name, TaskContext ctx, Runnable action) {
        String caseId = ctx.getEntity().getCaseId();
        String last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                action.run();
                log.info("[auto] {} 成功 caseId={} attempt={}", name, caseId, attempt);
                ctx.setFlowError(null);
                return true;
            } catch (RuntimeException e) {
                last = e.getMessage();
                log.warn("[auto] {} 失败 caseId={} attempt={}: {}", name, caseId, attempt, e.getMessage());
                // 报错不一定是没成：上一次请求可能平台已处理、只是回包丢了（重试会回「任务状态已变更」）
                if (!isH5(ctx.getEntity()) && stepLanded != null
                        && stepLanded.landed(name, caseId, ctx.getEntity().getWorkId())) {
                    log.info("[auto] {} 报错但平台上已生效，按成功处理 caseId={}", name, caseId);
                    ctx.setFlowError(null);
                    return true;
                }
            }
        }
        log.error("[auto] {} 重试后仍失败 caseId={}", name, caseId);
        ctx.setFlowError(name + " 失败：" + (last == null ? "未知原因" : last));
        return false;
    }

    private TechnicianActionRequest buildAutoActionRequest(TaskContext ctx) {
        RescueTask entity = ctx.getEntity();
        TechnicianActionRequest r = new TechnicianActionRequest();
        r.setTaskId(entity.getWorkId());
        r.setHandleUserId(entity.getJisId());
        r.setHandleUserName(entity.getJisName());
        if (entity.getCompanyId() != null) {
            r.setHandleOrgId(String.valueOf(entity.getCompanyId()));
            r.setCaseFromOrgId(entity.getCompanyId());
        }
        if (entity.getAppVersion() != null && !entity.getAppVersion().isEmpty()) {
            r.setAppVersion(entity.getAppVersion());
        }
        
        int idx = Math.max(0, entity.getCurrentPointIndex() - 1);
        if (!ctx.getPoints().isEmpty() && idx < ctx.getPoints().size()) {
            TaskService.RoutePoint p = ctx.getPoints().get(idx);
            try {
                r.setRescueRealAddressLon(Double.parseDouble(p.getLon()));
                r.setRescueRealAddressLat(Double.parseDouble(p.getLat()));
            } catch (NumberFormatException ignored) {}
        }
        return r;
    }

    /** 当前采样点的 [lon, lat]（double）；没有点时回退 [0,0] */
    private double[] currentLonLat(TaskContext ctx) {
        List<TaskService.RoutePoint> pts = ctx.getPoints();
        if (pts.isEmpty()) return new double[]{0, 0};
        int idx = Math.min(Math.max(0, ctx.getEntity().getCurrentPointIndex() - 1), pts.size() - 1);
        TaskService.RoutePoint p = pts.get(idx);
        try {
            return new double[]{Double.parseDouble(p.getLon()), Double.parseDouble(p.getLat())};
        } catch (NumberFormatException ex) {
            return new double[]{0, 0};
        }
    }

    /** H5 完成 / 验证码校验要带的救援项目（逗号串）；从 getOrderInfo 的 rescueCategoryList 取一次后缓存 */
    private String resolveH5RescueCategory(TaskContext ctx) {
        if (ctx.getH5RescueCategory() != null) return ctx.getH5RescueCategory();
        String result = "1";
        try {
            Map<String, Object> info = h5Api.getOrderInfo(ctx.getEntity().getH5Id());
            Object list = info.get("rescueCategoryList");
            if (list instanceof List<?> l && !l.isEmpty()) {
                result = l.stream().map(String::valueOf).collect(Collectors.joining(","));
            }
        } catch (RuntimeException ex) {
            log.warn("H5 取 rescueCategory 失败 caseId={}，用默认 1: {}", ctx.getEntity().getCaseId(), ex.getMessage());
        }
        ctx.setH5RescueCategory(result);
        return result;
    }

    /** 路线折线长度（km）；坐标解析不了的点跳过 */
    static double routeKm(List<TaskService.RoutePoint> pts) {
        if (pts == null) return 0;
        double km = 0;
        double[] prev = null;
        for (TaskService.RoutePoint p : pts) {
            double[] cur;
            try {
                cur = new double[]{Double.parseDouble(p.getLon()), Double.parseDouble(p.getLat())};
            } catch (RuntimeException ex) {
                continue;
            }
            if (prev != null) {
                double dLat = Math.toRadians(cur[1] - prev[1]);
                double dLon = Math.toRadians(cur[0] - prev[0]);
                double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(prev[1])) * Math.cos(Math.toRadians(cur[1]))
                        * Math.sin(dLon / 2) * Math.sin(dLon / 2);
                km += 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
            }
            prev = cur;
        }
        return km;
    }
}
