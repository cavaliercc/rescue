package com.rescue.service;

import com.rescue.controller.ExternalOrderController;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 技师步骤（jis*）报错时去平台看一眼是不是其实已经成了。
 * <p>
 * 2026-11-30 实测 2611302700024：jisArrive 报 {@code [10001] 任务状态已变更，请刷新列表}，平台上救援任务却已是 32 已到达——
 * 第一次请求平台处理了但回包失败（超时等），重试时任务已经变了。不认这个，后面的开始 / 完成就都不点了，订单卡在救援中。
 * <p>
 * 救援任务状态（{@code queryRescueTaskListByCaseId}，坐席令牌）：30 已签收 / 32 已到达 / 38 空驶 / 40 已取消；
 * 开始之后的任务码没看全，所以「开始」按 &gt;32 且不是 38/40 算，「完成」看订单是不是 36 已完成。
 */
@Slf4j
@Component
public class StepLanded {

    private final ObjectProvider<ExternalOrderController> orders;

    public StepLanded(ObjectProvider<ExternalOrderController> orders) {
        this.orders = orders;
    }

    /** name：jisSign / jisArrive / jisStart / jisComplete；查不了就当没成 */
    public boolean landed(String name, String caseId, String workId) {
        try {
            if ("jisComplete".equals(name)) {
                Object data = orders.getObject().queryOrder(caseId).getData();
                return data instanceof Map<?, ?> o && "36".equals(String.valueOf(o.get("caseStatus")));
            }
            Integer st = taskStatus(caseId, workId);
            if (st == null || st == 38 || st == 40) return false;
            return switch (name) {
                case "jisSign" -> st >= 30;
                case "jisArrive" -> st >= 32;
                case "jisStart" -> st > 32;
                default -> false;
            };
        } catch (RuntimeException e) {
            log.warn("[auto] 回查 {} 是否已生效失败 caseId={}: {}", name, caseId, e.getMessage());
            return false;
        }
    }

    Integer taskStatus(String caseId, String workId) {
        Object data = orders.getObject().queryRescueTaskListByCaseId(caseId).getData();
        Object list = data instanceof Map<?, ?> m ? m.get("list") : data;
        if (!(list instanceof List<?> l) || workId == null) return null;
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> t)) continue;
            Object id = t.get("taskId") != null ? t.get("taskId") : t.get("rescueTaskId");
            if (!workId.equals(String.valueOf(id))) continue;
            Object s = t.get("taskStatus");
            try {
                return s == null ? null : Integer.valueOf(String.valueOf(s).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
