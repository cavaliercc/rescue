package com.rescue.agent;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * AI助手写操作的留痕：生成待确认操作时记一条 pending，确认 / 取消 / 过期后改成最终状态。
 * {@link PendingActions} 只依赖这个接口——单测用 {@link #NOOP} 或自己的假实现，线上是 {@link JdbcActionLog}。
 * 实现必须吞掉自己的异常：记录失败绝不能影响操作本身。
 */
public interface ActionLog {

    /** 最终状态：done 执行成功 / failed 执行失败 / cancelled 用户取消 / expired 超时未确认 */
    void proposed(PendingActions.Pending p);

    void finished(String id, String status, Object result, String error, long durationMs);

    /** 库里还在等确认的一条（后端重启后内存里没有了） */
    record Stored(String id, String owner, String tool, String title, String summary, String args, Instant createdAt) {
    }

    /**
     * 后端重启后找回待确认操作：只取本人的、还是 pending 的那条，并原子地标成 executing（重复点只有一次拿得到）；
     * 没有 / 不能持久化时返回 null。
     */
    default Stored takeStored(String id, String owner) {
        return null;
    }

    /** 后台做完的事（后台结算、批量模拟跑完）的标题里都带这个标记，提醒和查结果按它找 */
    String BACKGROUND_MARK = "（后台";

    /** 一条后台结果；{@code text} 是一句话：失败 / 撤销的原因，或成功时结果的最后一行 */
    record Background(String id, String owner, String tool, String title, String status, String text, Instant at) {
    }

    /**
     * 后台做完的事，按完成时间倒序。owner / caseId（匹配标题）为空不过滤，after 为空不限时间；
     * 不能持久化时返回空。
     */
    default List<Background> background(String owner, String caseId, Instant after, int limit) {
        return List.of();
    }

    /** 分页查询；owner / tool / status / keyword 为空表示不过滤，keyword 匹配标题和说明（订单号一般在里面） */
    Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size);

    ActionLog NOOP = new ActionLog() {
        @Override
        public void proposed(PendingActions.Pending p) {
        }

        @Override
        public void finished(String id, String status, Object result, String error, long durationMs) {
        }

        @Override
        public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
            return Map.of("total", 0, "rows", List.of(), "persistent", false);
        }
    };
}
