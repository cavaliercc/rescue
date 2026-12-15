package com.rescue.service;

import com.rescue.dto.rescue.TechnicianActionRequest;
import com.rescue.util.CoordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 技师签收 / 到达 / 开始 / 完成（rms/jis/*）带的现场坐标：进来是 GCJ-02，发给平台是 WGS-84，和技师 App 一样 */
class ExternalRescueApiServiceTechBodyTest {

    private RestTemplate rest;
    private ExternalRescueApiService api;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() {
        rest = mock(RestTemplate.class);
        when(rest.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class)))
                .thenReturn((ResponseEntity) ResponseEntity.ok(Map.of("retCode", 0)));
        api = new ExternalRescueApiService(rest);
        ReflectionTestUtils.setField(api, "baseUrl", "https://sos.test");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sentBody(String path) {
        ArgumentCaptor<HttpEntity<Object>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest).exchange(eq("https://sos.test" + path), eq(HttpMethod.POST), entity.capture(), eq(Map.class));
        return (Map<String, Object>) entity.getValue().getBody();
    }

    private static TechnicianActionRequest at(Double lon, Double lat) {
        TechnicianActionRequest r = new TechnicianActionRequest();
        r.setTaskId("W1");
        r.setRescueRealAddressLon(lon);
        r.setRescueRealAddressLat(lat);
        return r;
    }

    @Test
    void allFourStepsSendTheSpotInWgs84() {
        double[] wgs = CoordUtil.gcj02ToWgs84(118.771, 31.9767);
        List<Map.Entry<String, BiFunction<String, TechnicianActionRequest, Map<String, Object>>>> steps = List.of(
                Map.entry("/api/rms/jis/jisSign", (c, r) -> api.technicianSign(c, r, "tok")),
                Map.entry("/api/rms/jis/jisArrive", (c, r) -> api.technicianArrive(c, r, "tok")),
                Map.entry("/api/rms/jis/jisStart", (c, r) -> api.technicianStart(c, r, "tok")),
                Map.entry("/api/rms/jis/jisComplete", (c, r) -> api.technicianComplete(c, r, "tok")));
        for (var step : steps) {
            step.getValue().apply("2612142700001", at(118.771, 31.9767));
            Map<String, Object> body = sentBody(step.getKey());
            assertEquals(wgs[0], (Double) body.get("rescueRealAddressLon"), 1e-12, step.getKey());
            assertEquals(wgs[1], (Double) body.get("rescueRealAddressLat"), 1e-12, step.getKey());
            // 南京一带 GCJ-02 与 WGS-84 差几百米：确实转过了
            assertTrue(Math.abs((Double) body.get("rescueRealAddressLon") - 118.771) > 0.003, step.getKey());
            // 转回去还是原来的高德坐标
            double[] back = CoordUtil.wgs84ToGcj02(wgs[0], wgs[1]);
            assertEquals(118.771, back[0], 1e-7);
            assertEquals(31.9767, back[1], 1e-7);
        }
    }

    @Test
    void missingSpotStaysMissing() {
        api.technicianArrive("2612142700001", at(null, null), "tok");
        Map<String, Object> body = sentBody("/api/rms/jis/jisArrive");
        assertNull(body.get("rescueRealAddressLon"));
        assertNull(body.get("rescueRealAddressLat"));
    }

    @Test
    void spotOutsideChinaIsSentAsIs() {
        api.technicianSign("2612142700001", at(-122.4194, 37.7749), "tok");
        Map<String, Object> body = sentBody("/api/rms/jis/jisSign");
        assertEquals(-122.4194, (Double) body.get("rescueRealAddressLon"), 0);
        assertEquals(37.7749, (Double) body.get("rescueRealAddressLat"), 0);
    }
}
