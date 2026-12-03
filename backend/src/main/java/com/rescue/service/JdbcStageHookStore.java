package com.rescue.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 步骤钩子落在 {@code task_stage_hook} 表（启动时 {@code CREATE TABLE IF NOT EXISTS}，老库不用迁移），
 * 所以「走到到达时报备」这类设置后端重启后仍然有效。建表失败 / 写库失败就退回内存，只是重启会丢。
 * 启动时把上次没跑完（running）的钩子标成结束——它可能已经提交到平台了，不重跑，免得重复报备。
 */
@Slf4j
@Component
public class JdbcStageHookStore implements StageHookStore {

    private final JdbcTemplate jdbc;
    private final StageHookStore.Memory memory = new StageHookStore.Memory();
    private volatile boolean ready;

    public JdbcStageHookStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS task_stage_hook ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "task_id VARCHAR(64) NOT NULL, "
                    + "stage VARCHAR(16) NOT NULL, "
                    + "kind VARCHAR(32) NOT NULL, "
                    + "payload TEXT, "
                    + "state VARCHAR(16) NOT NULL, "
                    + "note TEXT, "
                    + "created_at TIMESTAMP NOT NULL DEFAULT NOW(), "
                    + "updated_at TIMESTAMP NOT NULL DEFAULT NOW())");
            jdbc.execute("CREATE INDEX IF NOT EXISTS idx_task_stage_hook_task ON task_stage_hook (task_id)");
            int n = jdbc.update("UPDATE task_stage_hook SET state='done', updated_at=NOW(), "
                    + "note = COALESCE(note, '') || '（后端重启时正在执行，结果未知，没有重做，请到平台核对）' WHERE state='running'");
            if (n > 0) log.warn("task_stage_hook: {} 个钩子在上次关机时正在执行，已标结束（不重做）", n);
            ready = true;
        } catch (DataAccessException e) {
            log.warn("task_stage_hook 表不可用，步骤钩子只存在内存里: {}", e.getMessage());
        }
    }

    @Override
    public void add(String taskId, String stage, String kind, String payload, String note) {
        if (ready) {
            try {
                jdbc.update("INSERT INTO task_stage_hook (task_id, stage, kind, payload, state, note) VALUES (?,?,?,?,'pending',?)",
                        taskId, stage, kind, payload, note);
                return;
            } catch (DataAccessException e) {
                log.warn("[hook] 写库失败，这个钩子只存在内存里: {}", e.getMessage());
            }
        }
        memory.add(taskId, stage, kind, payload, note);
    }

    @Override
    public Hook claim(String taskId, String stage) {
        Hook h = memory.claim(taskId, stage);
        if (h != null || !ready) return h;
        try {
            List<Hook> got = jdbc.query("UPDATE task_stage_hook SET state='running', updated_at=NOW() WHERE id = ("
                            + "SELECT id FROM task_stage_hook WHERE task_id=? AND stage=? AND state='pending' "
                            + "ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING id, task_id, stage, kind, payload",
                    (rs, i) -> new Hook(-rs.getLong("id"), rs.getString("task_id"), rs.getString("stage"),
                            rs.getString("kind"), rs.getString("payload")),
                    taskId, stage);
            return got.isEmpty() ? null : got.get(0);
        } catch (DataAccessException e) {
            log.warn("[hook] 取钩子失败: {}", e.getMessage());
            return null;
        }
    }

    /** 库里的钩子 id 取负数，与内存里的（正数）区分开 */
    @Override
    public void note(long id, String note, boolean done) {
        if (id > 0) {
            memory.note(id, note, done);
            return;
        }
        if (!ready) return;
        try {
            jdbc.update("UPDATE task_stage_hook SET note=?, state=CASE WHEN ? THEN 'done' ELSE state END, updated_at=NOW() WHERE id=?",
                    note, done, -id);
        } catch (DataAccessException e) {
            log.warn("[hook] 更新钩子提示失败: {}", e.getMessage());
        }
    }

    @Override
    public String latestNote(String taskId) {
        String mem = memory.latestNote(taskId);
        if (mem != null || !ready) return mem;
        try {
            List<String> notes = jdbc.queryForList("SELECT note FROM task_stage_hook WHERE task_id=? AND note IS NOT NULL "
                    + "ORDER BY updated_at DESC, id DESC LIMIT 1", String.class, taskId);
            return notes.isEmpty() ? null : notes.get(0);
        } catch (DataAccessException e) {
            return null;
        }
    }
}
