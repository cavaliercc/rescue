package com.rescue.multiorder;

import com.rescue.agent.OrderCreation;
import com.rescue.agent.RescueAgentTools;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.util.PlatformTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 往平台建一单，并弄清楚建没建成。平台订单删不掉，没收到结果（超时 / 后端重启）时不能直接重发：
 * 先按车牌到平台上查，建成了就把单号认回来。多订单发起和报备用例批量共用。
 */
@Slf4j
@Component
public class OrderSubmitter {

    public enum Result {
        /** 建成了；平台说成功但没给单号时 caseId 为 null */
        BUILT,
        /** 平台明确不让建 */
        REFUSED,
        /** 没发出去（登录不了、连不上、平台没受理），重发没有风险 */
        NOT_SENT,
        /** 没收到结果，平台上也没查到，可以重新提交 */
        MISSING,
        /** 没收到结果，平台上有像的单但认不准，要人核对 */
        UNCLEAR,
        /** 没收到结果，订单列表也查不了：平台整个没反应，后面的也别发了 */
        SILENT
    }

    public record Outcome(Result result, String caseId, String message) {
        public boolean built() {
            return result == Result.BUILT;
        }
    }

    private final ExternalOrderController orders;
    private final ExternalAuthController auth;
    /** 没收到结果后，每隔多久去平台查一次（刚建的单要一会儿才查得到；平台慢的时候可能过一阵才建成） */
    private final long[] lookUpDelaysMs;

    @Autowired
    public OrderSubmitter(ExternalOrderController orders, ExternalAuthController auth) {
        this(orders, auth, 3_000, 8_000, 15_000);
    }

    public OrderSubmitter(ExternalOrderController orders, ExternalAuthController auth, long... lookUpDelaysMs) {
        this.orders = orders;
        this.auth = auth;
        this.lookUpDelaysMs = lookUpDelaysMs;
    }

    /**
     * @param body  {@code addOrderForDidi} 的入参
     * @param since 从哪天的单里查（发单那天）
     * @param known 已经有主的单号，查到了也不算这一单
     */
    public Outcome submit(Map<String, Object> body, LocalDate since, Set<String> known) {
        try {
            return send(body, since, known);
        } catch (RuntimeException e) {
            // 已经发出去了，出的什么错都不能当成「没提交」
            log.error("提交 {} 后出错", body.get("vehNo"), e);
            return new Outcome(Result.SILENT, null, "提交后出错（" + e.getMessage() + "），单可能已经建成，重发前先按车牌查一下");
        }
    }

    private Outcome send(Map<String, Object> body, LocalDate since, Set<String> known) {
        ApiResponse<Object> r;
        try {
            r = orders.createOrder(body, auth.getCachedToken());
            if (r != null && r.getCode() != 200 && r.getCode() != ExternalOrderController.NO_ANSWER
                    && OrderCreation.looksLikeTokenProblem(r.getMsg())) {
                r = orders.createOrder(body, auth.getCachedToken(true));
            }
        } catch (RuntimeException e) {
            // createOrder 自己兜住了异常，走到这里的是登录没成功：单没有发出去
            return new Outcome(Result.NOT_SENT, null, "登录平台失败：" + e.getMessage());
        }
        if (r == null || r.getCode() == ExternalOrderController.NO_ANSWER) {
            return lookUp(body, since, known, r == null ? "平台没有响应" : r.getMsg());
        }
        if (r.getCode() != 200) {
            return new Outcome(r.getCode() == ExternalOrderController.NOT_SENT ? Result.NOT_SENT : Result.REFUSED,
                    null, Objects.toString(r.getMsg(), "提交失败"));
        }
        String caseId = OrderCreation.caseIdOf(r.getData());
        return new Outcome(Result.BUILT, caseId.isEmpty() ? null : caseId, caseId.isEmpty() ? "已提交，但返回里没有订单号" : "");
    }

    /** 没收到平台的结果，单可能已经建成：按来源 + 车牌（同车牌的再比手机号、地址）到平台上查 */
    public Outcome lookUp(Map<String, Object> body, LocalDate since, Set<String> known, String why) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("beginDate", since.toString());
        q.put("endDate", LocalDate.now(PlatformTime.ZONE).toString());
        q.put("caseFromOrgId", body.get("caseFromOrgId"));
        // 平台按车牌筛是准的（2026-12-23 只读实测）；不带的话，单多的来源要找的那单可能排在 200 行以后
        q.put("vehNo", body.get("vehNo"));
        q.put("startRow", 0);
        q.put("maxSize", 200);
        List<String> similar = new ArrayList<>();
        for (long delay : lookUpDelaysMs) {
            similar.clear();
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ApiResponse<Object> resp;
            try {
                resp = orders.queryOrderManage(q);
            } catch (RuntimeException e) {
                resp = null;
            }
            if (resp == null || resp.getCode() != 200) {
                return new Outcome(Result.SILENT, null, "没收到平台的结果（" + why + "），也查不了订单列表。单可能已经建成，重发前先按车牌查一下");
            }
            List<String> hits = new ArrayList<>();
            for (Object o : RescueAgentTools.rowsOf(resp.getData())) {
                if (!(o instanceof Map<?, ?> m) || known.contains(text(m.get("caseId")))) continue;
                if (!same(m, body, "vehNo", true) || !same(m, body, "userPhone", false)) continue;
                (same(m, body, "rescueAddress", false) ? hits : similar).add(text(m.get("caseId")));
            }
            if (hits.size() == 1) return new Outcome(Result.BUILT, hits.get(0), "平台没返回结果，按车牌查到已经建成");
            if (hits.size() > 1) {
                return new Outcome(Result.UNCLEAR, null, "没收到平台的结果，平台上有 " + hits.size() + " 张同样的单（" + String.join("、", hits)
                        + "），请核对后再决定要不要重发");
            }
        }
        // 地址可能被平台改写过：不能说「没建成」，让人自己看
        if (!similar.isEmpty()) {
            return new Outcome(Result.UNCLEAR, null, "没收到平台的结果，平台上有同车牌的单（" + String.join("、", similar) + "），但救援地址不一样，请核对后再决定要不要重发");
        }
        return new Outcome(Result.MISSING, null, "没收到平台的结果（" + why + "），按车牌没查到新单，可以重新提交");
    }

    /** {@code must=false}：平台那边没给这个字段就不比 */
    private static boolean same(Map<?, ?> found, Map<String, Object> body, String field, boolean must) {
        String a = text(found.get(field));
        String b = text(body.get(field));
        // 手机号平台可能打码（138****0000），打码的不比
        if (a.isEmpty() || a.contains("*")) return !must;
        return a.equals(b);
    }

    private static String text(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
