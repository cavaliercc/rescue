package com.rescue.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

@Slf4j
@Component
public class JwtUtil {

    private final SecretKey key;
    private final long expiration;

    public JwtUtil(@Value("${app.jwt.secret:}") String secret, @Value("${app.jwt.expiration}") long expiration) {
        this.key = keyOf(secret);
        this.expiration = expiration;
    }

    /** 没配就临时生成一把：重启后要重新登录，但不会有一把写在仓库里、谁都能拿来伪造登录的密钥 */
    private static SecretKey keyOf(String secret) {
        if (secret.isBlank()) {
            log.warn("没有设置 JWT_SECRET，临时生成了登录密钥：每次重启后端，所有人都要重新登录");
            return Jwts.SIG.HS512.key().build();
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) throw new IllegalStateException("JWT_SECRET 太短，至少要 32 个字符");
        return Keys.hmacShaKeyFor(bytes);
    }

    public String generateToken(String username) {
        return Jwts.builder()
                .subject(username)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + expiration))
                .signWith(key)
                .compact();
    }

    public String extractUsername(String token) {
        return getClaims(token).getSubject();
    }

    /** 签发时刻，秒 */
    public long issuedAt(String token) {
        return getClaims(token).getIssuedAt().getTime() / 1000;
    }

    public boolean isTokenValid(String token) {
        try {
            Claims claims = getClaims(token);
            return claims.getExpiration().after(new Date());
        } catch (Exception e) {
            return false;
        }
    }

    private Claims getClaims(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
