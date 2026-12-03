package com.rescue.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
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
 * 10 分钟过期、只能确认自己的、确认即移除（重复点不会执行两次）。
 * 每个操作的一生（生成 → 执行成功 / 失败 / 取消 / 过期）都记进 {@link ActionLog}（线上是 agent_action_log 表）。
 * <p>
 * 执行动作是闭包，只活在内存里；库里另存工具名 + 原始参数。<b>后端重启后</b>再点确认：从库里原子地取出这条
 * （pending → executing），用同样的参数把工具再预检一次，<b>说明和确认卡一字不差才执行</b>，否则不执行、让用户重新发起
 * ——随机生成的东西（建单的车牌地址、随机终点路线）重抽后必然不一样，不能拿用户没看过的内容去动平台。
 */
@Slf4j
@Component
public class PendingActions {

    static final Duration TTL = Duration.ofMinutes(10);

    /** 写工具 handler 的返回值：标题 + 给用户看的说明 + 确认后才跑的动作 */
    public record Proposal(String title, String summary, Supplier<Object> executor) {
    }

    /** {@code args}：工具调用的原始参数 JSON，重启后重新预检用（可为 null） */
    public record Pending(String id, String owner, String tool, Proposal proposal, Instant createdAt, String args) {
        public Pending(String id, String owner, String tool, Proposal proposal, Instant createdAt) {
            this(id, owner, tool, proposal, createdAt, null);
        }

        boolean expired(Instant now) {
            return createdAt.plus(TTL).isBefore(now);
        }
    }

    /** 按工具名 + 参数 JSON 重新预检，返回新的确认卡（失败就抛，消息给用户看） */
    public interface Replanner {
        Proposal replan(String tool, String args);
    }

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final ActionLog actionLog;
    private volatile Replanner replanner;

    /** 单测用：不留痕 */
    public PendingActions() {
        this(ActionLog.NOOP);
    }

    @Autowired
    public PendingActions(ActionLog actionLog) {
        this.actionLog = actionLog;
    }

    /** 工具表晚于本类创建（还依赖一堆业务 bean），用 ObjectProvider 到用时再取，避免循环依赖 */
    @Autowired(required = false)
    void setRegistry(ObjectProvider<AgentToolRegistry> registry) {
        this.replanner = (tool, args) -> {
            AgentToolRegistry reg = registry.getIfAvailable();
            if (reg == null) throw new IllegalStateException("工具表不可用");
            AgentToolRegistry.Result r = reg.invoke(tool, args);
            if (!r.ok()) throw new IllegalStateException(r.error());
            if (!(r.data() instanceof Proposal fresh)) throw new IllegalStateException("工具没有返回确认卡");
            return fresh;
        };
    }

    void setReplanner(Replanner replanner) {
        this.replanner = replanner;
    }

    public Pending register(String owner, String tool, Proposal proposal) {
        return register(owner, tool, proposal, null);
    }

    public Pending register(String owner, String tool, Proposal proposal, String args) {
        purge();
        Pending p = new Pending(UUID.randomUUID().toString(), owner, tool, proposal, Instant.now(),
                args == null || args.isBlank() ? "{}" : args);
        pending.put(p.id(), p);
        actionLog.proposed(p);
        return p;
    }

    /** 取出并执行；执行失败抛出的异常原样上抛（消息给用户看），动作不会留着重试——要重来就再问一次 */
    public Object confirm(String id, String owner) {
        Pending p = take(id, owner, true);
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
        Pending p = take(id, owner, false);
        actionLog.finished(p.id(), "cancelled", null, null, 0);
        return p;
    }

    /** 查操作记录（页面「操作记录」抽屉、action_history 工具） */
    public ActionLog log() {
        return actionLog;
    }

    private Pending take(String id, String owner, boolean replan) {
        Pending p = pending.get(id);
        if (p == null) return fromLog(id, owner, replan);
        if (!p.owner().equals(owner)) throw new AgentException("只能确认自己发起的操作");
        if (!pending.remove(id, p)) throw new AgentException("这个操作已经在执行或已取消");
        if (p.expired(Instant.now())) {
            actionLog.finished(p.id(), "expired", null, null, 0);
            throw new AgentException("这个操作已超过 10 分钟未确认，已失效，请重新发起");
        }
        return p;
    }

    /** 内存里没有（后端重启过）：从操作记录里取回；确认时重新预检，内容不变才放行 */
    private Pending fromLog(String id, String owner, boolean replan) {
        ActionLog.Stored st = actionLog.takeStored(id, owner);
        if (st == null) throw new AgentException("这个操作不存在或已经执行 / 取消过了");
        if (st.createdAt().plus(TTL).isBefore(Instant.now())) {
            actionLog.finished(id, "expired", null, null, 0);
            throw new AgentException("这个操作已超过 10 分钟未确认，已失效，请重新发起");
        }
        if (!replan) {
            return new Pending(id, owner, st.tool(), new Proposal(st.title(), st.summary(), () -> null), st.createdAt(), st.args());
        }
        Proposal fresh;
        try {
            if (replanner == null) throw new IllegalStateException("没法重新预检");
            fresh = replanner.replan(st.tool(), st.args());
        } catch (RuntimeException e) {
            String msg = "后端重启过，这张确认卡重新预检没通过，没有执行：" + e.getMessage();
            actionLog.finished(id, "failed", null, msg, 0);
            throw new AgentException(msg);
        }
        if (!sameSummary(st.summary(), fresh.summary())) {
            String msg = "后端重启过，重新预检的内容和确认卡上不一样（随机生成的内容会重抽 / 平台状态变了），没有执行，请重新发起。\n"
                    + diff(st.summary(), fresh.summary());
            actionLog.finished(id, "failed", null, msg, 0);
            throw new AgentException(msg);
        }
        log.info("[agent-action] 后端重启后恢复确认卡 {} {}，重新预检一致", id, st.tool());
        return new Pending(id, owner, st.tool(), fresh, st.createdAt(), st.args());
    }

    /** 库里的说明超长会被截断（末尾「…」） */
    static boolean sameSummary(String stored, String fresh) {
        if (stored == null || fresh == null) return stored == fresh;
        if (stored.equals(fresh)) return true;
        return stored.endsWith("…") && fresh.startsWith(stored.substring(0, stored.length() - 1));
    }

    /** 两版说明不一样的行，各列几条 */
    static String diff(String before, String after) {
        java.util.List<String> a = before == null ? java.util.List.of() : java.util.List.of(before.split("\n"));
        java.util.List<String> b = after == null ? java.util.List.of() : java.util.List.of(after.split("\n"));
        java.util.List<String> out = new java.util.ArrayList<>();
        a.stream().filter(l -> !b.contains(l)).limit(4).forEach(l -> out.add("卡上：" + l.strip()));
        b.stream().filter(l -> !a.contains(l)).limit(4).forEach(l -> out.add("现在：" + l.strip()));
        return String.join("\n", out);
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
