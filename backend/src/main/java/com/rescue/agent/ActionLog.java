package com.rescue.agent;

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
