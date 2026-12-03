package com.rescue.agent;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 后台等着走核算的单落在 {@code agent_settle_wait} 表（一单一行，等待结束就删；启动时 {@code CREATE TABLE IF NOT EXISTS}），
 * 后端重启后 {@link OrderSettlement#resumeSaved} 从这里接着等。写库失败只打 warn，不影响等待本身。
 */
@Slf4j
@Component
public class SettleWaitStore {

    /** 一条等待：{@code account} 是平台核算员用哪个账号（ADMIN / CS） */
    public record Row(String caseId, String owner, String stopAt, String remark, String why, String summary,
                      String account, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;
    private volatile boolean ready;

    public SettleWaitStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS agent_settle_wait ("
                    + "case_id VARCHAR(40) PRIMARY KEY, "
                    + "owner VARCHAR(100), "
                    + "stop_at VARCHAR(20) NOT NULL, "
                    + "remark TEXT, "
                    + "why TEXT, "
                    + "summary TEXT, "
                    + "account VARCHAR(10), "
                    + "created_at TIMESTAMP NOT NULL DEFAULT NOW())");
            ready = true;
        } catch (DataAccessException e) {
            log.warn("agent_settle_wait 表不可用，后台结算重启后不能接着等: {}", e.getMessage());
        }
    }

    public void save(Row r) {
        if (!ready) return;
        try {
            jdbc.update("INSERT INTO agent_settle_wait (case_id, owner, stop_at, remark, why, summary, account, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?) ON CONFLICT (case_id) DO UPDATE SET owner=EXCLUDED.owner, "
                            + "stop_at=EXCLUDED.stop_at, remark=EXCLUDED.remark, why=EXCLUDED.why, summary=EXCLUDED.summary, "
                            + "account=EXCLUDED.account, created_at=EXCLUDED.created_at",
                    r.caseId(), r.owner(), r.stopAt(), r.remark(), r.why(), r.summary(), r.account(), Timestamp.from(r.createdAt()));
        } catch (DataAccessException e) {
            log.warn("[agent] 后台结算 {} 写库失败（不影响等待）: {}", r.caseId(), e.getMessage());
        }
    }

    public void delete(String caseId) {
        if (!ready) return;
        try {
            jdbc.update("DELETE FROM agent_settle_wait WHERE case_id=?", caseId);
        } catch (DataAccessException e) {
            log.warn("[agent] 后台结算 {} 删库失败: {}", caseId, e.getMessage());
        }
    }

    public List<Row> all() {
        List<Row> out = new ArrayList<>();
        if (!ready) return out;
        try {
            out.addAll(jdbc.query("SELECT case_id, owner, stop_at, remark, why, summary, account, created_at "
                            + "FROM agent_settle_wait ORDER BY created_at",
                    (rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant())));
        } catch (DataAccessException e) {
            log.warn("[agent] 读后台结算记录失败: {}", e.getMessage());
        }
        return out;
    }
}
