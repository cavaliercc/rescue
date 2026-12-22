package com.rescue.agent;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 常用指令：每个登录用户自己存的几句话，页面上点一下就发。存库（{@code agent_template}，启动时建表），换设备也在。
 * 按存的先后排，位置不变，免得点错。
 */
@Slf4j
@Component
public class AgentTemplates {

    static final int MAX_PER_USER = 30;
    static final int MAX_CHARS = 500;

    /** {@code send}：true 点一下直接发送；false 只填进输入框，改完再发 */
    public record Template(long id, String text, boolean send) {
    }

    private final JdbcTemplate jdbc;

    public AgentTemplates(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS agent_template ("
                    + "id BIGSERIAL PRIMARY KEY, "
                    + "owner VARCHAR(100) NOT NULL, "
                    + "text VARCHAR(" + MAX_CHARS + ") NOT NULL, "
                    + "send BOOLEAN NOT NULL DEFAULT TRUE, "
                    + "created_at TIMESTAMP NOT NULL DEFAULT NOW(), "
                    + "UNIQUE (owner, text))");
        } catch (DataAccessException e) {
            log.warn("agent_template 表不可用，常用指令存不了: {}", e.getMessage());
        }
    }

    public List<Template> list(String owner) {
        return jdbc.query("SELECT id, text, send FROM agent_template WHERE owner=? ORDER BY id",
                (rs, i) -> new Template(rs.getLong("id"), rs.getString("text"), rs.getBoolean("send")), owner);
    }

    /** 同一句话再存一次 = 改它的发送方式，不会出现两条 */
    public List<Template> save(String owner, String rawText, boolean send) {
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) throw new AgentException("指令不能为空");
        if (text.length() > MAX_CHARS) throw new AgentException("指令最长 " + MAX_CHARS + " 字（现在 " + text.length() + " 字）");
        List<Template> mine = list(owner);
        if (mine.size() >= MAX_PER_USER && mine.stream().noneMatch(t -> t.text().equals(text))) {
            throw new AgentException("最多存 " + MAX_PER_USER + " 条常用指令，先删掉几条");
        }
        jdbc.update("INSERT INTO agent_template (owner, text, send) VALUES (?,?,?) "
                + "ON CONFLICT (owner, text) DO UPDATE SET send=EXCLUDED.send", owner, text, send);
        return list(owner);
    }

    /** 只能删自己的；已经不在了也算删成功 */
    public List<Template> delete(String owner, long id) {
        jdbc.update("DELETE FROM agent_template WHERE id=? AND owner=?", id, owner);
        return list(owner);
    }
}
