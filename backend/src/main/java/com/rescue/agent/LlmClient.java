package com.rescue.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * OpenAI 兼容协议的 chat.completions 客户端（只用到 messages + tools，非流式）。
 * 地址 / key / 模型全走环境变量：{@code LLM_BASE_URL}（形如 https://host/v1）、{@code LLM_API_KEY}、{@code LLM_MODEL}。
 * 不复用主 RestTemplate：那个读超时 30 s，模型多轮推理常常更久；代理默认不走（HTTP_PROXY_* 是给 SOS 平台配的），
 * 需要时 {@code LLM_USE_PROXY=true}。
 */
@Slf4j
@Component
public class LlmClient {

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final RestTemplate http;

    public LlmClient(@Value("${agent.llm.base-url:}") String baseUrl,
                     @Value("${agent.llm.api-key:}") String apiKey,
                     @Value("${agent.llm.model:}") String model,
                     @Value("${agent.llm.timeout-seconds:60}") int timeoutSeconds,
                     @Value("${agent.llm.use-proxy:false}") boolean useProxy,
                     @Value("${http.proxy.host:}") String proxyHost,
                     @Value("${http.proxy.port:0}") int proxyPort) {
        this.baseUrl = trimSlash(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null ? "" : model.trim();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(Math.max(10, timeoutSeconds) * 1000);
        if (useProxy && proxyHost != null && !proxyHost.isBlank() && proxyPort > 0) {
            factory.setProxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxyHost, proxyPort)));
        }
        // 缓冲后再发，请求带 Content-Length：Spring 6.1 默认流式（chunked），有的兼容服务 / 网关读不了分块请求体
        this.http = new RestTemplate(new BufferingClientHttpRequestFactory(factory));
    }

    /** 缺哪个配置就说哪个；全配了回 null */
    public String missingConfig() {
        StringBuilder sb = new StringBuilder();
        if (baseUrl.isEmpty()) sb.append("LLM_BASE_URL ");
        if (apiKey.isEmpty()) sb.append("LLM_API_KEY ");
        if (model.isEmpty()) sb.append("LLM_MODEL ");
        return sb.isEmpty() ? null : sb.toString().trim();
    }

    public String model() {
        return model;
    }

    /** 只回 host，别把完整地址（可能带租户路径）露给前端 */
    public String host() {
        if (baseUrl.isEmpty()) return "";
        try {
            return java.net.URI.create(baseUrl).getHost();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** 网关 / 服务端临时出错和限流；400 / 401 / 403 / 404 这类重试也没用，直接报 */
    private static final java.util.Set<Integer> RETRY_STATUS = java.util.Set.of(408, 429, 500, 502, 503, 504, 529);
    /** 服务端要求等更久就不等了，直接告诉用户 */
    private static final long MAX_WAIT_MS = 10_000;
    /** 重试前等多久；单测里改成 0 */
    long retryWaitMs = 1500;

    public Map<String, Object> chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        return chat(messages, tools, why -> { });
    }

    /**
     * 调一次 chat.completions，返回 {@code choices[0].message}（含 content / tool_calls）。
     * 超时、连不上、限流、5xx、响应残缺时重试一次——工具都是拿到完整回复后才执行的，重试不会让平台操作重复。
     * 失败抛 {@link AgentException}，消息直接给用户看。
     *
     * @param onRetry 要重试时回调（原因），页面据此显示「正在重试」
     */
    public Map<String, Object> chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                    Consumer<String> onRetry) {
        String missing = missingConfig();
        if (missing != null) throw new AgentException("大模型未配置：请在 .env 设置 " + missing);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        if (tools != null && !tools.isEmpty()) {
            body.put("tools", tools);
            body.put("tool_choice", "auto");
        }
        body.put("temperature", 0.2);

        try {
            return once(body, 1);
        } catch (Transient e) {
            if (e.waitMs > MAX_WAIT_MS) throw new AgentException(e.getMessage() + "（要等 " + e.waitMs / 1000 + " 秒才能再试）");
            log.warn("[agent] 大模型第 1 次没成，{} ms 后重试：{}", e.waitMs, e.getMessage());
            onRetry.accept(e.getMessage());
            try {
                Thread.sleep(e.waitMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new AgentException(e.getMessage());
            }
        }
        try {
            return once(body, 2);
        } catch (Transient e) {
            throw new AgentException(e.getMessage() + "（已自动重试过 1 次）");
        }
    }

    /** 值得再试一次的失败 */
    private static final class Transient extends RuntimeException {
        final long waitMs;

        Transient(String message, long waitMs) {
            super(message);
            this.waitMs = waitMs;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> once(Map<String, Object> body, int attempt) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);
        long start = System.currentTimeMillis();
        try {
            Map<String, Object> resp = http.postForObject(baseUrl + "/chat/completions",
                    new HttpEntity<>(body, headers), Map.class);
            if (resp == null) throw new Transient("大模型无响应", retryWaitMs);
            Object choices = resp.get("choices");
            if (!(choices instanceof List<?> list) || list.isEmpty() || !(list.get(0) instanceof Map<?, ?> first)) {
                throw new Transient("大模型响应里没有 choices：" + snippet(String.valueOf(resp)), retryWaitMs);
            }
            Object message = first.get("message");
            if (!(message instanceof Map<?, ?>)) throw new Transient("大模型响应里没有 message", retryWaitMs);
            logUsage(resp.get("usage"), System.currentTimeMillis() - start, attempt);
            return (Map<String, Object>) message;
        } catch (HttpStatusCodeException e) {
            int code = e.getStatusCode().value();
            String msg = "大模型接口返回 " + code + "：" + snippet(e.getResponseBodyAsString());
            if (!RETRY_STATUS.contains(code)) throw new AgentException(msg);
            throw new Transient(msg, retryAfter(e.getResponseHeaders()));
        } catch (ResourceAccessException e) {
            throw new Transient("连不上大模型接口（" + host() + "）：" + e.getMessage(), retryWaitMs);
        } catch (RestClientException e) {
            // 网关回了 HTML / 半截 JSON
            throw new Transient("大模型响应读不出来：" + snippet(e.getMessage()), retryWaitMs);
        }
    }

    /** Retry-After 只认秒数；没有或看不懂用默认的 */
    private long retryAfter(HttpHeaders headers) {
        String v = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
        if (v == null || !v.trim().matches("\\d{1,6}")) return retryWaitMs;
        return Math.max(retryWaitMs, Long.parseLong(v.trim()) * 1000);
    }

    private void logUsage(Object usage, long took, int attempt) {
        Map<?, ?> u = usage instanceof Map<?, ?> m ? m : Map.of();
        Object cached = u.get("prompt_tokens_details") instanceof Map<?, ?> d ? d.get("cached_tokens") : null;
        log.info("[agent] llm model={} took={}ms attempt={} promptTokens={} cachedTokens={} completionTokens={}",
                model, took, attempt, u.get("prompt_tokens"), cached, u.get("completion_tokens"));
    }

    private static String trimSlash(String s) {
        if (s == null) return "";
        String t = s.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }

    private static String snippet(String s) {
        if (s == null) return "";
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }
}
