package com.rescue.service;

import com.rescue.controller.ExternalAuthController;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * 没有技师 App 账号时，用客服账号（{@code external.rescue.cs-auth.*}，kefugm@1000）的「调度介入」代点技师四步。
 * 令牌失效（-999 / 401 / token）时强刷一次再试。
 */
@Slf4j
@Service
public class KefuIntervene {

    static final Set<String> STEPS = Set.of("jisSign", "jisArrive", "jisStart", "jisComplete");

    private final ExternalRescueApiService api;
    private final ExternalAuthController auth;

    public KefuIntervene(ExternalRescueApiService api, ExternalAuthController auth) {
        this.api = api;
        this.auth = auth;
    }

    public void step(String step, String caseId, String workId) {
        if (!STEPS.contains(step)) throw new IllegalArgumentException("不支持的介入动作：" + step);
        if (workId == null || workId.isBlank()) throw new IllegalStateException("客服介入要救援任务号（workId）");
        try {
            api.intervene(step, caseId, workId, token(false));
        } catch (RuntimeException e) {
            if (!tokenRejected(e.getMessage())) throw e;
            log.info("[kefu] {} 令牌被拒，重登客服账号再试 caseId={}", step, caseId);
            api.intervene(step, caseId, workId, token(true));
        }
    }

    private String token(boolean refresh) {
        String t = auth.getCsToken(refresh);
        if (t == null || t.isBlank()) throw new IllegalStateException("客服账号（" + auth.csLoginName() + "）登录失败，代点不了技师步骤");
        return t;
    }

    static boolean tokenRejected(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase();
        return m.contains("-999") || m.contains("401") || m.contains("token");
    }
}
