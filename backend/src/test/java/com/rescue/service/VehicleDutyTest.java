package com.rescue.service;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** 坐席监控地图上查技师上班状态 + 按技师 App 接口报车辆位置；报文照 2026-12-13 用 879 / 胡伟 实测的 */
class VehicleDutyTest {

    private static final String BASE = "https://sos.test";
    private MockRestServiceServer server;
    private VehicleDuty duty;
    private ExternalRescueApiService api;

    @BeforeEach
    void setUp() {
        RestTemplate rt = new RestTemplate();
        server = MockRestServiceServer.bindTo(rt).build();
        ExternalAuthController auth = mock(ExternalAuthController.class);
        when(auth.getCachedToken()).thenReturn("op-token");
        duty = new VehicleDuty(new ExternalCaller(auth), rt, BASE);
        api = new ExternalRescueApiService(rt);
        ReflectionTestUtils.setField(api, "baseUrl", BASE);
    }

    private void expectCompany() {
        server.expect(ExpectedCount.once(), requestTo(BASE + "/api/oms/monitorCenter/jis/jisInfo/J1"))
                .andRespond(withSuccess("{\"retCode\":1,\"data\":{\"companyId\":1057}}", MediaType.APPLICATION_JSON));
    }

    private void expectVehicles(String duty, int live) {
        server.expect(ExpectedCount.once(), requestTo(BASE + "/api/oms/monitorCenter/agent"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("esb-token", "op-token"))
                .andExpect(jsonPath("$.supplierCompanyId").value(1057))
                .andRespond(withSuccess("{\"retCode\":1,\"vehList\":["
                        + "{\"vehId\":120,\"vehNo\":\"苏A98C32\",\"jisId\":\"J2\",\"jisName\":\"技师王\",\"companyId\":1057,\"jisOnDuty\":\"未上班\",\"jisLiveStatus\":0},"
                        + "{\"vehId\":879,\"vehNo\":\"苏A88888\",\"jisId\":\"J1\",\"jisName\":\"胡伟\",\"companyId\":1057,\"companyName\":\"123(2级)\","
                        + "\"jisOnDuty\":" + (duty == null ? "null" : "\"" + duty + "\"") + ",\"jisLiveStatus\":" + live + "}]}", MediaType.APPLICATION_JSON));
    }

    @Test
    void readsTheDutyOfTheVehicleAndQueriesOnceForOrdersRunningTogether() {
        expectCompany();
        expectVehicles("接单中", 1);

        VehicleDuty.Vehicle v = duty.find("879", "J1");
        assertEquals(new VehicleDuty.Vehicle("879", "苏A88888", "J1", "胡伟", 1057, "123", "接单中", 1), v);
        assertTrue(v.onDuty());
        assertEquals(v, duty.find("879", "J1"));
        assertNull(duty.find("120", "J1"), "车绑的是别的技师");
        server.verify();
    }

    @Test
    void offDutyAndUnknownBothCountAsNotOnDuty() {
        for (String d : new String[]{"未上班", "", null}) {
            assertFalse(new VehicleDuty.Vehicle("1", "", "J", "", 1, "", d, 0).onDuty());
        }
        assertTrue(new VehicleDuty.Vehicle("1", "", "J", "", 1, "", "上班中", 0).onDuty());
    }

    @Test
    void platformErrorIsNotReadAsOffDuty() {
        expectCompany();
        server.expect(requestTo(BASE + "/api/oms/monitorCenter/agent"))
                .andRespond(withSuccess("{\"retCode\":10,\"retMsg\":\"不合法的参数！\"}", MediaType.APPLICATION_JSON));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> duty.find("879", "J1"));
        assertTrue(e.getMessage().contains("不合法的参数"));
    }

    @Test
    void vehiclePositionGoesToTheAppInterfaceAndKeepsTheDutyState() {
        server.expect(requestTo(BASE + "/api/app-gw/didisosApp/uploadAppCurPosition"))
                .andExpect(header("esb-token", "tech-token"))
                .andExpect(jsonPath("$.vehId").value("879"))
                .andExpect(jsonPath("$.vehNo").value("苏A88888"))
                .andExpect(jsonPath("$.jisId").value("J1"))
                .andExpect(jsonPath("$.companyId").value(1057))
                .andExpect(jsonPath("$.workStatus").value(1))
                .andExpect(jsonPath("$.liveStatus").value(0))
                .andExpect(jsonPath("$.position.lon").value(118.803))
                .andExpect(jsonPath("$.position.lat").value(32.054))
                .andExpect(jsonPath("$.position.type").value("wgs84"))
                .andRespond(withSuccess("{\"retCode\":1}", MediaType.APPLICATION_JSON));
        api.reportVehPosition(new VehicleDuty.Vehicle("879", "苏A88888", "J1", "胡伟", 1057, "123", "上班中", 0),
                118.803, 32.054, null, "tech-token");
        server.verify();
    }

    @Test
    void theInterfaceItselfRefusesAnOffDutyTechnician() {
        assertThrows(IllegalArgumentException.class, () -> api.reportVehPosition(
                new VehicleDuty.Vehicle("879", "苏A88888", "J1", "胡伟", 1057, "123", "未上班", 0), 118.8, 32.0, null, "t"));
        server.verify();
    }

    @Test
    void clockingOffSendsBothStatesAsZeroAndClockingInBothAsOne() {
        VehicleDuty.Vehicle off = new VehicleDuty.Vehicle("879", "苏A88888", "J1", "胡伟", 1057, "123", "未上班", 0);
        for (int state : new int[]{1, 0}) {
            server.expect(requestTo(BASE + "/api/app-gw/didisosApp/uploadAppCurPosition"))
                    .andExpect(jsonPath("$.workStatus").value(state))
                    .andExpect(jsonPath("$.liveStatus").value(state))
                    .andRespond(withSuccess("{\"retCode\":1}", MediaType.APPLICATION_JSON));
        }
        api.reportVehPosition(off.clockedIn(), 118.8, 32.0, null, "t");
        api.clockOff(off, 118.8, 32.0, null, "t");
        server.verify();
    }

    @Test
    void theByVehicleReportCarriesNoDutyState() {
        server.expect(requestTo(BASE + "/api/rms/addRescueAppPosPoints"))
                .andExpect(header("esb-token", "tech-token"))
                .andExpect(jsonPath("$.vehId").value(879))
                .andExpect(jsonPath("$.gpsContent.lon").value(118.803))
                .andExpect(jsonPath("$.gpsContent.type").value("wgs84"))
                .andExpect(jsonPath("$.workStatus").doesNotExist())
                .andExpect(jsonPath("$.liveStatus").doesNotExist())
                .andRespond(withSuccess("{\"retCode\":1}", MediaType.APPLICATION_JSON));
        api.reportVehPoint("879", 118.803, 32.054, "tech-token");
        server.verify();
    }

    @Test
    void aRejectedPositionIsNotSwallowed() {
        server.expect(requestTo(BASE + "/api/app-gw/didisosApp/uploadAppCurPosition"))
                .andRespond(withSuccess("{\"retCode\":-996,\"retMsg\":\"请求头缺少esb-token\"}", MediaType.APPLICATION_JSON));
        assertThrows(RuntimeException.class, () -> api.reportVehPosition(
                new VehicleDuty.Vehicle("879", "苏A88888", "J1", "胡伟", 1057, "123", "接单中", 1), 118.8, 32.0, null, "t"));
    }
}
