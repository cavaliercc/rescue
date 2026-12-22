package com.rescue.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 写操作记录落在 {@code agent_action_log} 表。表在启动时 {@code CREATE TABLE IF NOT EXISTS}（与 app_setting 同样做法），
 * 老库不用手工迁移；建表失败就退化成只打日志。所有写入都吞异常——记录失败不能让确认执行跟着失败。
 * 「过期」不靠定时任务：查询时把超过 {@link PendingActions#TTL} 仍是 pending 的当 expired 显示（内存里的 purge 也会顺手改库）。
 */
@Slf4j
@Component
public class JdbcActionLog implements ActionLog {

    private static final int TEXT_MAX = 8000;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private volatile boolean ready;
    /** 后台记录（标题带 {@link #BACKGROUND_MARK}）从登记到结束之间记着，结束时发群通知用 */
    private final Map<String, PendingActions.Pending> background = new java.util.concurrent.ConcurrentHashMap<>();
    private ExternalNotifier notifier;

    public JdbcActionLog(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setNotifier(ExternalNotifier notifier) {
        this.notifier = notifier;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS agent_action_log ("
                    + "id VARCHAR(64) PRIMARY KEY, "
                    + "owner VARCHAR(100), "
                    + "tool VARCHAR(64), "
                    + "title TEXT, "
                    + "summary TEXT, "
                    + "status VARCHAR(20) NOT NULL, "
                    + "result TEXT, "
                    + "error TEXT, "
                    + "created_at TIMESTAMP NOT NULL DEFAULT NOW(), "
                    + "decided_at TIMESTAMP, "
                    + "duration_ms BIGINT)");
            jdbc.execute("CREATE INDEX IF NOT EXISTS idx_agent_action_log_created ON agent_action_log (created_at DESC)");
            // 工具参数：后端重启后重新预检待确认操作用
            jdbc.execute("ALTER TABLE agent_action_log ADD COLUMN IF NOT EXISTS args TEXT");
            ready = true;
        } catch (DataAccessException e) {
            log.warn("agent_action_log 表不可用，AI助手操作记录只打日志: {}", e.getMessage());
        }
    }

    @Override
    public void proposed(PendingActions.Pending p) {
        log.info("[agent-action] {} 生成待确认 {} 「{}」 id={}", p.owner(), p.tool(), p.proposal().title(), p.id());
        if (notifier != null && p.proposal().title().contains(BACKGROUND_MARK)) background.put(p.id(), p);
        if (!ready) return;
        try {
            jdbc.update("INSERT INTO agent_action_log (id, owner, tool, title, summary, status, created_at, args) VALUES (?,?,?,?,?,?,?,?)",
                    p.id(), p.owner(), p.tool(), cut(p.proposal().title()), cut(p.proposal().summary()), "pending",
                    Timestamp.from(p.createdAt()), p.args());
        } catch (DataAccessException e) {
            log.warn("[agent-action] 记录失败（不影响操作）: {}", e.getMessage());
        }
    }

    @Override
    public void finished(String id, String status, Object result, String error, long durationMs) {
        log.info("[agent-action] id={} → {} {}ms{}", id, status, durationMs, error == null ? "" : " " + error);
        PendingActions.Pending bg = background.remove(id);
        if (bg != null) {
            try {
                notifier.backgroundDone(bg.owner(), bg.tool(), bg.proposal().title(), status, resultText(result), error);
            } catch (RuntimeException e) {
                log.warn("[agent-action] 群通知失败（不影响操作）: {}", e.getMessage());
            }
        }
        if (!ready) return;
        try {
            jdbc.update("UPDATE agent_action_log SET status=?, result=?, error=?, decided_at=?, duration_ms=? WHERE id=?",
                    status, cut(resultText(result)), cut(error), Timestamp.from(Instant.now()),
                    "expired".equals(status) ? null : durationMs, id);
        } catch (DataAccessException e) {
            log.warn("[agent-action] 更新记录失败（不影响操作）: {}", e.getMessage());
        }
    }

    @Override
    public Stored takeStored(String id, String owner) {
        if (!ready) return null;
        try {
            List<Stored> got = jdbc.query("UPDATE agent_action_log SET status='executing' "
                            + "WHERE id=? AND owner=? AND status='pending' AND args IS NOT NULL "
                            + "RETURNING id, owner, tool, title, summary, args, created_at",
                    (rs, i) -> new Stored(rs.getString("id"), rs.getString("owner"), rs.getString("tool"),
                            rs.getString("title"), rs.getString("summary"), rs.getString("args"),
                            rs.getTimestamp("created_at").toInstant()),
                    id, owner);
            return got.isEmpty() ? null : got.get(0);
        } catch (DataAccessException e) {
            log.warn("[agent-action] 找回待确认操作失败: {}", e.getMessage());
            return null;
        }
    }

    /** 结果压成人看得懂的文字：带 done 步骤的取步骤，其余存 JSON */
    String resultText(Object result) {
        if (result == null) return null;
        if (result instanceof Map<?, ?> m && m.get("done") instanceof List<?> done) {
            List<String> lines = new ArrayList<>();
            for (Object o : done) lines.add(String.valueOf(o));
            return String.join("\n", lines);
        }
        if (result instanceof CharSequence s) return s.toString();
        try {
            return mapper.writeValueAsString(result);
        } catch (Exception e) {
            return String.valueOf(result);
        }
    }

    @Override
    public Map<String, Object> list(String owner, String tool, String status, String keyword, int page, int size) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("persistent", ready);
        if (!ready) {
            out.put("total", 0);
            out.put("rows", List.of());
            return out;
        }
        int p = Math.max(1, page);
        int s = Math.min(Math.max(1, size), 100);
        // pending 超过 TTL 视为 expired（查询时算，不依赖内存里还有没有这条）。截止时间在 Java 里算：
        // created_at 是按 JVM 时区写进去的，和库里 NOW() 的时区不一定一致
        String statusExpr = "CASE WHEN status='pending' AND created_at < ? THEN 'expired' ELSE status END";
        Timestamp cutoff = Timestamp.from(Instant.now().minus(PendingActions.TTL));
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (notBlank(owner)) {
            where.append(" AND owner = ?");
            args.add(owner);
        }
        if (notBlank(tool)) {
            where.append(" AND tool = ?");
            args.add(tool);
        }
        if (notBlank(status)) {
            where.append(" AND ").append(statusExpr).append(" = ?");
            args.add(cutoff);
            args.add(status);
        }
        if (notBlank(keyword)) {
            where.append(" AND (title ILIKE ? OR summary ILIKE ? OR result ILIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        try {
            Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM agent_action_log" + where, Integer.class, args.toArray());
            List<Object> pageArgs = new ArrayList<>();
            pageArgs.add(cutoff); // SELECT 里的 statusExpr
            pageArgs.addAll(args);
            pageArgs.add(s);
            pageArgs.add((p - 1) * s);
            List<Map<String, Object>> rows = jdbc.query(
                    "SELECT id, owner, tool, title, summary, " + statusExpr + " AS status, result, error, created_at, decided_at, duration_ms"
                            + " FROM agent_action_log" + where + " ORDER BY created_at DESC LIMIT ? OFFSET ?",
                    (rs, i) -> {
                        Map<String, Object> r = new LinkedHashMap<>();
                        r.put("id", rs.getString("id"));
                        r.put("owner", rs.getString("owner"));
                        r.put("tool", rs.getString("tool"));
                        r.put("title", rs.getString("title"));
                        r.put("summary", rs.getString("summary"));
                        r.put("status", rs.getString("status"));
                        r.put("result", rs.getString("result"));
                        r.put("error", rs.getString("error"));
                        r.put("createdAt", fmt(rs.getTimestamp("created_at")));
                        r.put("decidedAt", fmt(rs.getTimestamp("decided_at")));
                        long d = rs.getLong("duration_ms");
                        r.put("durationMs", rs.wasNull() ? null : d);
                        return r;
                    }, pageArgs.toArray());
            out.put("total", total == null ? 0 : total);
            out.put("rows", rows);
        } catch (DataAccessException e) {
            log.warn("[agent-action] 查询记录失败: {}", e.getMessage());
            out.put("total", 0);
            out.put("rows", List.of());
            out.put("error", e.getMessage());
        }
        return out;
    }

    /** 库里是 JVM 时区（容器 UTC）的本地时间，展示换成北京时间 */
    private static String fmt(Timestamp t) {
        return t == null ? null : t.toInstant().atZone(com.rescue.util.PlatformTime.ZONE).format(TIME);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    @Override
    public List<Background> background(String owner, String caseId, Instant after, int limit) {
        if (!ready) return List.of();
        StringBuilder sql = new StringBuilder("SELECT id, owner, tool, title, status, result, error, decided_at FROM agent_action_log "
                + "WHERE title LIKE ? AND status IN ('done','partial','failed','cancelled') AND decided_at IS NOT NULL");
        List<Object> args = new ArrayList<>();
        args.add("%" + BACKGROUND_MARK + "%");
        if (notBlank(owner)) {
            sql.append(" AND owner = ?");
            args.add(owner);
        }
        if (notBlank(caseId)) {
            sql.append(" AND title LIKE ?");
            args.add("%" + caseId.trim() + "%");
        }
        if (after != null) {
            sql.append(" AND decided_at > ?");
            args.add(Timestamp.from(after));
        }
        sql.append(" ORDER BY decided_at DESC LIMIT ?");
        args.add(Math.min(Math.max(1, limit), 50));
        try {
            return jdbc.query(sql.toString(), (rs, i) -> new Background(rs.getString("id"), rs.getString("owner"),
                    rs.getString("tool"), rs.getString("title"), rs.getString("status"),
                    oneLine(rs.getString("error"), rs.getString("result")), rs.getTimestamp("decided_at").toInstant()),
                    args.toArray());
        } catch (DataAccessException e) {
            log.warn("[agent-action] 查后台结果失败: {}", e.getMessage());
            return List.of();
        }
    }

    /** 失败原因，否则结果的最后一行（resultText 把 done 列表存成多行） */
    static String oneLine(String error, String result) {
        if (error != null && !error.isBlank()) return error;
        if (result == null) return "";
        String[] lines = result.strip().split("\n");
        return lines[lines.length - 1].replaceFirst("^[✓·]\\s*", "").strip();
    }

    private static String cut(String s) {
        if (s == null) return null;
        return s.length() > TEXT_MAX ? s.substring(0, TEXT_MAX) + "…" : s;
    }
}
