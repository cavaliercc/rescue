package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.service.ManualTokenService;
import org.bouncycastle.jcajce.provider.asymmetric.ec.BCECPublicKey;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 平台账号登录：没配密码不去平台试；App 技师的密码写明文、写密文都行，各用各的设备标识 */
class ExternalAuthLoginTest {

    private static final String CIPHER = "ab".repeat(104);

    private RestTemplate http;
    private ExternalAuthController auth;
    /** 平台收到的登录请求：账号 → 请求体 */
    private final Map<String, Map<String, Object>> logins = new LinkedHashMap<>();
    /** 平台拒绝登录时回的话，null = 让登 */
    private String refusal;

    @BeforeEach
    void setUp() {
        http = mock(RestTemplate.class);
        auth = new ExternalAuthController(http, mock(ManualTokenService.class));
        set(Map.of("baseUrl", "http://sos", "defaultLoginName", "op", "defaultPassword", "pw", "verifyCode", "1", "csLoginName", "cs", "csPassword", "",
                "adminLoginName", "adm", "adminPassword", "", "extraAppTechs", ""));
        ReflectionTestUtils.setField(auth, "tokenTtlMinutes", 60L);
        set(Map.of("appLoginName", "139", "appPassword", CIPHER, "appUuid", "u1", "appDeviceToken", "d1",
                "appLoginName2", "138", "appPassword2", "plain-pw", "appUuid2", "u2", "appDeviceToken2", "d2"));
    }

    private void set(Map<String, String> fields) {
        fields.forEach((k, v) -> ReflectionTestUtils.setField(auth, k, v));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void platformAnswers() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC", new BouncyCastleProvider());
        g.initialize(new ECGenParameterSpec("sm2p256v1"));
        String key = HexFormat.of().formatHex(((BCECPublicKey) g.generateKeyPair().getPublic()).getQ().getEncoded(false));
        when(http.getForEntity("http://sos/api/auth/fetchVerifyCode", Map.class)).thenReturn(ResponseEntity.ok((Map) Map.of("requestId", "r")));
        when(http.getForEntity("http://sos/api/auth/openApi/getPublicKey", Map.class)).thenReturn(ResponseEntity.ok((Map) Map.of("publicKey", key)));
        when(http.exchange(anyString(), any(HttpMethod.class), any(), eq(Map.class))).thenAnswer(inv -> {
            Map<String, Object> body = ((HttpEntity<Map<String, Object>>) inv.getArgument(2)).getBody();
            if (refusal != null) return ResponseEntity.ok((Map) Map.of("retCode", 10001, "retMsg", refusal));
            logins.put(String.valueOf(body.get("loginName")), body);
            return ResponseEntity.ok((Map) Map.of("retCode", 1, "token", "t-" + body.get("loginName")));
        });
    }

    @Test
    void withoutAPasswordThePlatformIsNeverAsked() {
        set(Map.of("defaultPassword", ""));
        ApiResponse<Map<String, Object>> r = auth.login(null);
        assertTrue(r.getMsg().startsWith("没有配平台账号 op 的密码"), r.getMsg());
        assertNull(auth.getCachedToken());
        assertTrue(auth.operatorLoginFailure().contains("没有配平台账号 op 的密码"), auth.operatorLoginFailure());
        assertNull(auth.getCsToken(false), "客服、管理员沿用坐席密码，也就没有");
        assertNull(auth.getAdminToken(true));
        verifyNoInteractions(http);
    }

    @Test
    void thePlatformsReasonIsShownUntilALoginWorks() throws Exception {
        platformAnswers();
        refusal = "用户名或密码错误";
        assertNull(auth.getCachedToken());
        assertTrue(auth.operatorLoginFailure().contains("用户名或密码错误"), auth.operatorLoginFailure());
        refusal = null;
        assertEquals("t-op", auth.getCachedToken());
        assertFalse(auth.operatorLoginFailure().contains("密码错误"), auth.operatorLoginFailure());
    }

    @Test
    void customerServiceUsesItsOwnPasswordEvenWhenTheOperatorHasNone() throws Exception {
        platformAnswers();
        set(Map.of("defaultPassword", "", "csPassword", "cs-pw"));
        assertEquals("t-cs", auth.getCsToken(false));
        assertNull(auth.getCachedToken());
    }

    @Test
    void technicianWithoutAFullSetOfSettingsIsNotLoggedIn() {
        for (String missing : new String[]{"appLoginName", "appPassword", "appUuid", "appDeviceToken"}) {
            String old = (String) ReflectionTestUtils.getField(auth, missing);
            set(Map.of(missing, ""));
            assertTrue(auth.appLogin("hu").getMsg().contains("EXTERNAL_RESCUE_APP_"), missing);
            set(Map.of(missing, old));
        }
        set(Map.of("appUuid2", ""));
        assertTrue(auth.appLogin("chen").getMsg().contains("没配全"), "不能借用第一位的设备标识，会互相挤下线");
        verifyNoInteractions(http);
    }

    @Test
    void ciphertextGoesOutAsItIsAndPlainTextIsEncrypted() throws Exception {
        platformAnswers();
        assertEquals("t-139", auth.appLogin("hu").getData().get("token"));
        assertEquals("t-138", auth.appLogin("chen").getData().get("token"));
        assertEquals(CIPHER, logins.get("139").get("password"));
        assertTrue(String.valueOf(logins.get("138").get("password")).matches("[0-9a-fA-F]{194,}"));
        assertEquals("u1/d1", logins.get("139").get("appUUID") + "/" + logins.get("139").get("deviceToken"));
        assertEquals("u2/d2", logins.get("138").get("appUUID") + "/" + logins.get("138").get("deviceToken"));
    }
}
