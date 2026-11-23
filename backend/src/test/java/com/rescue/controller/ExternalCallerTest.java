package com.rescue.controller;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketTimeoutException;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExternalCallerTest {

    @Mock
    private ExternalAuthController auth;

    private ExternalCaller caller;

    @BeforeEach
    void setUp() {
        caller = new ExternalCaller(auth);
    }

    @Test
    void retriesOnceWhenTheTokenIsRejected() {
        when(auth.getCachedToken()).thenReturn("old");
        when(auth.getCachedToken(true)).thenReturn("new");

        ApiResponse<String> resp = caller.call("查询失败", token -> {
            if ("old".equals(token)) {
                throw new HttpClientErrorException(HttpStatus.UNAUTHORIZED);
            }
            return ApiResponse.ok(token);
        });

        assertEquals(200, resp.getCode());
        assertEquals("new", resp.getData());
    }

    @Test
    void doesNotRetryARejectedManualTokenAndFlagsIt() {
        when(auth.getCachedToken()).thenReturn("manual");
        when(auth.usingManualToken()).thenReturn(true);
        AtomicInteger calls = new AtomicInteger();

        ApiResponse<String> resp = caller.call("查询失败", token -> {
            calls.incrementAndGet();
            throw new HttpClientErrorException(HttpStatus.UNAUTHORIZED);
        });

        assertEquals(500, resp.getCode());
        assertEquals(1, calls.get());
        assertTrue(resp.getMsg().contains("顶栏「令牌」"), resp.getMsg());
        verify(auth).markManualTokenRejected("manual");
        verify(auth, never()).getCachedToken(true);
    }

    @Test
    void doesNotRetryOtherHttpErrors() {
        when(auth.getCachedToken()).thenReturn("old");

        ApiResponse<String> resp = caller.call("查询失败", token -> {
            throw new HttpClientErrorException(HttpStatus.BAD_REQUEST);
        });

        assertEquals(500, resp.getCode());
        assertEquals("查询失败: 400 BAD_REQUEST", resp.getMsg());
    }

    @Test
    void reportsTimeoutsWithoutTheExceptionType() {
        when(auth.getCachedToken()).thenReturn("old");

        ApiResponse<String> resp = caller.call("查询失败", token -> {
            throw new ResourceAccessException("timed out", new SocketTimeoutException("read"));
        });

        assertEquals(500, resp.getCode());
        assertEquals("外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT", resp.getMsg());
    }
}
