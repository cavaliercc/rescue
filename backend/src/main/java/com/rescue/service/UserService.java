package com.rescue.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.rescue.entity.User;
import com.rescue.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

@Service
@RequiredArgsConstructor
public class UserService implements UserDetailsService {

    private final UserMapper userMapper;
    private final JdbcTemplate jdbc;
    private volatile boolean columnReady;

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username));
        if (user == null) {
            throw new UsernameNotFoundException("用户不存在: " + username);
        }
        return new org.springframework.security.core.userdetails.User(
                user.getUsername(), user.getPassword(), Collections.emptyList());
    }

    /** 账号还在，且令牌不早于最近一次改密码。每个请求都会走到这里。 */
    public boolean acceptsToken(String username, long issuedAtSeconds) {
        ensureColumn();
        List<Long> after = jdbc.queryForList(
                "SELECT token_valid_after FROM users WHERE username = ?", Long.class, username);
        return !after.isEmpty() && issuedAtSeconds >= after.get(0);
    }

    /** 换密码，同时让之前签发的登录令牌全部作废 */
    public void updatePassword(String username, String passwordHash) {
        ensureColumn();
        jdbc.update("UPDATE users SET password = ?, token_valid_after = ?, updated_at = now() WHERE username = ?",
                passwordHash, System.currentTimeMillis() / 1000, username);
    }

    /** 老库补列。放在用到时做：启动那一刻数据库没好的话，之后还会再试，不会一直缺列 */
    private void ensureColumn() {
        if (columnReady) return;
        jdbc.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS token_valid_after BIGINT NOT NULL DEFAULT 0");
        columnReady = true;
    }

    public User findByUsername(String username) {
        return userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username));
    }
}
