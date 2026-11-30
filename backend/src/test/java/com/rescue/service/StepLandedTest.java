package com.rescue.service;

import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StepLandedTest {

    @Test
    @SuppressWarnings("unchecked")
    void aStepThatErroredButLandedOnThePlatformCountsAsDone() {
        ExternalOrderController orders = mock(ExternalOrderController.class);
        ObjectProvider<ExternalOrderController> p = mock(ObjectProvider.class);
        when(p.getObject()).thenReturn(orders);
        // 2611302700024 的实际情况：别家两个已取消的任务 + 本系统的新任务已到达
        when(orders.queryRescueTaskListByCaseId("C")).thenReturn(ApiResponse.ok(Map.of("retCode", 1, "list", List.of(
                Map.of("taskId", "OLD", "taskStatus", 40),
                Map.of("taskId", "W26", "taskStatus", 32)))));
        StepLanded landed = new StepLanded(p);

        assertTrue(landed.landed("jisSign", "C", "W26"));
        assertTrue(landed.landed("jisArrive", "C", "W26"));
        assertFalse(landed.landed("jisStart", "C", "W26"), "还没开始");
        assertFalse(landed.landed("jisArrive", "C", "OLD"), "已取消的任务不算");
        assertFalse(landed.landed("jisArrive", "C", "NOPE"));

        when(orders.queryOrder("C")).thenReturn(ApiResponse.ok(Map.of("caseStatus", 25)));
        assertFalse(landed.landed("jisComplete", "C", "W26"));
        when(orders.queryOrder("C")).thenReturn(ApiResponse.ok(Map.of("caseStatus", 36)));
        assertTrue(landed.landed("jisComplete", "C", "W26"));

        when(orders.queryRescueTaskListByCaseId("C")).thenThrow(new RuntimeException("timeout"));
        assertFalse(landed.landed("jisArrive", "C", "W26"), "查不了就当没成");
    }
}
