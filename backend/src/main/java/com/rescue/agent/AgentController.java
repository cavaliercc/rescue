package com.rescue.agent;

import com.rescue.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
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
            return ApiResponse.ok(agentService.chat(messages));
        } catch (AgentException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (RuntimeException e) {
            log.error("[agent] chat failed", e);
            return ApiResponse.fail("对话失败：" + e.getMessage());
        }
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
