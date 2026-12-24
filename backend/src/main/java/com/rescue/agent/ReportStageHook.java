package com.rescue.agent;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.service.StageHookHandler;
import com.rescue.service.TaskService;
import org.springframework.stereotype.Component;

/**
 * simulate_order 的「过程中报备」：确认卡上定好的 {@link ReportFiling.Plan} 存成 JSON 挂在任务的某一步，
 * 走到那一步时原样提交。钩子落库，后端重启后照样触发。
 */
@Component
public class ReportStageHook implements StageHookHandler {

    public static final String KIND = "report";
    private static final ObjectMapper JSON = JsonMapper.builderWithJackson2Defaults()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false).build();

    private final ReportFiling reportFiling;

    public ReportStageHook(ReportFiling reportFiling, TaskService taskService) {
        this.reportFiling = reportFiling;
        taskService.registerHookHandler(this);
    }

    public static String payload(ReportFiling.Plan plan) {
        try {
            return JSON.writeValueAsString(plan);
        } catch (JacksonException e) {
            throw new IllegalStateException("报备内容存不下来：" + e.getMessage(), e);
        }
    }

    static ReportFiling.Plan plan(String payload) {
        try {
            return JSON.readValue(payload, ReportFiling.Plan.class);
        } catch (JacksonException e) {
            throw new IllegalStateException("报备内容读不出来：" + e.getMessage(), e);
        }
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public String run(String payload) {
        return reportFiling.runText(plan(payload));
    }
}
