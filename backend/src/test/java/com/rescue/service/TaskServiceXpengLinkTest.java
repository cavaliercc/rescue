package com.rescue.service;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.rescue.dto.task.TaskStartRequest;
import com.rescue.mapper.RescueTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 小鹏同组单：签收 / 到达前查平台联动，已联动的步骤不再点，探测结果记进 linkNote */
class TaskServiceXpengLinkTest {

    private ExternalRescueApiService api;
    private TaskService service;
    private XpengLink link;
    private final Deque<Runnable> ticks = new ArrayDeque<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        api = mock(ExternalRescueApiService.class);
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        when(scheduler.schedule(any(Runnable.class), any(Date.class))).thenAnswer(inv -> {
            ticks.add(inv.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        when(api.reportLocation(anyDouble(), anyDouble(), anyString(), any())).thenReturn(Map.of("code", 200));
        service = new TaskService(api, mock(H5RescueApiService.class), mock(CaseFileService.class),
                mock(ReportSceneService.class), mock(ReportSimulationService.class), mock(RescueTaskMapper.class),
                scheduler, JsonMapper.builderWithJackson2Defaults().build(), mock(JdbcTemplate.class));
        link = mock(XpengLink.class);
        service.setXpengLink(link);
    }

    private String start(String linkGroup) {
        TaskStartRequest req = new TaskStartRequest();
        req.setCaseId("2612060000002");
        req.setWorkId("WB");
        req.setInterval(30);
        req.setSpeed(60.0);
        req.setJisId("101");
        req.setJisName("胡伟");
        req.setEsbToken("tok");
        req.setAutoTechnicianFlow(true);
        req.setUploadPhotos(false);
        req.setStopAfter("arrived");
        req.setLinkGroup(linkGroup);
        List<TaskService.RoutePoint> pts = new ArrayList<>();
        for (int i = 0; i < 8; i++) pts.add(new TaskService.RoutePoint("113.30" + i, "23.10"));
        return service.start(req, pts).getTaskId();
    }

    private void runAllTicks() {
        int n = 0;
        while (!ticks.isEmpty() && n++ < 50) ticks.poll().run();
    }

    @Test
    void aLinkedSignIsSkippedAndAMissingArrivalLinkIsDoneByUs() {
        when(link.probe(eq(XpengLink.Step.SIGN), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new XpengLink.Probe(true, "签收：平台已联动签收（任务状态 30），本系统跳过这一步"));
        when(link.probe(eq(XpengLink.Step.ARRIVE), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new XpengLink.Probe(false, "到达：✗ 联动没生效——同组 A 已到达"));

        String id = start("XP1");
        runAllTicks();

        TaskService.TaskStatus st = service.getStatus(id);
        assertTrue(st.isSigned());
        assertTrue(st.isArrived());
        assertEquals("XP1", st.getLinkGroup());
        verify(api, never()).technicianSign(anyString(), any(), anyString());
        verify(api, times(1)).technicianArrive(anyString(), any(), anyString());
        String[] lines = st.getLinkNote().split("\n");
        assertEquals(2, lines.length, st.getLinkNote());
        assertTrue(lines[0].contains("平台已联动签收"));
        assertTrue(lines[1].contains("✗ 联动没生效"));
    }

    @Test
    void ordinaryOrdersNeverProbe() {
        String id = start(null);
        runAllTicks();

        TaskService.TaskStatus st = service.getStatus(id);
        assertTrue(st.isArrived());
        assertNull(st.getLinkNote());
        verifyNoInteractions(link);
        verify(api).technicianSign(anyString(), any(), anyString());
    }
}
