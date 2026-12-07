package com.rescue.service;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 小鹏多项目拆单（广州）：同一张小鹏工单（订单详情的 {@code workId}，不是救援任务号）拆出的几张迪迪订单。
 * <p>
 * 需求：同一工单的几张单调度给同一位技师时，技师签收 / 到达其中一张，其余几张平台要跟着签收 / 到达；
 * 调度时同组别的单已被该技师签收或到达，新调度的这张也要自动签收并到达。开始、完成不联动。
 * <p>
 * 本系统模拟这类单时，签收 / 到达 / 开始之前先用 {@link #probe} 看一眼：平台已经替这单做了就跳过（记「平台已联动」），
 * 该联动却没联动就记下来、照常自己点（让流程跑完），这一步本来就该本单先做的也记一句。结果写进任务的 {@code link_note}。
 * <p>
 * 救援任务状态（{@code queryRescueTaskListByCaseId}）：22 已调度 / 30 已签收 / 32 已到达 / 38 空驶 / 40 已取消 / 44 已结束。
 */
@Slf4j
@Component
public class XpengLink {

    private final ObjectProvider<ExternalOrderController> orders;
    private final int xpengOrgId;
    /** 调度后平台联动可能慢半拍：该联动没联动时隔这么久再看一次 */
    long recheckMs = 2000;

    public XpengLink(ObjectProvider<ExternalOrderController> orders,
                     @Value("${external.xpeng.org-id:4098}") int xpengOrgId) {
        this.orders = orders;
        this.xpengOrgId = xpengOrgId;
    }

    public int xpengOrgId() {
        return xpengOrgId;
    }

    /** 订单所属的小鹏工单号；不是小鹏的单、或没有 workId 回空串 */
    public String groupOf(Map<String, Object> order) {
        if (order == null) return "";
        Object org = order.get("caseFromOrgId");
        if (org == null || !String.valueOf(xpengOrgId).equals(String.valueOf(org).trim())) return "";
        return Objects.toString(order.get("workId"), "").trim();
    }

    /** 同一小鹏工单下的全部订单号（平台「按客户订单号查」）；查不了回空 */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> groupOrders(String group) {
        if (group == null || group.isBlank()) return List.of();
        ApiResponse<Object> resp = orders.getObject().queryCaseIdListByKey(group);
        if (resp == null || resp.getCode() != 200) {
            throw new IllegalStateException("按小鹏 workId " + group + " 查订单失败：" + (resp == null ? "无响应" : resp.getMsg()));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        if (resp.getData() instanceof List<?> l) {
            for (Object o : l) if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        }
        return out;
    }

    /** 同组别的订单号（不含 caseId 自己）；不是小鹏的单 / 查不了回空 */
    public Set<String> siblings(String group, String caseId) {
        Set<String> out = new LinkedHashSet<>();
        if (group == null || group.isBlank()) return out;
        try {
            for (Map<String, Object> o : groupOrders(group)) {
                String id = Objects.toString(o.get("caseId"), "");
                if (!id.isBlank() && !id.equals(caseId)) out.add(id);
            }
        } catch (RuntimeException e) {
            log.warn("[xpeng] 查同组订单失败 workId={}: {}", group, e.getMessage());
        }
        return out;
    }

    /** 这单当前有效的救援任务（跳过 40 已取消 / 44 已结束的旧任务；都没有就取最后一条）；查不到回 null */
    @SuppressWarnings("unchecked")
    public Map<String, Object> currentTask(String caseId) {
        Object data = orders.getObject().queryRescueTaskListByCaseId(caseId).getData();
        Object list = data instanceof Map<?, ?> m ? m.get("list") : data;
        if (!(list instanceof List<?> l) || l.isEmpty()) return null;
        Map<String, Object> last = null;
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> t)) continue;
            last = (Map<String, Object>) t;
            Integer st = intOrNull(t.get("taskStatus"));
            if (st == null || (st != 40 && st != 44)) return (Map<String, Object>) t;
        }
        return last;
    }

    public static Integer intOrNull(Object v) {
        if (v == null) return null;
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 联动看的三步：签收 / 到达 / 开始 */
    public enum Step {
        SIGN("签收", 30, true), ARRIVE("到达", 32, true), START("开始", 33, false);

        final String label;
        /** 任务状态到这个值就算这一步已做（开始之后的码没看全，按 &gt;32） */
        final int reached;
        /** 需求要求联动的步骤；开始不联动 */
        final boolean linked;

        Step(String label, int reached, boolean linked) {
            this.label = label;
            this.reached = reached;
            this.linked = linked;
        }

        public static Step of(String jisStep) {
            return switch (jisStep) {
                case "jisSign" -> SIGN;
                case "jisArrive" -> ARRIVE;
                case "jisStart" -> START;
                default -> null;
            };
        }

        boolean done(Integer status) {
            return status != null && status != 38 && status != 40 && status >= reached;
        }
    }

    /**
     * @param skip 平台已经替这单做了这一步：本系统不用再点
     * @param note 写进任务联动记录的一句话
     */
    public record Probe(boolean skip, String note) {
    }

    /**
     * 技师点这一步之前看平台联动情况。
     *
     * @param taskWorkId 这单的救援任务号
     * @param jisId      跑这单的技师
     */
    public Probe probe(Step step, String caseId, String taskWorkId, String jisId, String group) {
        try {
            Integer own = ownStatus(caseId, taskWorkId);
            if (step.done(own)) {
                return new Probe(true, step.linked
                        ? step.label + "：平台已联动" + step.label + "（任务状态 " + own + "），本系统跳过这一步"
                        : step.label + "：⚠ 平台已经把本单标成「" + step.label + "」（任务状态 " + own + "），需求里开始不联动；本系统跳过这一步");
            }
            if (!step.linked) return new Probe(false, null);
            String ahead = siblingAhead(step, caseId, jisId, group);
            if (ahead == null) {
                return new Probe(false, step.label + "：同组没有这位技师已" + step.label + "的单，本单先" + step.label);
            }
            // 调度后的联动可能慢半拍，隔一会儿再看一次
            if (recheckMs > 0) {
                Thread.sleep(recheckMs);
                own = ownStatus(caseId, taskWorkId);
                if (step.done(own)) {
                    return new Probe(true, step.label + "：平台已联动" + step.label + "（任务状态 " + own + "，稍晚生效），本系统跳过这一步");
                }
            }
            return new Probe(false, step.label + "：✗ 联动没生效——同组 " + ahead + " 已" + step.label + "，本单任务状态仍是 "
                    + (own == null ? "未知" : own) + "；本系统自己点" + step.label + "，让流程走完");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Probe(false, step.label + "：查联动状态被中断，照常自己点");
        } catch (RuntimeException e) {
            log.warn("[xpeng] 查联动状态失败 caseId={}: {}", caseId, e.getMessage());
            return new Probe(false, step.label + "：查不了联动状态（" + e.getMessage() + "），照常自己点");
        }
    }

    private Integer ownStatus(String caseId, String taskWorkId) {
        Object data = orders.getObject().queryRescueTaskListByCaseId(caseId).getData();
        Object list = data instanceof Map<?, ?> m ? m.get("list") : data;
        if (!(list instanceof List<?> l)) return null;
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> t)) continue;
            Object id = t.get("taskId") != null ? t.get("taskId") : t.get("rescueTaskId");
            if (taskWorkId != null && taskWorkId.equals(String.valueOf(id))) return intOrNull(t.get("taskStatus"));
        }
        return null;
    }

    /** 同组里同一位技师已经做过这一步的另一张单；没有回 null */
    private String siblingAhead(Step step, String caseId, String jisId, String group) {
        if (jisId == null || jisId.isBlank()) return null;
        for (String other : siblings(group, caseId)) {
            Map<String, Object> t = currentTask(other);
            if (t == null) continue;
            if (!jisId.equals(Objects.toString(t.get("dispatchJisId"), ""))) continue;
            if (step.done(intOrNull(t.get("taskStatus")))) return other;
        }
        return null;
    }
}
