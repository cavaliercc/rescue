package com.rescue.multiorder;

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
 * 待发列表落在 {@code multi_order_list} 表：每人每个页面一行（启动时建表）。
 * 建单请求体（{@code bodies}）只在开始发单时写一次，逐单推进时只更新行状态。
 */
@Slf4j
@Component
public class MultiOrderStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public MultiOrderStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** 库里的一行；{@code job} / {@code bodies} 可能是 null */
    public record Saved(String owner, String page, long rev, List<Map<String, Object>> rows, Map<String, Object> job,
                        Map<String, Map<String, Object>> bodies, List<String> simBatchIds) {
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS multi_order_list ("
                    + "owner VARCHAR(100) NOT NULL, "
                    + "page VARCHAR(20) NOT NULL, "
                    + "rev BIGINT NOT NULL, "
                    + "rows_json TEXT NOT NULL, "
                    + "job_json TEXT, "
                    + "bodies_json TEXT, "
                    + "sim_batches TEXT, "
                    + "sending BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), "
                    + "PRIMARY KEY (owner, page))");
        } catch (DataAccessException e) {
            log.warn("multi_order_list 表不可用，待发列表重启后会丢: {}", e.getMessage());
        }
    }

    /** 写不进库就抛：发单前必须先落库，否则重启后不知道哪单发过 */
    public void save(Saved s, boolean sending) {
        jdbc.update("INSERT INTO multi_order_list (owner, page, rev, rows_json, job_json, bodies_json, sim_batches, sending) "
                        + "VALUES (?,?,?,?,?,?,?,?) ON CONFLICT (owner, page) DO UPDATE SET rev=EXCLUDED.rev, rows_json=EXCLUDED.rows_json, "
                        + "job_json=EXCLUDED.job_json, bodies_json=EXCLUDED.bodies_json, sim_batches=EXCLUDED.sim_batches, "
                        + "sending=EXCLUDED.sending, updated_at=NOW()",
                s.owner(), s.page(), s.rev(), json(s.rows()), json(s.job()), json(s.bodies()), json(s.simBatchIds()), sending);
    }

    /** 发单途中：只更新行和进度，不重写请求体 */
    public void progress(Saved s, boolean sending) {
        jdbc.update("UPDATE multi_order_list SET rev=?, rows_json=?, job_json=?, sending=?, updated_at=NOW() WHERE owner=? AND page=?",
                s.rev(), json(s.rows()), json(s.job()), sending, s.owner(), s.page());
    }

    /** 没有回 null */
    public Saved load(String owner, String page) {
        List<Saved> got = query("WHERE owner=? AND page=?", owner, page);
        return got.isEmpty() ? null : got.get(0);
    }

    /** 重启前正在发单的 */
    public List<Saved> sending() {
        return query("WHERE sending");
    }

    private List<Saved> query(String where, Object... args) {
        List<Saved> out = new ArrayList<>();
        jdbc.query("SELECT owner, page, rev, rows_json, job_json, bodies_json, sim_batches FROM multi_order_list " + where, rs -> {
            out.add(new Saved(rs.getString("owner"), rs.getString("page"), rs.getLong("rev"),
                    parse(rs.getString("rows_json"), new TypeReference<List<Map<String, Object>>>() {}),
                    parse(rs.getString("job_json"), new TypeReference<Map<String, Object>>() {}),
                    parse(rs.getString("bodies_json"), new TypeReference<Map<String, Map<String, Object>>>() {}),
                    parse(rs.getString("sim_batches"), new TypeReference<List<String>>() {})));
        }, args);
        return out;
    }

    private String json(Object v) {
        if (v == null) return null;
        try {
            return mapper.writeValueAsString(v);
        } catch (Exception e) {
            throw new IllegalStateException("待发列表存不了：" + e.getMessage(), e);
        }
    }

    private <T> T parse(String json, TypeReference<T> type) {
        if (json == null) return null;
        try {
            return mapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("待发列表读不出来：" + e.getMessage(), e);
        }
    }
}
