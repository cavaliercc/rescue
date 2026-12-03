package com.rescue.service;

import com.rescue.controller.ExternalAuthController;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 没有技师 App 账号时，用客服账号（{@code external.rescue.cs-auth.*}，kefugm@1000）的「调度介入」代点技师四步。
 * 令牌失效（-999 / 401 / token）时强刷一次再试。
 * <p>
 * 平台对介入有两处额外要求（照平台前端 v3.0 {@code intervene-modal.vue}）：
 * <ul>
 *   <li>人保系订单的到达要先有现场照：平台回「没有现场照片…」时先 {@link CaseFileService#uploadLiveImage} 补一张，
 *       等 3 秒（前端也是这样，让照片先发甲方）再带上拍照时间 / 到达地点重点一次；</li>
 *   <li>代驾单（rescueType=9）的完成要带代驾里程 {@code transferVehicleGpsKm}，取模拟路线的里程。</li>
 * </ul>
 */
@Slf4j
@Service
public class KefuIntervene {

    static final Set<String> STEPS = Set.of("jisSign", "jisArrive", "jisStart", "jisComplete");

    static final int RESCUE_TYPE_DAIJIA = 9;
    static final long LIVE_IMAGE_GAP_MS = 3000;

    private final ExternalRescueApiService api;
    private final ExternalAuthController auth;
    /** 人保系现场照 / 查订单；单测里可以不给 */
    private CaseFileService caseFiles;
    private long liveImageGapMs = LIVE_IMAGE_GAP_MS;

    public KefuIntervene(ExternalRescueApiService api, ExternalAuthController auth) {
        this.api = api;
        this.auth = auth;
    }

    @Autowired(required = false)
    void setCaseFiles(CaseFileService caseFiles) {
        this.caseFiles = caseFiles;
    }

    void setLiveImageGapMs(long ms) {
        this.liveImageGapMs = ms;
    }

    public void step(String step, String caseId, String workId) {
        step(step, caseId, workId, null);
    }

    /** {@code routeKm}：模拟路线里程，代驾单完成时当代驾里程用（null 按 1 km） */
    public void step(String step, String caseId, String workId, Double routeKm) {
        if (!STEPS.contains(step)) throw new IllegalArgumentException("不支持的介入动作：" + step);
        if (workId == null || workId.isBlank()) throw new IllegalStateException("客服介入要救援任务号（workId）");
        Map<String, Object> extra = "jisComplete".equals(step) ? completeExtra(caseId, routeKm) : null;
        try {
            call(step, caseId, workId, extra);
        } catch (RuntimeException e) {
            if (!"jisArrive".equals(step) || !needsLiveImage(e.getMessage()) || caseFiles == null) throw e;
            log.info("[kefu] {} 到达要现场照（人保系订单），先补传再点到达", caseId);
            CaseFileService.LiveSpot spot = caseFiles.uploadLiveImage(caseId, workId, token(false));
            sleep(liveImageGapMs);
            Map<String, Object> arrive = new LinkedHashMap<>();
            arrive.put("handleTime", spot.fileTime());
            arrive.put("rescueRealAddressLon", spot.lon());
            arrive.put("rescueRealAddressLat", spot.lat());
            arrive.put("rescueRealAddress", spot.addr());
            call(step, caseId, workId, arrive);
        }
    }

    private void call(String step, String caseId, String workId, Map<String, Object> extra) {
        try {
            api.intervene(step, caseId, workId, token(false), extra);
        } catch (RuntimeException e) {
            if (!tokenRejected(e.getMessage())) throw e;
            log.info("[kefu] {} 令牌被拒，重登客服账号再试 caseId={}", step, caseId);
            api.intervene(step, caseId, workId, token(true), extra);
        }
    }

    /** 代驾单完成要带里程；查不到订单就不带（照常点，平台不收再说） */
    private Map<String, Object> completeExtra(String caseId, Double routeKm) {
        if (caseFiles == null) return null;
        try {
            Object type = caseFiles.orderDetail(caseId, token(false)).get("rescueType");
            if (type == null || Integer.parseInt(String.valueOf(type)) != RESCUE_TYPE_DAIJIA) return null;
        } catch (RuntimeException e) {
            log.warn("[kefu] 完成前查订单 {} 失败，不带代驾里程: {}", caseId, e.getMessage());
            return null;
        }
        double km = routeKm == null || routeKm <= 0 ? 1.0 : routeKm;
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("transferVehicleGpsKm", String.format(java.util.Locale.ROOT, "%.1f", km));
        return extra;
    }

    static boolean needsLiveImage(String msg) {
        return msg != null && msg.contains("现场照片");
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 调度介入要坐席角色（100101）：客服账号没有就换有的管理员账号，都没有就报错（步骤记失败） */
    private String token(boolean refresh) {
        com.rescue.agent.PlatformAccounts.Pick pick =
                com.rescue.agent.PlatformAccounts.pickCs(auth, com.rescue.agent.PlatformAccounts.zuoxi("客服介入代点技师步骤"));
        String t = com.rescue.agent.PlatformAccounts.token(auth, pick.account(), refresh);
        if (t == null || t.isBlank()) throw new IllegalStateException("账号（" + pick.loginName() + "）登录失败，代点不了技师步骤");
        return t;
    }

    static boolean tokenRejected(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase();
        return m.contains("-999") || m.contains("401") || m.contains("token");
    }
}
