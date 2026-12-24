package com.rescue.agent;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class ExternalNotifierTest {

    private record Got(String query, JsonNode body) {
    }

    private HttpServer server;
    private String url;
    private final BlockingQueue<Got> got = new LinkedBlockingQueue<>();
    private final Deque<String> replies = new ArrayDeque<>();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            got.add(new Got(ex.getRequestURI().getRawQuery(), JsonMapper.builderWithJackson2Defaults().build().readTree(ex.getRequestBody())));
            byte[] b = (replies.isEmpty() ? "{\"code\":0,\"errcode\":0}" : replies.poll()).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook/SECRET-PATH?access_token=t";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private ExternalNotifier notifier(String secret, ExternalNotifier.Kind kind) {
        ExternalNotifier n = new ExternalNotifier(url, secret, kind);
        n.retryWaitMs = 0;
        return n;
    }

    @Test
    void theKindComesFromTheHostAndAnythingElseIsOff() {
        assertEquals(ExternalNotifier.Kind.FEISHU, ExternalNotifier.kindOf("https://open.feishu.cn/open-apis/bot/v2/hook/x"));
        assertEquals(ExternalNotifier.Kind.DINGTALK, ExternalNotifier.kindOf(" https://oapi.dingtalk.com/robot/send?access_token=x "));
        assertEquals(ExternalNotifier.Kind.WECOM, ExternalNotifier.kindOf("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=x"));
        for (String bad : new String[]{null, "", "http://open.feishu.cn/x", "https://open.feishu.cn.evil.com/x", "not a url"}) {
            assertNull(ExternalNotifier.kindOf(bad), bad);
        }
        assertFalse(new ExternalNotifier("", "").enabled());
        assertThrows(AgentException.class, () -> new ExternalNotifier("", "").test("admin"));
    }

    @Test
    void eachPlatformGetsItsOwnFormatAndSignature() throws Exception {
        notifier("s", ExternalNotifier.Kind.FEISHU).test("admin");
        JsonNode f = got.take().body();
        assertEquals("text", f.get("msg_type").asString());
        assertTrue(f.at("/content/text").asString().contains("测试通知"));
        assertEquals(ExternalNotifier.hmac(f.get("timestamp").asString() + "\ns", ""), f.get("sign").asString());

        notifier("s", ExternalNotifier.Kind.DINGTALK).test("admin");
        Got d = got.take();
        assertTrue(d.body().at("/text/content").asString().contains("救援辅助系统"));
        String ts = d.query().replaceAll(".*&timestamp=(\\d+)&.*", "$1");
        assertEquals(ExternalNotifier.hmac("s", ts + "\ns"),
                URLDecoder.decode(d.query().replaceAll(".*&sign=", ""), StandardCharsets.UTF_8), "只编码一次");

        notifier("", ExternalNotifier.Kind.WECOM).test("admin");
        Got w = got.take();
        assertEquals("text", w.body().get("msgtype").asString());
        assertEquals("access_token=t", w.query());
    }

    @Test
    void aRefusalIsReportedWithoutLeakingTheAddress() {
        replies.add("{\"code\":19021,\"msg\":\"sign match fail\"}");
        AgentException e = assertThrows(AgentException.class, () -> notifier("s", ExternalNotifier.Kind.FEISHU).test("admin"));
        assertTrue(e.getMessage().contains("sign match fail"), e.getMessage());
        server.stop(0);
        e = assertThrows(AgentException.class, () -> notifier("s", ExternalNotifier.Kind.FEISHU).test("admin"));
        assertTrue(e.getMessage().contains("连不上") && !e.getMessage().contains("SECRET-PATH"), e.getMessage());
    }

    @Test
    void onlyFinishedBackgroundWorkIsSentAndAFailureIsRetried() throws Exception {
        JdbcActionLog log = new JdbcActionLog(mock(JdbcTemplate.class), JsonMapper.builderWithJackson2Defaults().build());
        log.setNotifier(notifier("", ExternalNotifier.Kind.WECOM));
        replies.add("{\"errcode\":45009,\"errmsg\":\"busy\"}");
        finish(log, "1", "模拟一单", "done");
        finish(log, "2", "核算（后台等待后执行）", "cancelled");
        finish(log, "3", "批量模拟 BATCH_1 2 单（后台跑完）", "done");
        assertNotNull(got.poll(5, TimeUnit.SECONDS));
        Got second = got.poll(5, TimeUnit.SECONDS);
        assertTrue(second.body().at("/text/content").asString().contains("BATCH_1"));
        assertNull(got.poll(300, TimeUnit.MILLISECONDS), "普通操作和撤销的不发");
    }

    private static void finish(JdbcActionLog log, String id, String title, String status) {
        log.proposed(new PendingActions.Pending(id, "admin", "simulate_orders",
                new PendingActions.Proposal(title, "s", () -> null), Instant.now()));
        log.finished(id, status, Map.of("done", List.of("✓ A：已跑完", "跑完：成功 1 单，失败 0 单")), null, 0);
    }

    @Test
    void theMessageNamesWhatWentWrongAndDropsTheServerPath() {
        String m = ExternalNotifier.message("admin", "simulate_orders", "批量模拟 B 2 单（后台跑完）", "done",
                "✓ A（胡伟）：已跑完\n· B（陈）：等技师空闲超时\n跑完：成功 1 单，失败 1 单", null);
        assertEquals("⚠️ 救援辅助系统：后台完成\n批量模拟 B 2 单（后台跑完）\n跑完：成功 1 单，失败 1 单\n· B（陈）：等技师空闲超时\n发起人：admin", m);

        String x = ExternalNotifier.message("", "xpeng_run_cases", "小鹏用例", "partial",
                "不通过 X 甲\n".repeat(7) + "通过 Y 乙\n跑完：{通过=1, 不通过=7}；结果文件 /app/photo/x.json", null);
        assertTrue(x.startsWith("⚠️ 救援辅助系统：跑完，有未通过") && x.contains("还有 2 条") && !x.contains("/app/"), x);
        assertTrue(ExternalNotifier.message("a", "settle_order", "核算", "failed", null, "审核不过").startsWith("❌ "));
    }
}
