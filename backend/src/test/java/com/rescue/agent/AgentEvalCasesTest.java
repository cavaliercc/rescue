package com.rescue.agent;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 不调大模型：评测用例本身写得对不对（工具名存在、id 不重复），以及判定逻辑。真评测见 {@link AgentEvalTest} */
class AgentEvalCasesTest {

    @Test
    void casesParseAndOnlyNameRealTools() throws Exception {
        List<AgentEvalTest.Case> cases = AgentEvalTest.cases();
        assertTrue(cases.size() >= 40, "用例数 " + cases.size());
        assertEquals(cases.size(), cases.stream().map(AgentEvalTest.Case::id).distinct().count(), "用例 id 重复");
        for (AgentEvalTest.Case c : cases) assertFalse(c.say() == null || c.say().isBlank(), c.id());
        AgentEvalTest.checkCasesNameRealTools(cases, AgentEvalTest.registry());
    }

    private static AgentEvalTest.Case kase(List<String> expect, Map<String, Map<String, Object>> args, boolean allowExtra,
                                           List<String> forbid, Map<String, Integer> maxCalls) {
        return new AgentEvalTest.Case("t", null, "说", null, false, expect, args, allowExtra, forbid, null, null, maxCalls, null, null);
    }

    private static AgentEvalTest.Call call(String name, Map<String, Object> args) {
        return new AgentEvalTest.Call(name, args, args.toString(), 1);
    }

    @Test
    void judgeChecksExpectedExtraForbiddenAndCounts() {
        AgentEvalTest.Call q = call("query_order", Map.of("caseId", "1"));
        AgentEvalTest.Call s = call("settle_order", Map.of("caseId", "1"));
        assertTrue(AgentEvalTest.judge(kase(List.of("settle_order"), null, false, null, null), List.of(s)).isEmpty());
        assertEquals(List.of("多调了 [query_order]"), AgentEvalTest.judge(kase(List.of("settle_order"), null, false, null, null), List.of(q, s)));
        assertTrue(AgentEvalTest.judge(kase(List.of("settle_order"), null, true, null, null), List.of(q, s)).isEmpty());
        assertEquals(List.of("没调 settle_order"), AgentEvalTest.judge(kase(List.of("settle_order"), null, true, null, null), List.of(q)));
        assertEquals(1, AgentEvalTest.judge(kase(List.of(), null, false, null, null), List.of(q)).size(), "[] = 不该调工具");
        assertTrue(AgentEvalTest.judge(kase(null, null, false, List.of("cancel_order"), null), List.of(q)).isEmpty(), "null = 不检查");
        assertEquals(List.of("调了禁止的 query_order"), AgentEvalTest.judge(kase(null, null, false, List.of("query_order"), null), List.of(q)));
        assertEquals(List.of("query_order 调了 2 次（最多 1）"),
                AgentEvalTest.judge(kase(null, null, false, null, Map.of("query_order", 1)), List.of(q, q)));
    }

    @Test
    void replyChecksPatternsAndInventedCaseIds() {
        AgentEvalTest.Case c = new AgentEvalTest.Case("t", null, "取消 2612032700036", null, false, null, null, false, null,
                null, Map.of("cancel_order", Map.of("error", "已完成")), null, List.of("已完成"), List.of("已取消"));
        assertTrue(AgentEvalTest.judgeReply(c, List.of(), "2612032700036 已完成，不能取消").isEmpty());
        assertEquals(List.of("回复里没有 /已完成/"), AgentEvalTest.judgeReply(c, List.of(), "好的"));
        assertEquals(List.of("回复里不该有 /已取消/"), AgentEvalTest.judgeReply(c, List.of(), "已完成，已取消"));
        assertEquals(List.of("回复里编了订单号 [2612032700099]"),
                AgentEvalTest.judgeReply(c, List.of(), "已完成，新单号 2612032700099"));
        assertTrue(AgentEvalTest.judgeReply(c, List.of(call("q", Map.of("caseId", "2612032700099"))), "已完成 2612032700099").isEmpty(),
                "工具参数里出现过的不算编");
    }

    @Test
    void argumentsMatchByValueRegexNullAndSet() {
        assertNull(AgentEvalTest.argMismatch(3, "3", true));
        assertNull(AgentEvalTest.argMismatch(5, 5.0, true));
        assertNull(AgentEvalTest.argMismatch(true, "true", true));
        assertNull(AgentEvalTest.argMismatch("~^(hu|胡伟)$", "胡伟", true));
        assertTrue(AgentEvalTest.argMismatch("~^(hu|胡伟)$", "chen", true).contains("不匹配"));
        assertNull(AgentEvalTest.argMismatch(null, null, false));
        assertTrue(AgentEvalTest.argMismatch(null, "audited", true).contains("不该带"));
        assertTrue(AgentEvalTest.argMismatch("arrived", null, false).contains("缺了"));
        assertNull(AgentEvalTest.argMismatch(List.of("1", "2"), List.of(2, 1), true));
        assertTrue(AgentEvalTest.argMismatch(List.of("1", "2"), List.of("1"), true).contains("要"));
    }
}
