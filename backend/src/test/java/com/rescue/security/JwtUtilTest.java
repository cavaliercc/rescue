package com.rescue.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtUtilTest {

    private static final String SECRET = "0123456789012345678901234567890123456789";

    @Test
    void sameSecretKeepsPeopleLoggedInAcrossRestarts() {
        String token = new JwtUtil(SECRET, 60_000).generateToken("admin");
        JwtUtil restarted = new JwtUtil(SECRET, 60_000);
        assertTrue(restarted.isTokenValid(token));
        assertEquals("admin", restarted.extractUsername(token));
        assertFalse(new JwtUtil(SECRET + "x", 60_000).isTokenValid(token));
    }

    @Test
    void withoutASecretEachStartMakesItsOwn() {
        JwtUtil a = new JwtUtil("", 60_000);
        String token = a.generateToken("admin");
        assertTrue(a.isTokenValid(token));
        assertFalse(new JwtUtil(" ", 60_000).isTokenValid(token), "两次启动的密钥不一样");
    }

    @Test
    void aShortSecretStopsTheStart() {
        assertEquals("JWT_SECRET 太短，至少要 32 个字符", assertThrows(IllegalStateException.class, () -> new JwtUtil("short", 60_000)).getMessage());
    }
}
