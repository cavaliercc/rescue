package com.rescue.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 批量模拟的批次落在 {@code agent_batch} 表（一批一行，整批状态存 JSON；启动时 {@code CREATE TABLE IF NOT EXISTS}），
 * 后端重启后 {@link BatchSimulation} 从这里接着排没跑完的单。写库失败只打 warn，不影响批量本身。
 */
@Slf4j
@Component
public class BatchStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private volatile boolean ready;

    public BatchStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS agent_batch ("
                    + "id VARCHAR(40) PRIMARY KEY, "
                    + "owner VARCHAR(100), "
                    + "data TEXT NOT NULL, "
                    + "finished BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "created_at TIMESTAMP NOT NULL DEFAULT NOW(), "
                    + "updated_at TIMESTAMP NOT NULL DEFAULT NOW())");
            ready = true;
        } catch (DataAccessException e) {
            log.warn("agent_batch 表不可用，批量模拟重启后不能接着跑: {}", e.getMessage());
        }
    }

    public void save(String id, String owner, boolean finished, Map<String, Object> data) {
        if (!ready) return;
        try {
            jdbc.update("INSERT INTO agent_batch (id, owner, data, finished) VALUES (?,?,?,?) "
                            + "ON CONFLICT (id) DO UPDATE SET data=EXCLUDED.data, finished=EXCLUDED.finished, updated_at=NOW()",
                    id, owner, mapper.writeValueAsString(data), finished);
        } catch (Exception e) {
            log.warn("[agent] 批次 {} 写库失败（不影响批量）: {}", id, e.getMessage());
        }
    }

    /** 最近的若干批（新的在前） */
    public List<Map<String, Object>> recent(int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!ready) return out;
        try {
            for (String json : jdbc.queryForList("SELECT data FROM agent_batch ORDER BY created_at DESC LIMIT ?", String.class, limit)) {
                try {
                    out.add(mapper.readValue(json, new TypeReference<Map<String, Object>>() {}));
                } catch (Exception e) {
                    log.warn("[agent] 批次记录读不出来，跳过: {}", e.getMessage());
                }
            }
        } catch (DataAccessException e) {
            log.warn("[agent] 读批次记录失败: {}", e.getMessage());
        }
        return out;
    }
}
