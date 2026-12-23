package com.rescue.reportrun;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.reportrun.TrialOrder.Attempt;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 报备运行落在 {@code report_run} 表（启动时建）。{@code body} 是整份 {@link ReportRun}；正在提交的建单单独一列，
 * 一个来源可能要试一百多次，每次都重写整份太重。{@code active} = 后台正在跑，重启后按它接着跑。
 */
@Slf4j
@Component
public class ReportRunStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public ReportRunStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS report_run ("
                    + "id VARCHAR(40) PRIMARY KEY, "
                    + "owner VARCHAR(100) NOT NULL, "
                    + "kind VARCHAR(20) NOT NULL, "
                    + "body TEXT NOT NULL, "
                    + "attempt TEXT, "
                    + "file BYTEA, "
                    + "active BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), "
                    + "updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW())");
            jdbc.execute("CREATE INDEX IF NOT EXISTS idx_report_run_owner ON report_run (owner, kind, created_at DESC)");
        } catch (DataAccessException e) {
            log.warn("report_run 表不可用，报备批量跑不了: {}", e.getMessage());
        }
    }

    /** {@code file}：上传的原表，导出结果时在它上面回写；新增报备没有 */
    public void create(ReportRun r, byte[] file) {
        jdbc.update("INSERT INTO report_run (id, owner, kind, body, file, active) VALUES (?,?,?,?,?,?)",
                r.getId(), r.getOwner(), r.getKind(), json(r), file, r.active());
    }

    /** 写不进库就抛：建单、报备之前必须先落库，否则重启后不知道哪些提交过 */
    public void save(ReportRun r) {
        int n = jdbc.update("UPDATE report_run SET body=?, attempt=?, active=?, updated_at=NOW() WHERE id=?",
                json(r), json(r.getAttempt()), r.active(), r.getId());
        if (n == 0) throw new IllegalStateException("这次记录已经清掉了");
    }

    public void saveAttempt(String id, Attempt a) {
        jdbc.update("UPDATE report_run SET attempt=? WHERE id=?", json(a), id);
    }

    /** 没有回 null */
    public ReportRun load(String id) {
        List<ReportRun> got = query("WHERE id=?", id);
        return got.isEmpty() ? null : got.get(0);
    }

    /** 某人在一个页面上的，新的在前 */
    public List<ReportRun> list(String owner, String kind) {
        return query("WHERE owner=? AND kind=? ORDER BY created_at DESC, id DESC", owner, kind);
    }

    /** 重启前正在跑的 */
    public List<ReportRun> active() {
        return query("WHERE active ORDER BY created_at");
    }

    public byte[] file(String id) {
        List<byte[]> got = jdbc.query("SELECT file FROM report_run WHERE id=?", (rs, i) -> rs.getBytes(1), id);
        return got.isEmpty() ? null : got.get(0);
    }

    public void delete(String id) {
        jdbc.update("DELETE FROM report_run WHERE id=?", id);
    }

    private List<ReportRun> query(String where, Object... args) {
        List<ReportRun> out = new ArrayList<>();
        jdbc.query("SELECT body, attempt FROM report_run " + where, rs -> {
            ReportRun r = parse(rs.getString("body"), ReportRun.class);
            r.setAttempt(parse(rs.getString("attempt"), Attempt.class));
            out.add(r);
        }, args);
        return out;
    }

    private String json(Object v) {
        if (v == null) return null;
        try {
            return mapper.writeValueAsString(v);
        } catch (Exception e) {
            throw new IllegalStateException("报备记录存不了：" + e.getMessage(), e);
        }
    }

    private <T> T parse(String json, Class<T> type) {
        if (json == null) return null;
        try {
            return mapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("报备记录读不出来：" + e.getMessage(), e);
        }
    }
}
