package com.rescue.agent;

import com.rescue.controller.ExternalCaller;
import com.rescue.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 按车查技师手上的任务——比 {@link TechBusy} 扫订单列表快一个数量级（不到 1 秒 vs 冷扫描 10 秒上下）。
 * 两个接口都来自平台前端 v3.0（见 {@code ai-control/catalog/api-catalog.md}），坐席令牌可用（2026-11-30 实测）：
 * <ul>
 *   <li>{@code GET oms/queryBindVehJis/{公司}}「查询绑定车辆技师」：这家公司的车 ↔ 技师（1057：胡伟 879 / 陈 873 / 技师王 120 …），缓存 10 分钟；</li>
 *   <li>{@code GET oms/monitorCenter/vehTaskList/{vehId}}：这辆车当前的任务（caseId / caseStatus / taskStatus / jisId），
 *       没有任务回 4098。</li>
 * </ul>
 * 局限：任务是挂在车上的，<b>调度时没带车的单查不到</b>——查不到绑车或接口失败时返回 null，由调用方退回扫描。
 */
@Slf4j
@Component
public class VehicleTasks {

    private static final long BINDING_TTL_MS = 10 * 60_000;

    private final ExternalCaller caller;
    private final RestTemplate http;
    private final String baseUrl;
    private final int orgId;
    private volatile List<Binding> bindings;
    private volatile long bindingsAt;

    @Autowired
    public VehicleTasks(ExternalCaller caller, RestTemplate http,
                        @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl,
                        @Value("${agent.simulate.rescue-org-id:1057}") int orgId) {
        this.caller = caller;
        this.http = http;
        this.baseUrl = baseUrl;
        this.orgId = orgId;
    }

    public record Binding(String vehId, String vehNo, String jisId, String jisName) {
    }

    public record VehTask(String caseId, int caseStatus, String statusDesc, String category, String jisId, int taskStatus,
                          String vehNo) {
    }

    /** 本系统救援公司的车 ↔ 技师；查不了返回 null */
    public List<Binding> bindings() {
        List<Binding> b = bindings;
        if (b != null && System.currentTimeMillis() - bindingsAt < BINDING_TTL_MS) return b;
        Map<String, Object> resp = get("/api/oms/queryBindVehJis/" + orgId);
        if (resp == null) return null;
        List<Binding> out = new ArrayList<>();
        for (Object o : RescueAgentTools.rowsOf(resp)) {
            if (!(o instanceof Map<?, ?> m) || m.get("vehId") == null || m.get("jisId") == null) continue;
            out.add(new Binding(String.valueOf(m.get("vehId")), OrderSimulation.str(m.get("vehNo")),
                    String.valueOf(m.get("jisId")), OrderSimulation.str(m.get("jisName"))));
        }
        bindings = out;
        bindingsAt = System.currentTimeMillis();
        return out;
    }

    /**
     * 这位技师绑定的车上当前挂着的任务（只留派给他本人的）。
     * 返回 null = 这条路查不了（没绑车 / 接口失败），调用方该退回扫描；空列表 = 查过了，手上没单。
     */
    public List<VehTask> tasksOf(String jisId) {
        List<Binding> all = bindings();
        if (all == null) return null;
        List<Binding> mine = all.stream().filter(b -> b.jisId().equals(jisId)).toList();
        if (mine.isEmpty()) return null;
        List<VehTask> out = new ArrayList<>();
        for (Binding b : mine) {
            Map<String, Object> resp = get("/api/oms/monitorCenter/vehTaskList/" + b.vehId());
            if (resp == null) return null;
            Object list = resp.get("taskList");
            if (!(list instanceof List<?> l)) continue;
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> m) || !jisId.equals(String.valueOf(m.get("jisId")))) continue;
                Integer cs = OrderSimulation.intOrNull(m.get("caseStatus"));
                Integer ts = OrderSimulation.intOrNull(m.get("taskStatus"));
                out.add(new VehTask(OrderSimulation.str(m.get("caseId")), cs == null ? 0 : cs, OrderSimulation.str(m.get("statusDesc")),
                        OrderSimulation.str(m.get("rescueCategoryDesc")), jisId, ts == null ? 0 : ts, b.vehNo()));
            }
        }
        return out;
    }

    /** 平台 GET；retCode 1 / 4098（没数据）都算查到了，其它失败回 null */
    @SuppressWarnings("unchecked")
    private Map<String, Object> get(String path) {
        ApiResponse<Map<String, Object>> r = caller.call("按车查任务失败", token -> {
            HttpHeaders h = new HttpHeaders();
            h.set("esb-token", token);
            Map<String, Object> body = http.exchange(baseUrl + path, HttpMethod.GET, new HttpEntity<>(h), Map.class).getBody();
            return ApiResponse.ok(body == null ? Map.of() : body);
        });
        if (r.getCode() != 200 || r.getData() == null) {
            log.warn("[agent] {} 查询失败：{}", path, r.getMsg());
            return null;
        }
        String rc = String.valueOf(r.getData().get("retCode"));
        if (!"1".equals(rc) && !"0".equals(rc) && !"4098".equals(rc)) {
            log.warn("[agent] {} 平台回 [{}] {}", path, rc, r.getData().get("retMsg"));
            return null;
        }
        return r.getData();
    }
}
