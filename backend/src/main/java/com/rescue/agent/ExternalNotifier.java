package com.rescue.agent;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 后台做完的事发到群机器人（飞书 / 钉钉 / 企业微信，按 webhook 地址识别），不用开着页面也能收到。
 * 没配 {@code NOTIFY_WEBHOOK_URL} 就什么都不发。发的和页面右上角的后台提醒是同一批：批量模拟、小鹏用例跑完，后台结算结束。
 * 用户自己撤销的不发。
 * <p>
 * 异步发，发不出去只打日志。webhook 地址本身就是凭证，日志和报错里都不能带（RestTemplate 的异常消息里有完整地址）。
 */
@Slf4j
@Component
public class ExternalNotifier {

    enum Kind {
        FEISHU("飞书"), DINGTALK("钉钉"), WECOM("企业微信");

        final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private static final int MAX_BAD_LINES = 5;
    private static final int MAX_LINE = 200;

    private final String url;
    private final String secret;
    private final Kind kind;
    private final RestTemplate http;
    /** 第一次没发出去，隔多久再试；单测里改成 0 */
    long retryWaitMs = 3000;
    private final ExecutorService pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(200), r -> {
        Thread t = new Thread(r, "agent-notify");
        t.setDaemon(true);
        return t;
    }, (r, ex) -> log.warn("[notify] 排队的通知太多，丢掉一条"));

    @Autowired
    public ExternalNotifier(@Value("${agent.notify.webhook-url:}") String url,
                            @Value("${agent.notify.webhook-secret:}") String secret) {
        this(url, secret, kindOf(url));
    }

    ExternalNotifier(String url, String secret, Kind kind) {
        this.url = url == null ? "" : url.trim();
        this.secret = secret == null ? "" : secret.trim();
        this.kind = kind;
        if (!this.url.isEmpty() && kind == null) {
            log.warn("[notify] NOTIFY_WEBHOOK_URL 不是飞书 / 钉钉 / 企业微信群机器人的 https 地址，通知不启用");
        }
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(10_000);
        f.setReadTimeout(10_000);
        this.http = new RestTemplate(new BufferingClientHttpRequestFactory(f));
    }

    static Kind kindOf(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            URI u = URI.create(url.trim());
            if (!"https".equals(u.getScheme()) || u.getHost() == null) return null;
            return switch (u.getHost()) {
                case "open.feishu.cn", "open.larksuite.com" -> Kind.FEISHU;
                case "oapi.dingtalk.com" -> Kind.DINGTALK;
                case "qyapi.weixin.qq.com" -> Kind.WECOM;
                default -> null;
            };
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @PreDestroy
    void shutdown() {
        pool.shutdown();
    }

    boolean enabled() {
        return kind != null;
    }

    /** 发到哪（飞书 / 钉钉 / 企业微信），没启用回 null */
    String target() {
        return kind == null ? null : kind.label;
    }

    /** 后台做完一件事；{@code result} 是操作记录里的多行文字 */
    void backgroundDone(String owner, String tool, String title, String status, String result, String error) {
        if (!enabled() || "cancelled".equals(status)) return;
        String text = message(owner, tool, title, status, result, error);
        pool.execute(() -> {
            try {
                sendWithRetry(text);
            } catch (RuntimeException e) {
                log.warn("[notify] {} 通知没发出去：{}（{}）", kind.label, e.getMessage(), title);
            }
        });
    }

    /** 页面「测试通知」：当场发，失败抛出原因 */
    void test(String owner) {
        if (!enabled()) throw new AgentException("没配置通知：在 .env 里填 NOTIFY_WEBHOOK_URL 后重启后端");
        try {
            send("🔔 救援辅助系统：测试通知\n收到这条说明通知已接通（" + owner + " 发起）");
        } catch (RuntimeException e) {
            throw new AgentException(kind.label + "通知没发出去：" + e.getMessage());
        }
    }

    static String message(String owner, String tool, String title, String status, String result, String error) {
        List<String> bad = new ArrayList<>();
        if (result != null && ("simulate_orders".equals(tool) || "xpeng_run_cases".equals(tool))) {
            for (String l : result.split("\n")) {
                if (l.startsWith("· ") || l.startsWith("不通过 ") || l.startsWith("阻塞 ")) bad.add(cut(l));
            }
        }
        boolean failed = "failed".equals(status);
        StringBuilder sb = new StringBuilder("救援辅助系统：")
                .insert(0, failed ? "❌ " : "partial".equals(status) || !bad.isEmpty() ? "⚠️ " : "✅ ")
                .append(failed ? "后台失败" : "partial".equals(status) ? "跑完，有未通过" : "后台完成")
                .append('\n').append(title);
        // 服务器上的文件路径对群里的人没用
        String line = JdbcActionLog.oneLine(error, result).replaceFirst("；结果文件 .*$", "");
        if (!line.isBlank()) sb.append('\n').append(cut(line));
        bad.stream().limit(MAX_BAD_LINES).forEach(l -> sb.append('\n').append(l));
        if (bad.size() > MAX_BAD_LINES) sb.append("\n…还有 ").append(bad.size() - MAX_BAD_LINES).append(" 条，见 AI助手「操作记录」");
        if (owner != null && !owner.isBlank()) sb.append("\n发起人：").append(owner);
        return sb.toString();
    }

    private static String cut(String s) {
        return s.length() > MAX_LINE ? s.substring(0, MAX_LINE) + "…" : s;
    }

    private void sendWithRetry(String text) {
        try {
            send(text);
        } catch (RuntimeException e) {
            try {
                Thread.sleep(retryWaitMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw e;
            }
            send(text);
        }
    }

    /** 三家都是 HTTP 200 + 响应体里的错误码；抛出的消息不带地址 */
    private void send(String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        String to = url;
        if (kind == Kind.FEISHU) {
            if (!secret.isEmpty()) {
                String ts = String.valueOf(System.currentTimeMillis() / 1000);
                body.put("timestamp", ts);
                body.put("sign", hmac(ts + "\n" + secret, ""));
            }
            body.put("msg_type", "text");
            body.put("content", Map.of("text", text));
        } else {
            if (kind == Kind.DINGTALK && !secret.isEmpty()) {
                String ts = String.valueOf(System.currentTimeMillis());
                to += "&timestamp=" + ts + "&sign=" + URLEncoder.encode(hmac(secret, ts + "\n" + secret), StandardCharsets.UTF_8);
            }
            body.put("msgtype", "text");
            body.put("text", Map.of("content", text));
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        Map<?, ?> resp;
        try {
            resp = http.postForObject(URI.create(to), new HttpEntity<>(body, headers), Map.class);
        } catch (HttpStatusCodeException e) {
            throw new IllegalStateException("接口返回 HTTP " + e.getStatusCode().value());
        } catch (RuntimeException e) {
            throw new IllegalStateException("连不上通知接口（" + e.getClass().getSimpleName() + "）");
        }
        Object code = resp == null ? null : resp.containsKey("errcode") ? resp.get("errcode") : resp.get("code");
        if (!(code instanceof Number n) || n.intValue() != 0) {
            Object msg = resp == null ? null : resp.containsKey("errmsg") ? resp.get("errmsg") : resp.get("msg");
            throw new IllegalStateException("对方拒收（" + code + "）" + (msg == null ? "" : cut(String.valueOf(msg))));
        }
    }

    static String hmac(String key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
