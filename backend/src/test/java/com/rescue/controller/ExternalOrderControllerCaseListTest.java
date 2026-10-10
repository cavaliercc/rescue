package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExternalOrderControllerCaseListTest {

    @Test
    void returnsTheListOnSuccess() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("retCode", 1);
        body.put("retMsg", "Operate Successful!");
        body.put("list", List.of(Map.of("caseId", "2609212700025", "caseStatusName", "救援中")));

        ApiResponse<Object> resp = ExternalOrderController.interpretCaseIdList(body);

        assertEquals(200, resp.getCode());
        List<?> list = assertInstanceOf(List.class, resp.getData());
        assertEquals(1, list.size());
    }

    @Test
    void treats4098AsAnEmptyList() {
        Map<String, Object> body = Map.of("retCode", 4098, "retMsg", "未查询到满足条件的数据");

        ApiResponse<Object> resp = ExternalOrderController.interpretCaseIdList(body);

        assertEquals(200, resp.getCode());
        assertTrue(assertInstanceOf(List.class, resp.getData()).isEmpty());
    }

    @Test
    void treatsOtherRetCodesAsFailure() {
        Map<String, Object> body = Map.of("retCode", 10001, "retMsg", "任务状态已变更");

        ApiResponse<Object> resp = ExternalOrderController.interpretCaseIdList(body);

        assertEquals(500, resp.getCode());
        assertEquals("任务状态已变更", resp.getMsg());
    }

    @Test
    void failsWhenTheBodyIsMissing() {
        ApiResponse<Object> resp = ExternalOrderController.interpretCaseIdList(null);
        assertEquals(500, resp.getCode());
    }
}
