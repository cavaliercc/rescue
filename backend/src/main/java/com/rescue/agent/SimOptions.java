package com.rescue.agent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多订单发起页的批量模拟才有的参数；AI助手发起的批量 / 单单模拟没有（{@code options == null}），行为不变。
 * 跟着批次存进 agent_batch（后端重启后接着用），所以只放简单类型，和 Map 互转。
 *
 * @param dispatchCategory 调度时报给平台的救援项目，平台会用它<b>覆盖订单原项目</b>；null = 保持原项目
 * @param vehId            调度用的救援车辆；空 = 技师绑定的车
 * @param companyName      上报里的救援公司名；空 = 默认
 * @param estArrDur        预计到达（分钟）；null = 20
 * @param takeBack         订单已被别家签收 / 调度时，是否先收回再派（对方的救援任务会一起取消）。
 *                         页面没有确认卡，所以默认不收、把这单记失败
 * @param report           模拟报备参数，键和 {@code POST /api/task/start} 的 {@code report*} 一致；null = 不报备
 */
public record SimOptions(Integer dispatchCategory, String vehId, String companyName, Integer estArrDur,
                         boolean takeBack, Map<String, Object> report) {

    static final int DEFAULT_EST_ARR = 20;

    @SuppressWarnings("unchecked")
    public static SimOptions of(Map<String, Object> m) {
        if (m == null) return null;
        return new SimOptions(OrderSimulation.intOrNull(m.get("dispatchCategory")), text(m.get("vehId")), text(m.get("companyName")),
                OrderSimulation.intOrNull(m.get("estArrDur")), Boolean.TRUE.equals(m.get("takeBack")),
                m.get("report") instanceof Map<?, ?> r && Boolean.TRUE.equals(r.get("reportEnabled"))
                        ? new LinkedHashMap<>((Map<String, Object>) r) : null);
    }

    Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dispatchCategory", dispatchCategory);
        m.put("vehId", vehId);
        m.put("companyName", companyName);
        m.put("estArrDur", estArrDur);
        m.put("takeBack", takeBack);
        m.put("report", report);
        return m;
    }

    private static String text(Object v) {
        String s = OrderSimulation.str(v);
        return s.isEmpty() ? null : s;
    }
}
