package com.rescue.controller;

import com.rescue.agent.RescueAgentTools;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 返回体照 2026-12-23 真实平台的原样 */
class ExternalOrderControllerQueryTest {

    private ApiResponse<Object> whenPlatformSays(Map<String, Object> answer) {
        RestTemplate rest = mock(RestTemplate.class);
        ExternalAuthController auth = mock(ExternalAuthController.class);
        when(auth.getCachedToken()).thenReturn("tok");
        when(rest.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(Object.class))).thenReturn(ResponseEntity.ok(answer));
        return new ExternalOrderController(rest, auth, new ExternalCaller(auth), null, null).queryOrderManage(Map.of());
    }

    @Test
    void noMatchingOrdersIsAnEmptyListNotAnError() {
        ApiResponse<Object> r = whenPlatformSays(Map.of("retCode", 4098, "retMsg", "未查询到满足条件的数据", "list", List.of(),
                "totalNum", 0, "curRecordNum", 0, "nextStartRow", 0));
        assertEquals(200, r.getCode());
        assertEquals(List.of(), RescueAgentTools.rowsOf(r.getData()));
        assertEquals(0, ((Map<?, ?>) r.getData()).get("totalNum"));
    }

    @Test
    void aRefusedConditionIsStillAnError() {
        ApiResponse<Object> r = whenPlatformSays(Map.of("retCode", 99, "retMsg", "【2025-12-24，2026-12-24】 请缩小查询时间范围！"));
        assertNotEquals(200, r.getCode());
        assertEquals("【2025-12-24，2026-12-24】 请缩小查询时间范围！", r.getMsg());
    }
}
