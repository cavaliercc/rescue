package com.rescue.agent;

import com.rescue.dto.ApiResponse;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 自然语言控制入口。{@code /api/agent/**} 在 SecurityConfig 里要求登录（唯一要 JWT 的路由组）：
 * 它会花大模型额度，第二阶段起还会改平台数据。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final AgentService agentService;
    private final AgentToolRegistry tools;
    private final LlmClient llm;
    private final PendingActions pendingActions;
    private final com.rescue.service.AmapService amap;
    private final BatchSimulation batches;
    private final AgentTemplates templates;
    private final AgentConversations conversations;
    private final ExternalNotifier notifier;
    private final ExecutorService streamPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "agent-sse");
        t.setDaemon(true);
        return t;
    });

    @PreDestroy
    void shutdown() {
        streamPool.shutdown();
    }

    /** 请求体 {@code {messages: [{role: user|assistant, content}]}}，最后一条是这次的提问 */
    @SuppressWarnings("unchecked")
    @PostMapping("/chat")
    public ApiResponse<AgentService.Reply> chat(@RequestBody Map<String, Object> body) {
        List<Map<String, Object>> messages = extractMessages(body);
        try {
            boolean autoConfirm = body != null && Boolean.TRUE.equals(body.get("autoConfirm"));
            return ApiResponse.ok(agentService.chat(messages, currentUser(), autoConfirm));
        } catch (AgentException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (RuntimeException e) {
            log.error("[agent] chat failed", e);
            return ApiResponse.fail("对话失败：" + e.getMessage());
        }
    }

    /**
     * 流式进度版对话（SSE）：实时推送思考阶段、正在执行的工具与耗时，最后推送完整 reply。
     * 反向代理（nginx）需关闭缓冲，这里同时设 {@code X-Accel-Buffering: no}。
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody Map<String, Object> body, HttpServletResponse response) {
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        List<Map<String, Object>> messages = extractMessages(body);
        boolean autoConfirm = body != null && Boolean.TRUE.equals(body.get("autoConfirm"));
        String owner = currentUser();

        SseEmitter emitter = new SseEmitter(240_000L);
        // 带上登录用户：免确认时写操作就在这个线程里执行，批量模拟 / 后台结算靠 currentUser() 记发起人，
        // 记成空的话「跑完提醒」谁也收不到（2026-12-22 查出线上批量模拟的后台记录发起人全是空）
        streamPool.submit(new org.springframework.security.concurrent.DelegatingSecurityContextRunnable(() -> {
            AgentService.ProgressListener listener = new AgentService.ProgressListener() {
                @Override
                public void onStage(String stage, int round, String message) {
                    sendEvent(emitter, "status", Map.of("stage", stage, "round", round, "message", message));
                }

                @Override
                public void onToolStart(String tool, String label) {
                    sendEvent(emitter, "tool_start", Map.of("tool", tool, "label", label));
                }

                @Override
                public void onToolDone(String tool, String label, boolean ok, long tookMs) {
                    sendEvent(emitter, "tool_done", Map.of("tool", tool, "label", label, "ok", ok, "tookMs", tookMs));
                }
            };
            try {
                AgentService.Reply reply = agentService.chat(messages, owner, autoConfirm, listener);
                sendEvent(emitter, "reply", reply);
                emitter.complete();
            } catch (AgentException e) {
                sendEvent(emitter, "error", Map.of("message", e.getMessage()));
                emitter.complete();
            } catch (RuntimeException e) {
                log.error("[agent] chat/stream failed", e);
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                sendEvent(emitter, "error", Map.of("message", "对话失败：" + msg));
                emitter.complete();
            }
        }));
        return emitter;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractMessages(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("messages");
        List<Map<String, Object>> messages = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) if (o instanceof Map<?, ?> m) messages.add((Map<String, Object>) m);
        }
        return messages;
    }

    private static void sendEvent(SseEmitter emitter, String name, Object data) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
            }
        } catch (IOException | IllegalStateException ignored) {
            // 前端断开连接时忽略，让任务自然结束
        }
    }

    /** 用户点「确认执行」：真正执行之前对话里生成的写操作（模拟一单要 10~40 秒：路线规划 + 派单调度 + 启动） */
    @PostMapping("/actions/{id}/confirm")
    public ApiResponse<Object> confirm(@PathVariable String id) {
        try {
            return ApiResponse.ok(pendingActions.confirm(id, currentUser()));
        } catch (AgentException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("[agent] action {} failed: {}", id, e.getMessage());
            return ApiResponse.fail(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    @PostMapping("/actions/{id}/cancel")
    public ApiResponse<Void> cancel(@PathVariable String id) {
        try {
            pendingActions.cancel(id, currentUser());
            return ApiResponse.ok(null);
        } catch (AgentException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    /** 写操作记录（页面「操作记录」抽屉）：mine=true 只看自己的 */
    @GetMapping("/actions")
    public ApiResponse<Map<String, Object>> actions(@RequestParam(required = false) String tool,
                                                    @RequestParam(required = false) String status,
                                                    @RequestParam(required = false) String keyword,
                                                    @RequestParam(defaultValue = "false") boolean mine,
                                                    @RequestParam(defaultValue = "1") int page,
                                                    @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(pendingActions.log().list(mine ? currentUser() : null, tool, status, keyword, page, size));
    }

    /**
     * 后台做完的事（后台结算、批量模拟跑完），页面每 30 s 拉一次弹提醒。{@code after} 是上次拿到的 {@code now}（毫秒）；
     * 不传 = 第一次，只回 {@code now} 不回旧的。只看自己发起的。{@code now} 往回留 5 s 余量（刚写进库的那条不会漏），
     * 所以相邻两次可能回同一条，页面按 id 去重。
     */
    @GetMapping("/notices")
    public ApiResponse<Map<String, Object>> notices(@RequestParam(required = false) Long after) {
        long now = System.currentTimeMillis() - 5000;
        List<Map<String, Object>> items = new java.util.ArrayList<>();
        if (after != null) {
            List<ActionLog.Background> got = pendingActions.log().background(currentUser(), null,
                    java.time.Instant.ofEpochMilli(after), 20);
            for (int i = got.size() - 1; i >= 0; i--) {           // 早的在前
                ActionLog.Background b = got.get(i);
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("id", b.id());
                m.put("tool", b.tool());
                m.put("title", b.title());
                m.put("status", b.status());
                m.put("text", b.text());
                m.put("at", b.at().toEpochMilli());
                items.add(m);
            }
        }
        return ApiResponse.ok(Map.of("now", now, "items", items));
    }

    /** 往配置好的群机器人发一条测试通知 */
    @PostMapping("/notify/test")
    public ApiResponse<Void> testNotify() {
        try {
            notifier.test(currentUser());
            return ApiResponse.ok(null);
        } catch (AgentException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    /** 历史对话：自己账号的，不带内容 */
    @GetMapping("/conversations")
    public ApiResponse<List<Map<String, Object>>> conversations() {
        return ApiResponse.ok(conversations.list(currentUser()));
    }

    /** 没有（或不是自己的）回 data=null */
    @GetMapping("/conversations/{id}")
    public ApiResponse<Map<String, Object>> conversation(@PathVariable String id) {
        try {
            return ApiResponse.ok(conversations.get(currentUser(), id));
        } catch (AgentException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    /** 请求体 {@code {id, rev, title, turns}}；回 {@code {conflict, rev}}，conflict=true 表示别处改过，这次没存 */
    @PostMapping("/conversations")
    public ApiResponse<Map<String, Object>> saveConversation(@RequestBody Map<String, Object> body) {
        try {
            long rev = conversations.save(currentUser(), (String) body.get("id"),
                    body.get("rev") instanceof Number n ? n.longValue() : 0, (String) body.get("title"),
                    body.get("turns") instanceof List<?> l ? l : null);
            return ApiResponse.ok(Map.of("conflict", rev < 0, "rev", Math.max(rev, 0)));
        } catch (AgentException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    @DeleteMapping("/conversations/{id}")
    public ApiResponse<Void> deleteConversation(@PathVariable String id) {
        conversations.delete(currentUser(), id);
        return ApiResponse.ok(null);
    }

    /** 常用指令：自己存的 */
    @GetMapping("/templates")
    public ApiResponse<List<AgentTemplates.Template>> templates() {
        return ApiResponse.ok(templates.list(currentUser()));
    }

    /** 请求体 {@code {text, send}}，回存完之后的整份列表；同一句再存一次只改 send */
    @PostMapping("/templates")
    public ApiResponse<List<AgentTemplates.Template>> saveTemplate(@RequestBody Map<String, Object> body) {
        try {
            Object text = body.get("text");
            return ApiResponse.ok(templates.save(currentUser(), text == null ? null : String.valueOf(text),
                    !Boolean.FALSE.equals(body.get("send"))));
        } catch (AgentException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    @DeleteMapping("/templates/{id}")
    public ApiResponse<List<AgentTemplates.Template>> deleteTemplate(@PathVariable long id) {
        return ApiResponse.ok(templates.delete(currentUser(), id));
    }

    /** 批量模拟进度（页面的批次进度卡每 5 s 拉一次） */
    @GetMapping("/batches/{id}")
    public ApiResponse<Map<String, Object>> batch(@PathVariable String id) {
        try {
            return ApiResponse.ok(batches.status(id));
        } catch (RuntimeException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    /** 停止批量：不再启动后面的单，在跑的任务照常跑完。按钮本身就是确认，不走待确认操作 */
    @PostMapping("/batches/{id}/stop")
    public ApiResponse<Map<String, Object>> stopBatch(@PathVariable String id) {
        try {
            log.info("[agent] {} 停止批量 {}", currentUser(), id);
            return ApiResponse.ok(batches.stop(id));
        } catch (RuntimeException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    /** SecurityConfig 已保证 /api/agent/** 有登录用户 */
    static String currentUser() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a == null ? "" : a.getName();
    }

    /** 页面打开时看配置是否齐、有哪些工具（不回 key 和完整地址） */
    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> config() {
        Map<String, Object> out = new LinkedHashMap<>();
        String missing = llm.missingConfig();
        out.put("configured", missing == null);
        if (missing != null) out.put("missing", missing);
        out.put("model", llm.model());
        out.put("host", llm.host());
        out.put("amapConfigured", amap.configured());
        if (notifier.enabled()) out.put("notify", notifier.target());
        List<Map<String, Object>> list = new ArrayList<>();
        for (AgentTool t : tools.all()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", t.name());
            m.put("description", t.description());
            m.put("write", t.write());
            list.add(m);
        }
        out.put("tools", list);
        return ApiResponse.ok(out);
    }
}
