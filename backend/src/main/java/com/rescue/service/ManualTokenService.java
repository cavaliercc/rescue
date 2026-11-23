package com.rescue.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 手动填写的外部平台令牌（esb-token）。自动登录（3 步登录）用不了时，在前端顶栏「令牌」里手工贴一个，
 * {@code ExternalAuthController} 取令牌时优先用它、不再去自动登录。
 *
 * <p>两个槽位：{@code operator} = 坐席（订单 / 派单 / 车辆 / 报备配置等全部坐席接口），
 * {@code supplier} = 救援公司报备账号（只用于 {@code problemReport/record/add}）。</p>
 *
 * <p>存在 {@code app_setting} 表里，后端重启不丢；表在启动时 {@code CREATE TABLE IF NOT EXISTS}，
 * 老库不用手工迁移。数据库不可用时退化为只存内存。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ManualTokenService {

    public static final String OPERATOR = "operator";
    public static final String SUPPLIER = "supplier";

    private static final String KEY_PREFIX = "manual_token.";

    private final JdbcTemplate jdbc;

    /**
     * 一个槽位的令牌。{@code rejectedAt} = 最近一次被平台拒绝（401 / 校验失败）的时刻，
     * {@code verifiedAt} = 最近一次校验通过的时刻；都只在内存里，重启后清空。
     */
    public record Entry(String token, long updatedAt, Long rejectedAt, Long verifiedAt) {
        Entry withRejected(long at) { return new Entry(token, updatedAt, at, verifiedAt); }
        Entry withVerified(long at) { return new Entry(token, updatedAt, null, at); }
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private volatile boolean persistent = false;

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS app_setting ("
                    + "setting_key VARCHAR(64) PRIMARY KEY, "
                    + "setting_value TEXT, "
                    + "updated_at TIMESTAMP NOT NULL DEFAULT NOW())");
            jdbc.query("SELECT setting_key, setting_value, updated_at FROM app_setting WHERE setting_key LIKE ?",
                    rs -> {
                        String role = rs.getString("setting_key").substring(KEY_PREFIX.length());
                        String token = rs.getString("setting_value");
                        Timestamp at = rs.getTimestamp("updated_at");
                        if (token != null && !token.isBlank()) {
                            entries.put(role, new Entry(token, at == null ? 0 : at.getTime(), null, null));
                        }
                    }, KEY_PREFIX + "%");
            persistent = true;
            if (!entries.isEmpty()) log.info("已载入手动令牌: {}", entries.keySet());
        } catch (DataAccessException e) {
            log.warn("app_setting 表不可用，手动令牌只存内存（重启会丢）: {}", e.getMessage());
        }
    }

    /** 槽位名校验：只认 operator / supplier */
    public static String role(String role) {
        String r = role == null ? OPERATOR : role.trim().toLowerCase();
        if (!OPERATOR.equals(r) && !SUPPLIER.equals(r)) {
            throw new IllegalArgumentException("未知的令牌类型: " + role + "（只支持 operator / supplier）");
        }
        return r;
    }

    /** 当前手动令牌；没填返回 null */
    public String get(String role) {
        Entry e = entries.get(role);
        return e == null ? null : e.token();
    }

    public Entry entry(String role) {
        return entries.get(role);
    }

    /** 保存（覆盖）。传进来的值先做清洗，见 {@link #normalize} */
    public Entry set(String role, String raw) {
        String token = normalize(raw);
        if (token.isEmpty()) throw new IllegalArgumentException("令牌不能为空");
        long now = System.currentTimeMillis();
        Entry entry = new Entry(token, now, null, null);
        entries.put(role, entry);
        if (persistent) {
            try {
                jdbc.update("INSERT INTO app_setting (setting_key, setting_value, updated_at) VALUES (?, ?, ?) "
                                + "ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, "
                                + "updated_at = EXCLUDED.updated_at",
                        KEY_PREFIX + role, token, new Timestamp(now));
            } catch (DataAccessException e) {
                log.warn("手动令牌写库失败（仍在内存中生效）: {}", e.getMessage());
            }
        }
        log.info("手动令牌已更新 role={} token={}", role, preview(token));
        return entry;
    }

    public void clear(String role) {
        entries.remove(role);
        if (persistent) {
            try {
                jdbc.update("DELETE FROM app_setting WHERE setting_key = ?", KEY_PREFIX + role);
            } catch (DataAccessException e) {
                log.warn("手动令牌删库失败: {}", e.getMessage());
            }
        }
        log.info("手动令牌已清除 role={}", role);
    }

    /** 平台拒绝了这个令牌（只在令牌没被换掉时记，避免把新令牌标成失效） */
    public void markRejected(String role, String token) {
        entries.computeIfPresent(role, (k, e) -> e.token().equals(token) ? e.withRejected(System.currentTimeMillis()) : e);
    }

    public void markVerified(String role, String token) {
        entries.computeIfPresent(role, (k, e) -> e.token().equals(token) ? e.withVerified(System.currentTimeMillis()) : e);
    }

    /** 给前端看的状态：不回传完整令牌，只回首尾几位 */
    public Map<String, Object> status(String role) {
        Entry e = entries.get(role);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("set", e != null);
        if (e != null) {
            out.put("preview", preview(e.token()));
            out.put("length", e.token().length());
            out.put("updatedAt", e.updatedAt());
            if (e.rejectedAt() != null) out.put("rejectedAt", e.rejectedAt());
            if (e.verifiedAt() != null) out.put("verifiedAt", e.verifiedAt());
        }
        return out;
    }

    public boolean isPersistent() {
        return persistent;
    }

    /**
     * 清洗粘贴进来的值：去首尾空白和引号，去掉从请求头里连带复制的 {@code esb-token:} 前缀，
     * 以及误带的 {@code Bearer }。
     */
    static String normalize(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.regionMatches(true, 0, "esb-token", 0, "esb-token".length())) {
            s = s.substring("esb-token".length()).trim();
            if (s.startsWith(":") || s.startsWith("=")) s = s.substring(1).trim();
        }
        if (s.regionMatches(true, 0, "Bearer ", 0, "Bearer ".length())) s = s.substring("Bearer ".length()).trim();
        while (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    static String preview(String token) {
        if (token == null) return "";
        if (token.length() <= 12) return token.substring(0, Math.min(3, token.length())) + "…";
        return token.substring(0, 6) + "…" + token.substring(token.length() - 4);
    }
}
