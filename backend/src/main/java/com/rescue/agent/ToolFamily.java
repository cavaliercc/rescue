package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.rescue.agent.ToolSupport.requireStr;
import static com.rescue.agent.ToolSupport.rowsOf;
import static com.rescue.agent.ToolSupport.unwrap;

/** 一族给大模型的工具。加工具就加在对应的族里，新的族在 {@link RescueAgentTools#all()} 里接上 */
abstract class ToolFamily {

    private final ExternalOrderController orders;

    ToolFamily(ExternalOrderController orders) {
        this.orders = orders;
    }

    abstract List<AgentTool> tools();

    /** 读取订单号参数：既支持 13 位平台 caseId，也支持外部单号/报案号（如 HGDD2612010001），自动反查解析 */
    final String requireCaseId(Map<String, Object> args, String key) {
        return resolveCaseId(requireStr(args, key));
    }

    final String resolveCaseId(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.matches("\\d{6,20}")) return s;
        Object data = unwrap(orders.queryCaseIdListByKey(s));
        List<Object> rows = rowsOf(data);
        List<String> hits = new ArrayList<>();
        List<String> details = new ArrayList<>();
        for (Object o : rows) {
            if (o instanceof Map<?, ?> m) {
                String id = m.get("caseId") == null ? "" : String.valueOf(m.get("caseId")).trim();
                if (!id.isEmpty() && !hits.contains(id)) {
                    hits.add(id);
                    String st = m.get("caseStatusName") == null ? "" : String.valueOf(m.get("caseStatusName"));
                    String veh = m.get("vehNo") == null ? "" : String.valueOf(m.get("vehNo"));
                    details.add(id + (st.isEmpty() && veh.isEmpty() ? "" : "（" + (veh + " " + st).trim() + "）"));
                }
            }
        }
        if (hits.isEmpty()) {
            throw new IllegalArgumentException("按「" + s + "」在平台上查不到对应订单");
        }
        if (hits.size() > 1) {
            throw new IllegalArgumentException("「" + s + "」匹配到 " + hits.size() + " 张订单，请指定要操作的订单号："
                    + String.join("、", details.subList(0, Math.min(8, details.size()))));
        }
        return hits.get(0);
    }
}
