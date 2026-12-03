package com.rescue.agent;

import com.rescue.service.ProblemReportRecordService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReportStageHookTest {

    @Test
    void aReportPlanSurvivesTheDatabase() {
        ReportFiling.Plan plan = new ReportFiling.Plan("2612020000001", 1069, 1,
                new ProblemReportRecordService.SceneOption("转预约", "报备预约", 0, "预约时间", true, "全部客户"),
                null, "2026-12-03 10:30:00", null, null, null, null, "供应商已调度，搭电");
        String json = ReportStageHook.payload(plan);
        assertEquals(plan, ReportStageHook.plan(json));
    }
}
