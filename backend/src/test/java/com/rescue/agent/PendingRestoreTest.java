package com.rescue.agent;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 后端重启后内存里的确认卡没了：从库里取回、重新预检，说明一字不差才执行 */
class PendingRestoreTest {

    static class StoredLog implements ActionLog {
        ActionLog.Stored stored;
        final List<String> events = new ArrayList<>();

        @Override
        public void proposed(PendingActions.Pending p) {
            events.add("proposed:" + p.args());
        }

        @Override
        public void finished(String id, String status, Object result, String error, long durationMs) {
            events.add(status + ":" + result + (error == null ? "" : ":" + error));
        }

        @Override
        public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
            return Map.of();
        }

        @Override
        public Stored takeStored(String id, String owner) {
            Stored s = stored;
            stored = null; // 取出即没有（库里是 pending → executing）
            return s != null && s.owner().equals(owner) ? s : null;
        }
    }

    private static ActionLog.Stored row(String summary, Instant at) {
        return new ActionLog.Stored("A1", "admin", "task_control", "暂停任务", summary, "{\"action\":\"pause\"}", at);
    }

    @Test
    void argsAreKeptWhenRegistering() {
        StoredLog log = new StoredLog();
        PendingActions p = new PendingActions(log);
        p.register("admin", "task_control", new PendingActions.Proposal("t", "s", () -> "x"), "{\"a\":1}");
        p.register("admin", "task_control", new PendingActions.Proposal("t", "s", () -> "x"));
        assertEquals(List.of("proposed:{\"a\":1}", "proposed:{}"), log.events);
    }

    @Test
    void aCardFromBeforeTheRestartRunsWhenThePreviewIsUnchanged() {
        StoredLog log = new StoredLog();
        log.stored = row("暂停 TASK_1\n· 第二行", Instant.now().minus(Duration.ofMinutes(2)));
        PendingActions p = new PendingActions(log);
        List<String> replanned = new ArrayList<>();
        p.setReplanner((tool, args) -> {
            replanned.add(tool + " " + args);
            return new PendingActions.Proposal("暂停任务", "暂停 TASK_1\n· 第二行", () -> "paused");
        });

        assertEquals("paused", p.confirm("A1", "admin"));
        assertEquals(List.of("task_control {\"action\":\"pause\"}"), replanned);
        assertEquals("done:paused", log.events.get(0));
        assertThrows(AgentException.class, () -> p.confirm("A1", "admin"), "取出即移除，不会执行第二次");
    }

    @Test
    void aChangedPreviewIsNotExecuted() {
        StoredLog log = new StoredLog();
        log.stored = row("建 1 单\n· 苏A12345 张三", Instant.now());
        PendingActions p = new PendingActions(log);
        p.setReplanner((tool, args) -> new PendingActions.Proposal("建单", "建 1 单\n· 苏B99999 李四",
                () -> { throw new AssertionError("不能执行"); }));

        AgentException e = assertThrows(AgentException.class, () -> p.confirm("A1", "admin"));
        assertTrue(e.getMessage().contains("卡上：· 苏A12345 张三"), e.getMessage());
        assertTrue(e.getMessage().contains("现在：· 苏B99999 李四"), e.getMessage());
        assertTrue(log.events.get(0).startsWith("failed:null:后端重启过"));
    }

    @Test
    void aPreviewThatNoLongerPassesIsReported() {
        StoredLog log = new StoredLog();
        log.stored = row("s", Instant.now());
        PendingActions p = new PendingActions(log);
        p.setReplanner((tool, args) -> { throw new IllegalStateException("订单已完成"); });
        AgentException e = assertThrows(AgentException.class, () -> p.confirm("A1", "admin"));
        assertTrue(e.getMessage().endsWith("订单已完成"), e.getMessage());
    }

    @Test
    void oldCardsExpireAndCancellingNeedsNoReplan() {
        StoredLog log = new StoredLog();
        log.stored = row("s", Instant.now().minus(Duration.ofMinutes(11)));
        PendingActions p = new PendingActions(log);
        assertThrows(AgentException.class, () -> p.confirm("A1", "admin"));
        assertEquals("expired:null", log.events.get(0));

        log.stored = row("s", Instant.now());
        p.setReplanner((tool, args) -> { throw new AssertionError("取消不用重新预检"); });
        p.cancel("A1", "admin");
        assertEquals("cancelled:null", log.events.get(1));
    }

    @Test
    void someoneElsesCardIsNotFound() {
        StoredLog log = new StoredLog();
        log.stored = row("s", Instant.now());
        PendingActions p = new PendingActions(log);
        assertThrows(AgentException.class, () -> p.confirm("A1", "bob"));
    }

    @Test
    void aTruncatedStoredSummaryStillMatches() {
        assertTrue(PendingActions.sameSummary("abc…", "abcdef"));
        assertTrue(!PendingActions.sameSummary("abc", "abcdef"));
    }
}
