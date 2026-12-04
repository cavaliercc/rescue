package com.rescue.service;

import com.rescue.controller.ExternalAuthController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** 技师 App 通道的照片走 appUploadSingleImage（字段同真机），之后触发 AI 识图；App 上传被拒时兜底 H5 */
class CaseFileAppUploadTest {

    private static final String BASE = "https://sos.test";
    private MockRestServiceServer server;
    private CaseFileService service;
    private final List<String> progress = new ArrayList<>();

    @TempDir
    Path photoDir;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(photoDir.resolve("a.jpg"), "img");
        RestTemplate rt = new RestTemplate();
        server = MockRestServiceServer.bindTo(rt).build();
        ExternalAuthController auth = mock(ExternalAuthController.class);
        when(auth.getCachedToken()).thenReturn("op-token");
        service = new CaseFileService(rt, auth, mock(H5RescueApiService.class));
        ReflectionTestUtils.setField(service, "baseUrl", BASE);
        ReflectionTestUtils.setField(service, "photoDir", photoDir.toString());
        ReflectionTestUtils.setField(service, "appClientName", "HONOR(KOZ-AL00)");
    }

    private void expectOrderAndConfig() {
        server.expect(requestTo(BASE + "/api/order/queryOrderByCaseId/C1"))
                .andRespond(withSuccess("{\"retCode\":1,\"detail\":{\"caseFromOrgId\":1016,\"caseToOrgId\":1057,\"rescueType\":1,\"rescueCategory\":1}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(allOf(containsString("/api/oms/getRescueSampleImage"), containsString("companyId=1016"), containsString("rescueCategory=1"))))
                .andRespond(withSuccess("{\"retCode\":1,\"list\":[{\"pictureType\":202,\"pictureLabel\":\"技师人车合影\",\"requiredFlag\":1,\"stepIdx\":2}]}", MediaType.APPLICATION_JSON));
    }

    private void run(String jisId) throws Exception {
        CaseFileService.StepUpload req = new CaseFileService.StepUpload("C1", "W1", "tech-token", "陈", 2, 2, "到场照片", null, jisId);
        service.uploadStepPhotosAsync(req, () -> new CaseFileService.PhotoSpot("118.7761754", "31.9746704"), progress::add)
                .get(30, TimeUnit.SECONDS);
    }

    @Test
    void appChannelUsesAppUploadWithTheRealAppFieldsThenAiRecognition() throws Exception {
        expectOrderAndConfig();
        server.expect(requestTo(BASE + "/api/oms/caseFile/appUploadSingleImage"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("esb-token", "tech-token"))
                .andExpect(headerDoesNotExist("from-where"))
                .andExpect(content().string(allOf(
                        containsString("name=\"imgFile\""), containsString("name=\"caseFromOrgId\""),
                        containsString("name=\"fileLon\""), containsString("name=\"fileLat\""),
                        containsString("wgs84"), containsString("name=\"fileTime\""),
                        containsString("HONOR(KOZ-AL00)"), containsString("name=\"operId\""),
                        containsString("23090182000001"), containsString("name=\"fileFromClient\""),
                        containsString("Android"), containsString("name=\"aiCheckPoints\""),
                        not(containsString("name=\"openId\"")))))
                .andRespond(withSuccess("{\"retCode\":1,\"retMsg\":\"ok\",\"fileId\":\"26120410410982000001\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/api/oms/aiImageRecognition/caseAiImgRecognition/C1/26120410410982000001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"retCode\":1}", MediaType.APPLICATION_JSON));

        run("23090182000001");

        server.verify();
        assertTrue(progress.get(progress.size() - 1).contains("1/1"), progress.toString());
    }

    @Test
    void rejectedAppUploadFallsBackToH5() throws Exception {
        expectOrderAndConfig();
        server.expect(requestTo(BASE + "/api/oms/caseFile/appUploadSingleImage"))
                .andRespond(withSuccess("{\"retCode\":-1,\"retMsg\":\"参数错误\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/api/oms/caseFile/getAddressByLonLat")))
                .andRespond(withSuccess("{\"retCode\":1,\"address\":\"南京\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/api/oms/caseFile/uploadImageAndDrawWatermark"))
                .andExpect(header("from-where", "didisosJisH5"))
                .andRespond(withSuccess("{\"retCode\":1}", MediaType.APPLICATION_JSON));

        run("23090182000001");

        server.verify();
        assertTrue(progress.get(progress.size() - 1).contains("1/1"), progress.toString());
    }

    @Test
    void withoutTechnicianAcctIdStaysOnH5() throws Exception {
        expectOrderAndConfig();
        server.expect(requestTo(containsString("/api/oms/caseFile/getAddressByLonLat")))
                .andRespond(withSuccess("{\"retCode\":1,\"address\":\"南京\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/api/oms/caseFile/uploadImageAndDrawWatermark"))
                .andRespond(withSuccess("{\"retCode\":1}", MediaType.APPLICATION_JSON));

        run(null);

        server.verify();
    }

    @Test
    void fileIdIsFoundInCommonResponseShapes() {
        assertEquals("F1", CaseFileService.findFileId(java.util.Map.of("retCode", 1, "fileId", "F1")));
        assertEquals("F2", CaseFileService.findFileId(java.util.Map.of("detail", java.util.Map.of("fileId", "F2"))));
        assertEquals("26120410410982000001", CaseFileService.findFileId(java.util.Map.of("detail", "26120410410982000001")));
        assertNull(CaseFileService.findFileId(java.util.Map.of("retCode", 1)));
    }
}
