package com.rescue.service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 步骤钩子的存放处。线上是 {@link JdbcStageHookStore}（task_stage_hook 表，重启不丢），
 * 单测 / 建表失败时用 {@link Memory}。每个钩子只会被 {@link #claim} 取走一次，所以不会重复执行。
 */
public interface StageHookStore {

    record Hook(long id, String taskId, String stage, String kind, String payload) {
    }

    /** 登记一个待跑的钩子；note 是进度卡上的提示（如「等走到「到达」」） */
    void add(String taskId, String stage, String kind, String payload, String note);

    /** 取走这一步的一个待跑钩子（原子地标成执行中）；没有返回 null */
    Hook claim(String taskId, String stage);

    /** 更新钩子的提示；done=true 表示跑完了 */
    void note(long id, String note, boolean done);

    /** 这个任务最近一条钩子提示（重启后恢复进度卡上的说明）；没有返回 null */
    String latestNote(String taskId);

    /** 只在内存里的实现 */
    final class Memory implements StageHookStore {

        private static final class Row {
            final Hook hook;
            String state = "pending";
            String note;
            long updated;

            Row(Hook hook, String note, long updated) {
                this.hook = hook;
                this.note = note;
                this.updated = updated;
            }
        }

        private final AtomicLong seq = new AtomicLong();
        private final AtomicLong clock = new AtomicLong();
        private final List<Row> rows = new ArrayList<>();

        @Override
        public synchronized void add(String taskId, String stage, String kind, String payload, String note) {
            rows.add(new Row(new Hook(seq.incrementAndGet(), taskId, stage, kind, payload), note, clock.incrementAndGet()));
        }

        @Override
        public synchronized Hook claim(String taskId, String stage) {
            for (Row r : rows) {
                if ("pending".equals(r.state) && r.hook.taskId().equals(taskId) && r.hook.stage().equals(stage)) {
                    r.state = "running";
                    r.updated = clock.incrementAndGet();
                    return r.hook;
                }
            }
            return null;
        }

        @Override
        public synchronized void note(long id, String note, boolean done) {
            for (Row r : rows) {
                if (r.hook.id() == id) {
                    r.note = note;
                    if (done) r.state = "done";
                    r.updated = clock.incrementAndGet();
                }
            }
        }

        @Override
        public synchronized String latestNote(String taskId) {
            Row best = null;
            for (Row r : rows) {
                if (r.hook.taskId().equals(taskId) && r.note != null && (best == null || r.updated > best.updated)) best = r;
            }
            return best == null ? null : best.note;
        }
    }
}
