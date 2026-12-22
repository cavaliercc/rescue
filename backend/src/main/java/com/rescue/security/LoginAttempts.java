package com.rescue.security;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 登录失败次数限制：同一账号 + 同一 IP 连续输错 {@link #MAX_FAILURES} 次，锁 {@link #LOCK}。
 * 按「账号 + IP」而不是只按账号计：别人拿你的账号乱试，锁的是对方那个 IP，不会把你挡在外面。
 * 只记在内存里，重启清零。
 *
 * <p>先占次数、再校验密码（{@link #tryAcquire}）：如果等校验失败了才记数，同时发一批请求就能全部绕过限制。
 */
@Component
public class LoginAttempts {

    public static final int MAX_FAILURES = 5;
    public static final Duration LOCK = Duration.ofMinutes(5);
    /** 账号名是对方随便填的，记录数要封顶；满了先丢最久没动过的 */
    static final int MAX_KEYS = 10_000;

    private record Entry(int count, long expiresAt) {}

    /** left：这次再失败还剩几次；blockedSeconds > 0 表示已锁定，不用再校验密码 */
    public record Ticket(int left, long blockedSeconds) {
        public boolean blocked() {
            return blockedSeconds > 0;
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
            return size() > MAX_KEYS;
        }
    };

    /** 登录前调用，占掉一次机会。锁定期间的请求不会延长锁定时间。 */
    public synchronized Ticket tryAcquire(String username, String ip) {
        String key = key(username, ip);
        long now = nowMillis();
        Entry e = entries.get(key);
        if (e != null && e.expiresAt <= now) e = null;
        if (e != null && e.count >= MAX_FAILURES) {
            return new Ticket(0, Math.max(1, (e.expiresAt - now + 999) / 1000));
        }
        int count = e == null ? 1 : e.count + 1;
        entries.put(key, new Entry(count, now + LOCK.toMillis()));
        return new Ticket(MAX_FAILURES - count, 0);
    }

    /** 登录成功，之前输错的不再计 */
    public synchronized void succeeded(String username, String ip) {
        entries.remove(key(username, ip));
    }

    /** 不是密码的问题（比如数据库连不上），把占的这次还回去 */
    public synchronized void release(String username, String ip) {
        entries.computeIfPresent(key(username, ip),
                (k, e) -> e.count <= 1 ? null : new Entry(e.count - 1, e.expiresAt));
    }

    long nowMillis() {
        return System.currentTimeMillis();
    }

    synchronized int size() {
        return entries.size();
    }

    private static String key(String username, String ip) {
        String name = username.strip().toLowerCase(Locale.ROOT);
        return (name.length() > 64 ? name.substring(0, 64) : name) + '|' + ip;
    }
}
