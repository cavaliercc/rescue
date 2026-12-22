package com.rescue.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI助手的历史对话（{@code agent_conversation}，启动时建表）：页面把整段对话存上来，换浏览器也能打开接着聊。
 * 内容原样存、原样回，后端不解释；调模型仍由页面带历史上来。
 * <p>
 * 每人可以有多个对话，不做「一个账号一份、自动同步」：登录账号可能几个人共用，那样会串在一起。
 * 同一个对话在两处打开时靠 {@code rev} 防覆盖：版本对不上就不存，页面另存成新对话。
 */
@Slf4j
@Component
public class AgentConversations {

    /** 每人最多留这么多个，再多就删最久没动的 */
    static final int MAX_PER_USER = 100;
    static final int MAX_CHARS = 1_000_000;
    private static final int MAX_TITLE = 60;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public AgentConversations(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS agent_conversation ("
                    + "id VARCHAR(64) PRIMARY KEY, "
                    + "owner VARCHAR(100) NOT NULL, "
                    + "title VARCHAR(100) NOT NULL, "
                    + "data TEXT NOT NULL, "
                    + "turns INT NOT NULL, "
                    + "rev BIGINT NOT NULL, "
                    + "updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW())");
            jdbc.execute("CREATE INDEX IF NOT EXISTS idx_agent_conversation_owner ON agent_conversation (owner, updated_at DESC)");
        } catch (DataAccessException e) {
            log.warn("agent_conversation 表不可用，对话只存在浏览器里: {}", e.getMessage());
        }
    }

    /** 最近动过的在前，不带内容 */
    public List<Map<String, Object>> list(String owner) {
        return jdbc.query("SELECT id, title, turns, updated_at FROM agent_conversation WHERE owner=? ORDER BY updated_at DESC", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString("id"));
            m.put("title", rs.getString("title"));
            m.put("turns", rs.getInt("turns"));
            m.put("updatedAt", rs.getTimestamp("updated_at").getTime());
            return m;
        }, owner);
    }

    /** {@code {id, title, rev, turns: [...]}}；没有或不是自己的回 null */
    public Map<String, Object> get(String owner, String id) {
        List<Map<String, Object>> got = jdbc.query("SELECT id, title, data, rev FROM agent_conversation WHERE id=? AND owner=?", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString("id"));
            m.put("title", rs.getString("title"));
            m.put("rev", rs.getLong("rev"));
            m.put("turns", parse(rs.getString("data")));
            return m;
        }, id, owner);
        return got.isEmpty() ? null : got.get(0);
    }

    /**
     * 存整段对话。{@code rev}：页面手上的版本，0 = 新对话。
     *
     * @return 新版本号；别处改过 / 已被删，回 -1，什么都不写
     */
    public long save(String owner, String id, long rev, String title, List<?> turns) {
        if (id == null || !id.matches("[A-Za-z0-9-]{8,64}")) throw new AgentException("对话编号不对");
        if (turns == null || turns.isEmpty()) throw new AgentException("对话是空的");
        String t = title == null || title.isBlank() ? "未命名" : title.strip();
        if (t.length() > MAX_TITLE) t = t.substring(0, MAX_TITLE);
        String data;
        try {
            data = mapper.writeValueAsString(turns);
        } catch (Exception e) {
            throw new AgentException("对话存不了：" + e.getMessage());
        }
        if (data.length() > MAX_CHARS) throw new AgentException("对话太长，存不下");
        if (rev <= 0) {
            int n = jdbc.update("INSERT INTO agent_conversation (id, owner, title, data, turns, rev) VALUES (?,?,?,?,?,1) "
                    + "ON CONFLICT (id) DO NOTHING", id, owner, t, data, turns.size());
            if (n == 0) return -1;
            jdbc.update("DELETE FROM agent_conversation WHERE owner=? AND id NOT IN "
                    + "(SELECT id FROM agent_conversation WHERE owner=? ORDER BY updated_at DESC LIMIT ?)", owner, owner, MAX_PER_USER);
            return 1;
        }
        int n = jdbc.update("UPDATE agent_conversation SET title=?, data=?, turns=?, rev=rev+1, updated_at=NOW() "
                + "WHERE id=? AND owner=? AND rev=?", t, data, turns.size(), id, owner, rev);
        return n == 0 ? -1 : rev + 1;
    }

    public void delete(String owner, String id) {
        jdbc.update("DELETE FROM agent_conversation WHERE id=? AND owner=?", id, owner);
    }

    private List<Object> parse(String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<Object>>() {});
        } catch (Exception e) {
            throw new AgentException("这个对话的内容读不出来");
        }
    }
}
