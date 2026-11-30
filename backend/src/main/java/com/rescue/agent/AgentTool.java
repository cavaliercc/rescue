package com.rescue.agent;

import java.util.Map;
import java.util.function.Function;

/**
 * 一个给大模型调用的工具。{@code parameters} 是 JSON Schema（OpenAI function.parameters 原样），
 * {@code handler} 拿到解析好的参数，返回任意可 JSON 序列化的结果；抛异常会被包成 {@code {error: ...}} 交还模型。
 * {@code write=true} 的工具会改平台数据——第二阶段起要先经用户确认才执行，第一阶段一个都没有。
 */
public record AgentTool(String name,
                        String description,
                        Map<String, Object> parameters,
                        boolean write,
                        Function<Map<String, Object>, Object> handler) {
}
