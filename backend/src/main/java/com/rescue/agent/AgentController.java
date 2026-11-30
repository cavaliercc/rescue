package com.rescue.agent;

import com.rescue.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /** 请求体 {@code {messages: [{role: user|assistant, content}]}}，最后一条是这次的提问 */
    @SuppressWarnings("unchecked")
    @PostMapping("/chat")
    public ApiResponse<AgentService.Reply> chat(@RequestBody Map<String, Object> body) {
        Object raw = body == null ? null : body.get("messages");
        List<Map<String, Object>> messages = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) if (o instanceof Map<?, ?> m) messages.add((Map<String, Object>) m);
        }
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
