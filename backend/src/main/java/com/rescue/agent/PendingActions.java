package com.rescue.agent;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 写操作的「先确认后执行」。写工具在对话里只返回 {@link Proposal}（做完只读预检、说明要动平台的哪些东西），
 * 由 {@link AgentService} 登记到这里；用户在页面上点「确认执行」才调 {@link #confirm}。
 * 只在内存里、10 分钟过期、只能确认自己的、确认即移除（重复点不会执行两次）。
 */
@Component
public class PendingActions {

    static final Duration TTL = Duration.ofMinutes(10);

    /** 写工具 handler 的返回值：标题 + 给用户看的说明 + 确认后才跑的动作 */
    public record Proposal(String title, String summary, Supplier<Object> executor) {
    }

    public record Pending(String id, String owner, String tool, Proposal proposal, Instant createdAt) {
        boolean expired(Instant now) {
            return createdAt.plus(TTL).isBefore(now);
        }
    }

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    public Pending register(String owner, String tool, Proposal proposal) {
        purge();
        Pending p = new Pending(UUID.randomUUID().toString(), owner, tool, proposal, Instant.now());
        pending.put(p.id(), p);
        return p;
    }

    /** 取出并执行；执行失败抛出的异常原样上抛（消息给用户看），动作不会留着重试——要重来就再问一次 */
    public Object confirm(String id, String owner) {
        Pending p = take(id, owner);
        return p.proposal().executor().get();
    }

    public Pending cancel(String id, String owner) {
        return take(id, owner);
    }

    private Pending take(String id, String owner) {
        Pending p = pending.get(id);
        if (p == null) throw new AgentException("这个操作不存在或已经执行 / 取消过了");
        if (!p.owner().equals(owner)) throw new AgentException("只能确认自己发起的操作");
        if (!pending.remove(id, p)) throw new AgentException("这个操作已经在执行或已取消");
        if (p.expired(Instant.now())) throw new AgentException("这个操作已超过 10 分钟未确认，已失效，请重新发起");
        return p;
    }

    private void purge() {
        Instant now = Instant.now();
        pending.values().removeIf(p -> p.expired(now));
    }
}
