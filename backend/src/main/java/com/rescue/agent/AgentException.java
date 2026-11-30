package com.rescue.agent;

/** agent 链路上要原样给用户看的错误（配置缺失、大模型接口失败等） */
public class AgentException extends RuntimeException {
    public AgentException(String message) {
        super(message);
    }
}
