package com.rescue.security;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class LoginAttemptsTest {

    private long now = 1_000_000;
    private final LoginAttempts attempts = new LoginAttempts() {
        @Override
        long nowMillis() {
            return now;
        }
    };

    private void fail(String user, String ip, int times) {
        for (int i = 0; i < times; i++) assertFalse(attempts.tryAcquire(user, ip).blocked());
    }

    @Test
    void blocksAfterFiveFailuresAndRecoversAfterFiveMinutes() {
        for (int left = 4; left >= 0; left--) assertEquals(left, attempts.tryAcquire("admin", "1.1.1.1").left());
        assertEquals(300, attempts.tryAcquire("admin", "1.1.1.1").blockedSeconds());

        now += 299_000;
        assertEquals(1, attempts.tryAcquire("admin", "1.1.1.1").blockedSeconds(), "锁定期间再试不延长时间");
        now += 1_000;
        assertEquals(4, attempts.tryAcquire("admin", "1.1.1.1").left(), "到点后重新从 0 计");
    }

    @Test
    void countsPerAccountAndIp() {
        fail("admin", "1.1.1.1", 5);
        assertFalse(attempts.tryAcquire("admin", "2.2.2.2").blocked());
        assertFalse(attempts.tryAcquire("other", "1.1.1.1").blocked());
        assertTrue(attempts.tryAcquire(" Admin ", "1.1.1.1").blocked(), "大小写和空格不能绕过");
    }

    @Test
    void successClearsAndReleaseGivesBackOne() {
        fail("admin", "1.1.1.1", 4);
        attempts.succeeded("admin", "1.1.1.1");
        assertEquals(4, attempts.tryAcquire("admin", "1.1.1.1").left());
        attempts.release("admin", "1.1.1.1");
        assertEquals(4, attempts.tryAcquire("admin", "1.1.1.1").left());
    }

    @Test
    void parallelRequestsCannotExceedTheLimit() {
        AtomicInteger allowed = new AtomicInteger();
        IntStream.range(0, 200).parallel().forEach(i -> {
            if (!attempts.tryAcquire("admin", "1.1.1.1").blocked()) allowed.incrementAndGet();
        });
        assertEquals(LoginAttempts.MAX_FAILURES, allowed.get());
    }

    @Test
    void memoryIsBounded() {
        for (int i = 0; i < LoginAttempts.MAX_KEYS + 50; i++) attempts.tryAcquire("u" + i, "1.1.1.1");
        assertEquals(LoginAttempts.MAX_KEYS, attempts.size());
    }
}
