package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 建单结果要分清「平台没收」和「不知道收没收」：后者重发前要先查，平台订单删不掉 */
class ExternalOrderControllerCreateTest {

    private final RestTemplate rest = mock(RestTemplate.class);
    private final ExternalOrderController controller = new ExternalOrderController(rest, null, null, null, null);

    private int codeWhen(RuntimeException e) {
        when(rest.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class))).thenThrow(e);
        return controller.createOrder(Map.of("vehNo", "苏A1"), "t").getCode();
    }

    private ApiResponse<Object> answered(Map<String, Object> body) {
        org.mockito.Mockito.doReturn(ResponseEntity.ok(body)).when(rest)
                .exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class));
        return controller.createOrder(Map.of("vehNo", "苏A1"), "t");
    }

    @Test
    void aTimeoutOrServerErrorLeavesTheResultUnknown() {
        assertEquals(ExternalOrderController.NO_ANSWER, codeWhen(new ResourceAccessException("读超时", new SocketTimeoutException("Read timed out"))));
    }

    @Test
    void aBrokenServerAlsoLeavesItUnknown() {
        assertEquals(ExternalOrderController.NO_ANSWER, codeWhen(new HttpServerErrorException(HttpStatus.BAD_GATEWAY)));
    }

    @Test
    void anEmptyAnswerIsUnknownToo() {
        assertEquals(ExternalOrderController.NO_ANSWER, answered(null).getCode());
    }

    @Test
    void neverConnectedMeansNotSent() {
        for (IOException e : List.of(new ConnectException("Connection refused"), new SocketTimeoutException("Connect timed out"),
                new UnknownHostException("sos"), new NoRouteToHostException("No route to host"))) {
            org.mockito.Mockito.reset(rest);
            assertEquals(ExternalOrderController.NOT_SENT, codeWhen(new ResourceAccessException("连不上", e)), e.toString());
        }
    }

    @Test
    void refusedRequestsWereNotAccepted() {
        assertEquals(ExternalOrderController.NOT_SENT, codeWhen(new HttpClientErrorException(HttpStatus.UNAUTHORIZED)));
    }

    @Test
    void aBusinessErrorIsAPlainFailure() {
        ApiResponse<Object> r = answered(Map.of("retCode", 10001, "retMsg", "未开通该项目"));
        assertEquals(500, r.getCode());
        assertEquals("未开通该项目", r.getMsg());
        assertEquals(200, answered(Map.of("retCode", 1, "caseId", "2612230000001")).getCode());
    }
}
