package com.rescue.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.ProblemReportCfgController;
import com.rescue.controller.ReportController;
import com.rescue.dto.ApiResponse;
import com.rescue.service.ReportSimulationService;
import com.rescue.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RescueAgentToolsTest {

    private ExternalOrderController orders;
    private RescueAgentTools tools;

    @BeforeEach
    void setUp() {
        orders = mock(ExternalOrderController.class);
        tools = new RescueAgentTools(
                orders,
                mock(ExternalAuthController.class),
                mock(TaskService.class),
                mock(ReportController.class),
                mock(ProblemReportCfgController.class),
                mock(ReportSimulationService.class),
                mock(OrderSimulation.class),
                mock(OrderCreation.class),
                mock(BatchSimulation.class),
                mock(ReportFiling.class),
                mock(ActionLog.class),
                mock(OrderResume.class),
                mock(OrderClosing.class),
                mock(TechBusy.class),
                mock(OrderDispatch.class),
                mock(OrderOperations.class),
                mock(OrderAudit.class),
                mock(OrderDuty.class),
                mock(OrderRespond.class),
                new ObjectMapper());
    }

    @Test
    void resolveCaseIdPassesThroughNumericCaseId() {
        assertEquals("2612012700023", tools.resolveCaseId(" 2612012700023 "));
        verify(orders, never()).queryCaseIdListByKey(anyString());
    }

    @Test
    void resolveCaseIdLooksUpExternalOrderKey() {
        when(orders.queryCaseIdListByKey("HGDD2612010001")).thenReturn(ApiResponse.ok(Map.of(
                "list", List.of(Map.of(
                        "caseId", "2612012700023",
                        "vehNo", "川AET760",
                        "caseStatusName", "未派单"
                ))
        )));

        assertEquals("2612012700023", tools.resolveCaseId("HGDD2612010001"));
        verify(orders).queryCaseIdListByKey("HGDD2612010001");
    }

    @Test
    void resolveCaseIdThrowsWhenNotFound() {
        when(orders.queryCaseIdListByKey("HGDD9999999999")).thenReturn(ApiResponse.ok(List.of()));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> tools.resolveCaseId("HGDD9999999999"));
        assertTrue(ex.getMessage().contains("HGDD9999999999"));
        assertTrue(ex.getMessage().contains("查不到"));
    }

    @Test
    void resolveCaseIdThrowsWithCandidatesWhenMultipleHits() {
        when(orders.queryCaseIdListByKey("川AET760")).thenReturn(ApiResponse.ok(List.of(
                Map.of("caseId", "2612012700023", "vehNo", "川AET760", "caseStatusName", "未派单"),
                Map.of("caseId", "2612012700099", "vehNo", "川AET760", "caseStatusName", "已完成")
        )));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> tools.resolveCaseId("川AET760"));
        assertTrue(ex.getMessage().contains("2612012700023"));
        assertTrue(ex.getMessage().contains("2612012700099"));
    }
}
