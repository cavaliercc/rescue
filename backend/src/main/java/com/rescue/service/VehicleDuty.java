package com.rescue.service;

import com.rescue.controller.ExternalCaller;
import com.rescue.dto.ApiResponse;
import com.rescue.util.ExternalRetCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 坐席监控地图上某辆车现在绑的技师、上没上班。报车辆位置（{@link ExternalRescueApiService#reportVehPosition}）之前都要查：
 * 平台会照那个接口报文里的上班 / 在线状态改技师，给没上班的技师报会把人改成「接单中」，平台就可能给他派真实订单。
 * <ul>
 *   <li>技师属于哪家公司：{@code GET oms/monitorCenter/jis/jisInfo/{jisId}} 的 {@code data.companyId}；</li>
 *   <li>这家公司的车：{@code POST oms/monitorCenter/agent {agentCompanyId, supplierCompanyId}}，坐席令牌。
 *       只有 supplierCompanyId 真的筛选，按车 / 技师筛不生效，会返回全平台七千多辆。</li>
 * </ul>
 */
@Slf4j
@Component
public class VehicleDuty {

    /** 同一家公司几单一起跑时共用一次查询；不能长，技师下班后要马上停报 */
    static final long CACHE_MS = 3000;
    private static final String OFF_DUTY = "未上班";

    private final ExternalCaller caller;
    private final RestTemplate http;
    private final String baseUrl;

    private final Map<String, Integer> companies = new ConcurrentHashMap<>();
    private final Map<Integer, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(long at, List<?> vehicles) {
    }

    public VehicleDuty(ExternalCaller caller, RestTemplate http,
                       @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl) {
        this.caller = caller;
        this.http = http;
        this.baseUrl = baseUrl;
    }

    /** {@code duty}：平台原话（未上班 / 上班中 / 接单中）；{@code live}：1 = 接单中，0 = 其它 */
    public record Vehicle(String vehId, String vehNo, String jisId, String jisName,
                          Integer companyId, String companyName, String duty, int live) {
        /** 状态为空也当没上班：宁可地图不动 */
        public boolean onDuty() {
            return duty != null && !duty.isBlank() && !OFF_DUTY.equals(duty);
        }

        /** 替技师上班：拿它去报位置，平台上就变成「接单中」 */
        public Vehicle clockedIn() {
            return new Vehicle(vehId, vehNo, jisId, jisName, companyId, companyName, "接单中", 1);
        }
    }

    /**
     * 这辆车现在的状态；这家公司没有这辆车、或车没绑这位技师返回 null。
     *
     * @throws IllegalStateException 平台查询失败
     */
    public Vehicle find(String vehId, String jisId) {
        for (Object o : vehiclesOf(companyOf(jisId))) {
            if (!(o instanceof Map<?, ?> m) || !vehId.equals(text(m.get("vehId"))) || !jisId.equals(text(m.get("jisId")))) continue;
            return new Vehicle(vehId, text(m.get("vehNo")), jisId, text(m.get("jisName")), intOrNull(m.get("companyId")),
                    // 地图上的名字带级别：「123(2级)」
                    text(m.get("companyName")).replaceFirst("\\(\\d+级\\)$", ""),
                    text(m.get("jisOnDuty")), "1".equals(text(m.get("jisLiveStatus"))) ? 1 : 0);
        }
        return null;
    }

    private int companyOf(String jisId) {
        Integer known = companies.get(jisId);
        if (known != null) return known;
        Map<String, Object> resp = exchange(HttpMethod.GET, "/api/oms/monitorCenter/jis/jisInfo/" + jisId, null, "查技师所属公司");
        Integer id = resp.get("data") instanceof Map<?, ?> d ? intOrNull(d.get("companyId")) : null;
        if (id == null) throw new IllegalStateException("平台没返回技师 " + jisId + " 的所属公司");
        companies.put(jisId, id);
        return id;
    }

    private List<?> vehiclesOf(int companyId) {
        Cached c = cache.get(companyId);
        if (c != null && System.currentTimeMillis() - c.at() < CACHE_MS) return c.vehicles();
        Map<String, Object> resp = exchange(HttpMethod.POST, "/api/oms/monitorCenter/agent",
                Map.of("agentCompanyId", companyId, "supplierCompanyId", companyId), "查技师上班状态");
        List<?> vehicles = resp.get("vehList") instanceof List<?> l ? l : List.of();
        cache.put(companyId, new Cached(System.currentTimeMillis(), vehicles));
        return vehicles;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> exchange(HttpMethod method, String path, Object body, String label) {
        ApiResponse<Map<String, Object>> r = caller.call(label, token -> {
            HttpHeaders h = new HttpHeaders();
            h.setContentType(MediaType.APPLICATION_JSON);
            h.set("esb-token", token);
            Map<String, Object> resp = http.exchange(baseUrl + path, method, new HttpEntity<>(body, h), Map.class).getBody();
            return ApiResponse.ok(resp == null ? Map.of() : resp);
        });
        if (r.getCode() != 200 || r.getData() == null) throw new IllegalStateException(label + "失败：" + r.getMsg());
        Object rc = r.getData().get("retCode");
        if (!ExternalRetCode.isSuccess(rc)) {
            throw new IllegalStateException(label + "失败：[" + rc + "] " + r.getData().get("retMsg"));
        }
        return r.getData();
    }

    private static String text(Object o) {
        return Objects.toString(o, "").trim();
    }

    private static Integer intOrNull(Object o) {
        try {
            return Integer.valueOf(text(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
