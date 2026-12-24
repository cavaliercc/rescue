package com.rescue.agent;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class ActionLogTest {

    /** 记下每次调用：proposed:<tool> / <status>:<result>:<error> */
    static class Recording implements ActionLog {
        final List<String> events = new ArrayList<>();

        @Override
        public void proposed(PendingActions.Pending p) {
            events.add("proposed:" + p.tool() + ":" + p.owner());
        }

        @Override
        public void finished(String id, String status, Object result, String error, long durationMs) {
            events.add(status + ":" + result + ":" + error);
        }

        @Override
        public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
            return Map.of();
        }
    }

    @Test
    void everyOutcomeOfAnActionIsRecorded() {
        Recording log = new Recording();
        PendingActions pending = new PendingActions(log);

        PendingActions.Pending ok = pending.register("admin", "simulate_order", new PendingActions.Proposal("模拟", "s", () -> "TASK_1"));
        assertEquals("TASK_1", pending.confirm(ok.id(), "admin"));

        PendingActions.Pending bad = pending.register("admin", "submit_report",
                new PendingActions.Proposal("报备", "s", () -> { throw new IllegalStateException("订单已改派"); }));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> pending.confirm(bad.id(), "admin"));
        assertEquals("订单已改派", e.getMessage(), "失败照样抛给页面");

        PendingActions.Pending no = pending.register("bob", "create_orders", new PendingActions.Proposal("建单", "s", () -> "x"));
        pending.cancel(no.id(), "bob");

        assertEquals(List.of(
                "proposed:simulate_order:admin", "done:TASK_1:null",
                "proposed:submit_report:admin", "failed:null:订单已改派",
                "proposed:create_orders:bob", "cancelled:null:null"), log.events);
    }

    @Test
    void someoneElsesConfirmIsRejectedAndNotRecordedAsAnOutcome() {
        Recording log = new Recording();
        PendingActions pending = new PendingActions(log);
        PendingActions.Pending p = pending.register("admin", "task_control", new PendingActions.Proposal("暂停", "s", () -> "ok"));

        assertThrows(AgentException.class, () -> pending.confirm(p.id(), "mallory"));

        assertEquals(List.of("proposed:task_control:admin"), log.events);
    }

    @Test
    void anExpiredActionIsMarkedExpiredWhenTouched() throws Exception {
        Recording log = new Recording();
        PendingActions pending = new PendingActions(log);
        PendingActions.Pending p = pending.register("admin", "simulate_order", new PendingActions.Proposal("模拟", "s", () -> "x"));
        // 把创建时间拨回 11 分钟前
        java.lang.reflect.Field f = PendingActions.class.getDeclaredField("pending");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, PendingActions.Pending> map = (Map<String, PendingActions.Pending>) f.get(pending);
        map.put(p.id(), new PendingActions.Pending(p.id(), p.owner(), p.tool(), p.proposal(),
                Instant.now().minus(PendingActions.TTL).minusSeconds(60)));

        assertThrows(AgentException.class, () -> pending.confirm(p.id(), "admin"));
        assertTrue(log.events.contains("expired:null:null"), log.events.toString());
    }

    @Test
    void aBrokenLogTableNeverBreaksTheActionItself() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        doThrow(new DataAccessResourceFailureException("db down")).when(jdbc).update(anyString(), any(Object[].class));
        JdbcActionLog log = new JdbcActionLog(jdbc, JsonMapper.builderWithJackson2Defaults().build());
        log.init(); // 建表 execute 是 mock 的空操作，ready=true
        PendingActions pending = new PendingActions(log);

        PendingActions.Pending p = pending.register("admin", "simulate_order", new PendingActions.Proposal("模拟", "s", () -> "TASK_9"));
        assertEquals("TASK_9", pending.confirm(p.id(), "admin"));
    }

    @Test
    void resultsAreStoredAsReadableText() {
        JdbcActionLog log = new JdbcActionLog(mock(JdbcTemplate.class), JsonMapper.builderWithJackson2Defaults().build());
        assertEquals("✓ 第 1 单\n成功 1 单", log.resultText(Map.of("done", List.of("✓ 第 1 单", "成功 1 单"))));
        assertEquals("{\"state\":\"paused\"}", log.resultText(Map.of("state", "paused")));
        assertEquals(null, log.resultText(null));
    }
}
