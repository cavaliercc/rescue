package com.rescue.multiorder;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.multiorder.PreAcceptService.Run;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** 预派单接单落在 {@code pre_accept_run} 表：每人一行（启动时建表）。{@code active} = 后台正在接单，重启后按它接着做 */
@Slf4j
@Component
public class PreAcceptStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public PreAcceptStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS pre_accept_run ("
                    + "owner VARCHAR(100) PRIMARY KEY, "
                    + "body TEXT NOT NULL, "
                    + "active BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW())");
        } catch (DataAccessException e) {
            log.warn("pre_accept_run 表不可用，预派单接不了单: {}", e.getMessage());
        }
    }

    /** 写不进库就抛：接单前必须先落库，否则重启后不知道哪条报过 */
    public void save(Run r) {
        jdbc.update("INSERT INTO pre_accept_run (owner, body, active) VALUES (?,?,?) "
                        + "ON CONFLICT (owner) DO UPDATE SET body=EXCLUDED.body, active=EXCLUDED.active, updated_at=NOW()",
                r.getOwner(), json(r), r.active());
    }

    /** 没有回 null */
    public Run load(String owner) {
        List<Run> got = query("WHERE owner=?", owner);
        return got.isEmpty() ? null : got.get(0);
    }

    /** 重启前正在接单的 */
    public List<Run> active() {
        return query("WHERE active");
    }

    private List<Run> query(String where, Object... args) {
        return jdbc.query("SELECT body FROM pre_accept_run " + where, (rs, i) -> parse(rs.getString(1)), args);
    }

    private String json(Run r) {
        try {
            return mapper.writeValueAsString(r);
        } catch (Exception e) {
            throw new IllegalStateException("接单记录存不了：" + e.getMessage(), e);
        }
    }

    private Run parse(String json) {
        try {
            return mapper.readValue(json, Run.class);
        } catch (Exception e) {
            throw new IllegalStateException("接单记录读不出来：" + e.getMessage(), e);
        }
    }
}
