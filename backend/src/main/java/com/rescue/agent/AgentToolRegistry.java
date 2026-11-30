package com.rescue.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具表：按名字查工具、导出 OpenAI {@code tools} 数组、执行一次调用。
 * 与传输协议无关——以后要包成 MCP，换的只是 {@link #openAiTools()} 这一层。
 */
public class AgentToolRegistry {

    private final Map<String, AgentTool> tools = new LinkedHashMap<>();
    private final ObjectMapper mapper;

    public AgentToolRegistry(Collection<AgentTool> tools, ObjectMapper mapper) {
        for (AgentTool t : tools) {
            if (this.tools.put(t.name(), t) != null) {
                throw new IllegalStateException("工具重名：" + t.name());
            }
        }
        this.mapper = mapper;
    }

    public Collection<AgentTool> all() {
        return tools.values();
    }

    public List<Map<String, Object>> openAiTools() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AgentTool t : tools.values()) {
            Map<String, Object> fn = new LinkedHashMap<>();
            fn.put("name", t.name());
            fn.put("description", t.description());
            fn.put("parameters", t.parameters());
            Map<String, Object> wrap = new LinkedHashMap<>();
            wrap.put("type", "function");
            wrap.put("function", fn);
            out.add(wrap);
        }
        return out;
    }

    /** 执行一次工具调用；任何失败都变成 {@code {error: ...}}，让模型自己决定怎么跟用户说 */
    public Result invoke(String name, String argumentsJson) {
        AgentTool tool = tools.get(name);
        if (tool == null) return Result.fail("没有这个工具：" + name);
        Map<String, Object> args;
        try {
            args = argumentsJson == null || argumentsJson.isBlank()
                    ? Map.of()
                    : mapper.readValue(argumentsJson, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return Result.fail("参数不是合法 JSON：" + e.getMessage());
        }
        try {
            return Result.ok(tool.handler().apply(args));
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return Result.fail(msg);
        }
    }

    public record Result(boolean ok, Object data, String error) {
        static Result ok(Object data) {
            return new Result(true, data, null);
        }

        static Result fail(String error) {
            return new Result(false, null, error);
        }

        /** 交给模型的 tool 消息内容 */
        public Object payload() {
            return ok ? data : Map.of("error", error);
        }
    }
}
