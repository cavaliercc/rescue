package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.service.TaskService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.OrderSimulation.str;

/**
 * 跑完自动核对（check_order，只读）：平台订单状态 + 本系统这单最近一次模拟 + 平台案件附件，一次查完，
 * 给出「正常 / 有问题 / 还在跑」和问题清单。按设定停在中途（stopAfter）的不算问题，后面步骤的照片缺着也只记一笔说明。
 */
final class OrderCheck {

    private static final String[] STEP = {"还没签收", "签收", "到达", "开始", "完成"};

    private final ExternalOrderController orders;
    private final TaskService taskService;
    private final OrderAudit audit;

    OrderCheck(ExternalOrderController orders, TaskService taskService, OrderAudit audit) {
        this.orders = orders;
        this.taskService = taskService;
        this.audit = audit;
    }

    Map<String, Object> check(String caseId) {
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);
        int status = OrderSimulation.statusOf(order);
        String statusName = str(order.get("caseStatusName"));
        List<String> problems = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        notes.add("平台状态：" + statusName + "（" + status + "）");

        TaskService.FlowSnapshot f = taskService.latestFlow(caseId);
        boolean running = f != null && ("running".equals(f.state()) || "paused".equals(f.state()));
        // 平台已完成，或者模拟走到了完成：必拍照片应该齐了
        boolean expectAllPhotos = status == 36;
        if (f == null) {
            notes.add("本系统没有这单的模拟记录，只核对平台");
        } else {
            notes.add("模拟 " + f.taskId() + "（" + f.channel() + "，" + f.jisName() + "）：" + f.state() + "，走到「" + STEP[f.step()]
                    + "」，GPS " + f.reported() + " / " + f.total() + " 点" + (f.stopAfter() == null ? "" : "，设定停在 " + f.stopAfter()));
            TaskService.TaskStatus st = statusOf(f.taskId());
            if (st != null && st.getFlowError() != null && !st.getFlowError().isBlank()) problems.add("技师流程报错：" + st.getFlowError());
            if (st != null && st.getPhotoMessage() != null && !st.getPhotoMessage().isBlank()) notes.add("传照片：" + st.getPhotoMessage());
            int failed = failedReports(f.taskId());
            if (failed > 0) problems.add("GPS 上报失败 " + failed + " 次（task_logs 看明细）");
            if (!running && f.autoFlow()) {
                boolean stoppedOnPurpose = f.stopAfter() != null && stepOf(f.stopAfter()) <= f.step();
                if (f.completed() && status != 36) problems.add("本系统显示技师已完成，平台却是「" + statusName + "」");
                if (!f.completed() && !stoppedOnPurpose) {
                    problems.add("模拟没走完：停在「" + STEP[f.step()] + "」（" + f.state() + "），可以用 resume_order 续跑");
                }
            }
            expectAllPhotos |= f.completed() && f.uploadPhotos();
        }

        try {
            OrderAudit.Pictures pics = audit.pictures(caseId);
            notes.add("照片：平台上有效 " + pics.valid() + " 张");
            if (!pics.missing().isEmpty()) {
                String line = "缺 " + pics.missing().size() + " 种必拍照片：" + String.join("、", pics.missing());
                if (expectAllPhotos && !running) problems.add(line);
                else notes.add(line + "（还没走到完成，后面步骤的照片本来就还没传）");
            }
        } catch (RuntimeException e) {
            notes.add("查照片失败：" + e.getMessage());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseId", caseId);
        out.put("verdict", running ? "还在跑" : problems.isEmpty() ? "正常" : "有问题");
        out.put("problems", problems);
        out.put("details", notes);
        return out;
    }

    /** 一次最多核对几单 */
    static final int MAX_BATCH = 10;

    /** 多单一起核对：每单只留结论和问题（明细太长），查不了的单记「查询失败」不影响其它单 */
    Map<String, Object> checkMany(List<String> caseIds) {
        if (caseIds.size() > MAX_BATCH) throw new IllegalArgumentException("一次最多核对 " + MAX_BATCH + " 单，收到 " + caseIds.size() + " 单");
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> tally = new LinkedHashMap<>();
        for (String id : caseIds) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseId", id);
            try {
                Map<String, Object> one = check(id);
                row.put("verdict", one.get("verdict"));
                row.put("problems", one.get("problems"));
            } catch (RuntimeException e) {
                row.put("verdict", "查询失败");
                row.put("problems", List.of(String.valueOf(e.getMessage())));
            }
            tally.merge(String.valueOf(row.get("verdict")), 1, Integer::sum);
            rows.add(row);
        }
        List<String> parts = new ArrayList<>();
        tally.forEach((k, v) -> parts.add(k + " " + v + " 单"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", "共 " + rows.size() + " 单：" + String.join("，", parts));
        out.put("orders", rows);
        return out;
    }

    private static int stepOf(String stopAfter) {
        return switch (stopAfter) {
            case "signed" -> 1;
            case "arrived" -> 2;
            case "started" -> 3;
            default -> 4;
        };
    }

    private TaskService.TaskStatus statusOf(String taskId) {
        try {
            return taskService.getStatus(taskId);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private int failedReports(String taskId) {
        try {
            Object logs = taskService.getLogs(taskId, 1, Integer.MAX_VALUE).get("logs");
            if (!(logs instanceof List<?> list)) return 0;
            int n = 0;
            for (Object o : list) if (o instanceof TaskService.ReportLog l && !l.isSuccess()) n++;
            return n;
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
