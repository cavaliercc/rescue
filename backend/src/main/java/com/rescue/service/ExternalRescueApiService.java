package com.rescue.service;

import com.rescue.util.CoordUtil;
import com.rescue.util.ExternalRetCode;
import com.rescue.dto.rescue.DispatchTechnicianRequest;
import com.rescue.dto.rescue.TechnicianActionRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.HashMap;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class ExternalRescueApiService {

    private final RestTemplate restTemplate;

    @Value("${external.rescue.base-url:https://sos.jsecode.com}")
    private String baseUrl;

    /**
     * 逐点上报订单轨迹 {@code POST rms/addRescueProcessAppPosPoints}。坐标必须是 WGS-84：平台存的时候会再转一次 GCJ-02，
     * 直接传高德坐标在平台上偏几百米（2026-12-13 读回 2612102700010 等 8 单，最后一点偏 389~623 m，正好是多转了一次）。
     * <p>
     * 完工会传整段轨迹（{@link #uploadAppTrack}）的单不要用：平台只留最后一次逐点上报，它落在哪一段，那一段就只剩这 1 个点、
     * 整段上传的点不显示（2026-12-13 用 2612132700008 / 009 对比实测）。
     */
    public Map<String, Object> reportLocation(double wgsLon, double wgsLat, String caseId, String esbToken) {
        Map<String, Object> point = new HashMap<>();
        point.put("lat", String.valueOf(wgsLat));
        point.put("lon", String.valueOf(wgsLon));
        point.put("speed", "-1");
        point.put("ang", "-1");
        // 平台按北京时间存，容器跑在 UTC
        point.put("time", com.rescue.util.PlatformTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));

        Map<String, Object> body = new HashMap<>();
        body.put("gpsList", java.util.Collections.singletonList(point));
        body.put("caseId", caseId);
        log.info("reportLocation caseId={} wgsLon={} wgsLat={}", caseId, wgsLon, wgsLat);
        try {
            return post("/api/rms/addRescueProcessAppPosPoints", body, esbToken);
        } catch (RuntimeException e) {
            log.warn("reportLocation failed caseId={} (ignored): {}", caseId, e.getMessage());
            return null;
        }
    }

    /**
     * 技师 App 上报救援车辆当前位置 {@code POST app-gw/didisosApp/uploadAppCurPosition}，坐标是手机 GPS 原始的 WGS-84。
     * 坐席监控地图（{@code oms/monitorCenter/agent} 的 {@code appPosition}）和订单实时位置
     * （{@code rms/searchLiveRescueGpsFeign}）都会更新；{@link #reportVehPoint} 只更新后者（2026-12-13 用 879 / 胡伟 对比实测）。
     * <p>
     * 报文里的上班 / 在线状态平台会照着改：给未上班的技师报 {@code workStatus=1, liveStatus=1} 就变成「接单中」。
     * 所以这里只收已上班的，要替人上班先用 {@link VehicleDuty.Vehicle#clockedIn()} 说清楚（{@link VehicleDuty}），{@code liveStatus} 照他现在的传。
     * 平台拒绝或调用失败会抛异常。
     */
    public Map<String, Object> reportVehPosition(VehicleDuty.Vehicle veh, double wgsLon, double wgsLat,
                                                 String appVersion, String esbToken) {
        if (!veh.onDuty()) throw new IllegalArgumentException("技师未上班，不能报车辆位置");
        return uploadCurPosition(veh, 1, veh.live(), wgsLon, wgsLat, appVersion, esbToken);
    }

    /** 同一个接口把技师改成「未上班」，位置一起报（2026-12-13 用胡伟实测，上班 / 下班都在 8 秒内生效） */
    public Map<String, Object> clockOff(VehicleDuty.Vehicle veh, double wgsLon, double wgsLat,
                                        String appVersion, String esbToken) {
        return uploadCurPosition(veh, 0, 0, wgsLon, wgsLat, appVersion, esbToken);
    }

    private Map<String, Object> uploadCurPosition(VehicleDuty.Vehicle veh, int workStatus, int liveStatus,
                                                  double wgsLon, double wgsLat, String appVersion, String esbToken) {
        Map<String, Object> position = new java.util.LinkedHashMap<>();
        position.put("lon", wgsLon);
        position.put("lat", wgsLat);
        position.put("angle", -1);
        position.put("speed", -1);
        position.put("time", com.rescue.util.PlatformTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        position.put("countyCode", "");
        position.put("type", "wgs84");
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("jisId", veh.jisId());
        body.put("jisName", veh.jisName());
        body.put("vehId", veh.vehId());
        body.put("vehNo", veh.vehNo());
        body.put("companyName", veh.companyName());
        body.put("companyId", veh.companyId());
        body.put("appVersion", StringUtils.hasText(appVersion) ? appVersion : "3.9.10");
        body.put("liveStatus", liveStatus);
        body.put("workStatus", workStatus);
        body.put("mobileType", "iPhone18,3");
        body.put("position", position);
        return post("/api/app-gw/didisosApp/uploadAppCurPosition", body, esbToken);
    }

    /**
     * 按车报当前位置 {@code POST rms/addRescueAppPosPoints}（swagger: addCaseAppVehCurPoint）。只更新订单实时位置，坐席监控地图不动；
     * 报文里没有上班状态，所以技师没上班时用它。坐标 WGS-84。平台拒绝或调用失败会抛异常。
     */
    public Map<String, Object> reportVehPoint(String vehId, double wgsLon, double wgsLat, String esbToken) {
        Map<String, Object> point = new java.util.LinkedHashMap<>();
        point.put("lat", wgsLat);
        point.put("lon", wgsLon);
        point.put("type", "wgs84");
        point.put("time", com.rescue.util.PlatformTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        point.put("ang", -1);
        point.put("speed", -1);
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("vehId", Integer.valueOf(vehId));
        body.put("gpsContent", point);
        return post("/api/rms/addRescueAppPosPoints", body, esbToken);
    }

    /**
     * 技师 App 完工后整段上传定位轨迹 {@code POST oms/addRescueAppPosPoints}（真机 2612042700008 在点完成后、提交电子工单前调用）。
     * 字段同平台 OMS 文档 AppPosPoints：caseId、taskId（救援任务号）、kilomiles、posPointsSignToArrive、posPointsArriveToFinish，
     * 点为 {lat, lon, type, time, ang, speed}，与真机一样 type=unknow、ang/speed=-1。
     */
    public Map<String, Object> uploadAppTrack(String caseId, String taskId, double kilomiles,
                                              java.util.List<Map<String, Object>> signToArrive,
                                              java.util.List<Map<String, Object>> arriveToFinish, String esbToken) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("caseId", caseId);
        body.put("taskId", taskId);
        body.put("kilomiles", kilomiles);
        body.put("posPointsSignToArrive", signToArrive);
        body.put("posPointsArriveToFinish", arriveToFinish);
        log.info("uploadAppTrack caseId={} taskId={} km={} 签收→到达 {} 点，到达→完成 {} 点",
                caseId, taskId, kilomiles, signToArrive.size(), arriveToFinish.size());
        return post("/api/oms/addRescueAppPosPoints", body, esbToken);
    }

    public Map<String, Object> agentAssign(String caseId, Integer rescueOrgId, String esbToken) {
        Map<String, Object> body = new HashMap<>();
        body.put("caseId", caseId);
        body.put("rescueOrgId", rescueOrgId);
        try {
            return post("/api/rms/agentAssign", body, esbToken);
        } catch (RuntimeException e) {
            String plain = explainSupplierSystem(e.getMessage(), "派单给救援公司 " + rescueOrgId);
            if (plain == null) throw e;
            log.warn("agentAssign caseId={} rescueOrgId={} 对接系统失败，原文: {}", caseId, rescueOrgId, e.getMessage());
            throw new RuntimeException(plain, e);
        }
    }

    private static final java.util.regex.Pattern SUPPLIER_HOST =
            java.util.regex.Pattern.compile("(?:https?://)?(\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?|[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)+(?::\\d+)?)/");
    private static final java.util.regex.Pattern HTTP_STATUS =
            java.util.regex.Pattern.compile("\\b(40[0-9]|50[0-9])\\b");

    /**
     * 救援公司接了自己的系统（如 2114）时，平台派单要先调对方的接口；对方不通时平台回
     * 「[-1] 对接供应商系统接口派单失败…106.12.75.33:8099/api/v3/DidiSos/rescueNewCase 404 …」外加一大段原始响应。
     * 换成一句人话（原文只进日志）；不是这类错误返回 null。
     */
    static String explainSupplierSystem(String msg, String action) {
        int at = msg == null ? -1 : msg.indexOf("对接供应商系统");
        if (at < 0) return null;
        String tail = msg.substring(at);
        java.util.regex.Matcher h = SUPPLIER_HOST.matcher(tail);
        String host = h.find() ? h.group(1) : null;
        java.util.regex.Matcher st = HTTP_STATUS.matcher(tail);
        String status = st.find() ? st.group(1) : null;
        return action + " 失败：这家公司接的是自己的系统，平台派单时要先调它的接口，对方接口"
                + (host == null ? "" : " " + host) + (status == null ? "调用失败" : " 返回 " + status)
                + "，所以派不过去。这是对方系统的问题，换一家救援公司（比如 1057）再派。";
    }

    public Map<String, Object> dispatchTechnician(String caseId, DispatchTechnicianRequest req, String esbToken) {
        Map<String, Object> body = new HashMap<>();
        body.put("caseId", caseId);
        body.put("dataTransMethod", req.getDataTransMethod());
        body.put("rescueJsId", req.getRescueJsId());
        body.put("rescueVehId", req.getRescueVehId());
        body.put("realRescueCategory", req.getRealRescueCategory());
        body.put("projectUnit", req.getProjectUnit());
        body.put("estArrDur", req.getEstArrDur());
        body.put("carOwnerObjection", req.getCarOwnerObjection());
        return post("/api/rms/supplierDispatch", body, esbToken);
    }

    public Map<String, Object> technicianSign(String caseId, TechnicianActionRequest req, String esbToken) {
        req.setHandleMethod("30");
        return post("/api/rms/jis/jisSign", buildTechBody(caseId, req), esbToken);
    }

    public Map<String, Object> technicianArrive(String caseId, TechnicianActionRequest req, String esbToken) {
        req.setHandleMethod("32");
        return post("/api/rms/jis/jisArrive", buildTechBody(caseId, req), esbToken);
    }

    public Map<String, Object> technicianStart(String caseId, TechnicianActionRequest req, String esbToken) {
        req.setHandleMethod("34");
        return post("/api/rms/jis/jisStart", buildTechBody(caseId, req), esbToken);
    }

    public Map<String, Object> technicianComplete(String caseId, TechnicianActionRequest req, String esbToken) {
        req.setHandleMethod("36");
        return post("/api/rms/jis/jisComplete", buildTechBody(caseId, req), esbToken);
    }

    /**
     * 客服「调度介入」代技师点签收 / 到达 / 开始 / 完成（平台前端 v3.0 {@code intervene-modal.vue}，客服账号）：
     * {@code POST rms/{jisSign|jisArrive|jisStart|jisComplete}}，body 只要 caseId + 救援任务号 + jsStatue。
     * 和技师 App 的 {@code rms/jis/*} 不是同一组接口，不校验签收人，所以没有 App 账号的技师也能走完流程
     * （2026-12-02 用 2612022700001 / 技师王 实测：22→30→32→34→36）。
     */
    public Map<String, Object> intervene(String step, String caseId, String taskId, String token) {
        return intervene(step, caseId, taskId, token, null);
    }

    /** {@code extra}：人保系到达的 handleTime / rescueRealAddress*、代驾完成的 transferVehicleGpsKm 等附加字段 */
    public Map<String, Object> intervene(String step, String caseId, String taskId, String token, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>();
        body.put("caseId", caseId);
        body.put("taskId", taskId);
        body.put("dataTransMethod", 0);
        body.put("jsStatue", step);
        body.put("remark", "客服介入（模拟）");
        if (extra != null) body.putAll(extra);
        return post("/api/rms/" + step, body, token);
    }

    private Map<String, Object> buildTechBody(String caseId, TechnicianActionRequest req) {
        Map<String, Object> body = new HashMap<>();
        body.put("caseId", caseId);
        body.put("taskId", req.getTaskId());
        body.put("handleUserId", req.getHandleUserId());
        body.put("handleOrgId", req.getHandleOrgId());
        body.put("handleUserName", req.getHandleUserName());
        body.put("handleMethod", req.getHandleMethod());
        // 进来的是高德坐标（模拟路线点 / 单任务页的当前位置，GCJ-02）；技师 App 报的是手机 GPS 原始坐标，
        // 和逐点轨迹、照片一样按 WGS-84 发，不然平台再转一次 GCJ-02 会偏几百米
        Double lon = req.getRescueRealAddressLon(), lat = req.getRescueRealAddressLat();
        if (lon != null && lat != null) {
            double[] wgs = CoordUtil.gcj02ToWgs84(lon, lat);
            lon = wgs[0];
            lat = wgs[1];
        }
        body.put("rescueRealAddressLat", lat);
        body.put("rescueRealAddressLon", lon);
        body.put("rescueReason", req.getRescueReason());
        body.put("rescueType", req.getRescueType());
        body.put("rescueVehId", req.getRescueVehId());
        body.put("roadType", req.getRoadType());
        body.put("waitTimelenMin", req.getWaitTimelenMin());
        body.put("dragFloorNum", req.getDragFloorNum());
        body.put("wheelGroupNum", req.getWheelGroupNum());
        body.put("estArrDur", req.getEstArrDur());
        body.put("carOwnerObjection", req.getCarOwnerObjection());
        body.put("caseFromOrgId", req.getCaseFromOrgId() != null ? req.getCaseFromOrgId() : 0);
        body.put("dataTransMethod", req.getDataTransMethod());
        body.put("appVersion", req.getAppVersion());
        body.put("version", req.getVersion());
        body.put("deviceToken", req.getDeviceToken());
        return body;
    }

    private String getEsbToken() {
        try {
            ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                String token = attrs.getRequest().getHeader("X-Esb-Token");
                return StringUtils.hasText(token) ? token : null;
            }
        } catch (Exception ignored) {}
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> post(String path, Object body) {
        return post(path, body, null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> post(String path, Object body, String esbToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String token = (esbToken != null && !esbToken.isEmpty()) ? esbToken : getEsbToken();
        if (token != null) {
            headers.set("esb-token", token);
        }
        HttpEntity<Object> entity = new HttpEntity<>(body, headers);
        String url = baseUrl + path;
        log.info("Calling external API: {} (esb-token={})", url, token != null ? "present" : "missing");
        try {
            ResponseEntity<Map> response = restTemplate.exchange(url, HttpMethod.POST, entity, Map.class);
            Map<String, Object> result = response.getBody();
            log.info("External API response [{}]: {}", url, result);
            if (result != null) {
                Object retCode = result.get("retCode");
                if (retCode != null && !ExternalRetCode.isSuccess(retCode)) {
                    String retMsg = result.getOrDefault("retMsg", "未知错误").toString();
                    throw new RuntimeException("外部接口返回错误 [" + retCode + "]: " + retMsg);
                }
            }
            return result;
        } catch (RuntimeException e) {
            log.error("External API call failed [{}]: {}", url, e.getMessage());
            throw e;
        } catch (Exception e) {
            log.error("External API call failed [{}]: {}", url, e.getMessage());
            throw new RuntimeException("外部接口调用失败: " + e.getMessage(), e);
        }
    }
}
