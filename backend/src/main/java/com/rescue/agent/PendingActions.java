package com.rescue.agent;

import org.springframework.beans.factory.annotation.Autowired;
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
 * 每个操作的一生（生成 → 执行成功 / 失败 / 取消 / 过期）都记进 {@link ActionLog}（线上是 agent_action_log 表）。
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
    private final ActionLog actionLog;

    /** 单测用：不留痕 */
    public PendingActions() {
        this(ActionLog.NOOP);
    }

    @Autowired
    public PendingActions(ActionLog actionLog) {
        this.actionLog = actionLog;
    }

    public Pending register(String owner, String tool, Proposal proposal) {
        purge();
        Pending p = new Pending(UUID.randomUUID().toString(), owner, tool, proposal, Instant.now());
        pending.put(p.id(), p);
        actionLog.proposed(p);
        return p;
    }

    /** 取出并执行；执行失败抛出的异常原样上抛（消息给用户看），动作不会留着重试——要重来就再问一次 */
    public Object confirm(String id, String owner) {
        Pending p = take(id, owner);
        long start = System.currentTimeMillis();
        try {
            Object result = p.proposal().executor().get();
            actionLog.finished(p.id(), "done", result, null, System.currentTimeMillis() - start);
            return result;
        } catch (RuntimeException e) {
            actionLog.finished(p.id(), "failed", null,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), System.currentTimeMillis() - start);
            throw e;
        }
    }

    public Pending cancel(String id, String owner) {
        Pending p = take(id, owner);
        actionLog.finished(p.id(), "cancelled", null, null, 0);
        return p;
    }

    /** 查操作记录（页面「操作记录」抽屉、action_history 工具） */
    public ActionLog log() {
        return actionLog;
    }

    private Pending take(String id, String owner) {
        Pending p = pending.get(id);
        if (p == null) throw new AgentException("这个操作不存在或已经执行 / 取消过了");
        if (!p.owner().equals(owner)) throw new AgentException("只能确认自己发起的操作");
        if (!pending.remove(id, p)) throw new AgentException("这个操作已经在执行或已取消");
        if (p.expired(Instant.now())) {
            actionLog.finished(p.id(), "expired", null, null, 0);
            throw new AgentException("这个操作已超过 10 分钟未确认，已失效，请重新发起");
        }
        return p;
    }

    private void purge() {
        Instant now = Instant.now();
        pending.values().removeIf(p -> {
            if (!p.expired(now)) return false;
            actionLog.finished(p.id(), "expired", null, null, 0);
            return true;
        });
    }
}
