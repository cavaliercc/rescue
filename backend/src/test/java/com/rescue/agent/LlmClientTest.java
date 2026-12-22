package com.rescue.agent;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用本地 HTTP 服务按顺序回指定的响应，看哪些失败会重试 */
class LlmClientTest {

    private static final String OK = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"好\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2}}";

    private record Resp(int status, String type, String body, String retryAfter) {
    }

    private HttpServer server;
    private final Deque<Resp> script = new ArrayDeque<>();
    private final AtomicInteger hits = new AtomicInteger();
    private final List<String> retries = new ArrayList<>();
    private LlmClient llm;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            hits.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            Resp r = script.poll();
            ex.getResponseHeaders().add("Content-Type", r.type());
            if (r.retryAfter() != null) ex.getResponseHeaders().add("Retry-After", r.retryAfter());
            byte[] b = r.body().getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(r.status(), b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        llm = new LlmClient("http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "k", "m", 10, false, "", 0);
        llm.retryWaitMs = 0;
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void then(int status, String body) {
        script.add(new Resp(status, "application/json", body, null));
    }

    private Map<String, Object> ask() {
        return llm.chat(List.of(Map.of("role", "user", "content", "hi")), List.of(), retries::add);
    }

    @Test
    void aTemporaryFailureIsRetriedOnce() {
        for (int status : new int[]{429, 500, 502, 503, 504}) {
            then(status, "{}");
            then(200, OK);
            assertEquals("好", ask().get("content"), "status " + status);
        }
        assertEquals(10, hits.get());
        assertEquals(5, retries.size());
    }

    @Test
    void aBrokenResponseIsRetriedToo() {
        script.add(new Resp(200, "text/html", "<html>bad gateway</html>", null));
        then(200, OK);
        assertEquals("好", ask().get("content"));
        then(200, "{\"error\":\"overloaded\"}");
        then(200, OK);
        assertEquals("好", ask().get("content"));
    }

    @Test
    void itGivesUpAfterTheSecondFailure() {
        then(503, "{}");
        then(503, "{}");
        AgentException e = assertThrows(AgentException.class, this::ask);
        assertTrue(e.getMessage().contains("503") && e.getMessage().contains("重试过 1 次"), e.getMessage());
        assertEquals(2, hits.get());
    }

    @Test
    void aBadKeyOrBadRequestIsNotRetried() {
        for (int status : new int[]{400, 401, 403, 404}) then(status, "{}");
        for (int i = 0; i < 4; i++) assertThrows(AgentException.class, this::ask);
        assertEquals(4, hits.get());
        assertTrue(retries.isEmpty());
    }

    @Test
    void aLongRetryAfterIsReportedInsteadOfWaited() {
        script.add(new Resp(429, "application/json", "{}", "120"));
        AgentException e = assertThrows(AgentException.class, this::ask);
        assertTrue(e.getMessage().contains("要等 120 秒"), e.getMessage());
        assertEquals(1, hits.get());
    }

    @Test
    void aDeadServerIsRetriedThenReported() {
        server.stop(0);
        AgentException e = assertThrows(AgentException.class, this::ask);
        assertTrue(e.getMessage().contains("连不上大模型接口") && e.getMessage().contains("重试过"), e.getMessage());
        assertEquals(1, retries.size());
    }
}
