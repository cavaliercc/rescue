package com.rescue.agent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容协议的 chat.completions 客户端（只用到 messages + tools，非流式）。
 * 地址 / key / 模型全走环境变量：{@code LLM_BASE_URL}（形如 https://host/v1）、{@code LLM_API_KEY}、{@code LLM_MODEL}。
 * 不复用主 RestTemplate：那个读超时 30 s，模型多轮推理常常更久；代理默认不走（HTTP_PROXY_* 是给 SOS 平台配的），
 * 需要时 {@code LLM_USE_PROXY=true}。
 */
@Component
public class LlmClient {

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final RestTemplate http;

    public LlmClient(@Value("${agent.llm.base-url:}") String baseUrl,
                     @Value("${agent.llm.api-key:}") String apiKey,
                     @Value("${agent.llm.model:}") String model,
                     @Value("${agent.llm.timeout-seconds:120}") int timeoutSeconds,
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

    /**
     * 调一次 chat.completions，返回 {@code choices[0].message}（含 content / tool_calls）。
     * 失败抛 {@link AgentException}，消息直接给用户看。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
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

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);
        try {
            Map<String, Object> resp = http.postForObject(baseUrl + "/chat/completions",
                    new HttpEntity<>(body, headers), Map.class);
            if (resp == null) throw new AgentException("大模型无响应");
            Object choices = resp.get("choices");
            if (!(choices instanceof List<?> list) || list.isEmpty() || !(list.get(0) instanceof Map<?, ?> first)) {
                throw new AgentException("大模型响应里没有 choices：" + snippet(String.valueOf(resp)));
            }
            Object message = first.get("message");
            if (!(message instanceof Map<?, ?>)) throw new AgentException("大模型响应里没有 message");
            return (Map<String, Object>) message;
        } catch (HttpStatusCodeException e) {
            throw new AgentException("大模型接口返回 " + e.getStatusCode().value() + "：" + snippet(e.getResponseBodyAsString()));
        } catch (ResourceAccessException e) {
            throw new AgentException("连不上大模型接口（" + host() + "）：" + e.getMessage());
        }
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
