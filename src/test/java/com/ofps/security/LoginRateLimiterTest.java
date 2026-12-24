package com.ofps.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA bug found 2026-08-21 (Final Phase security review): POST /api/auth/login had no
 * throttling at all — an unthrottled password-guessing surface against every account.
 * This pins CLAUDE.md §12's exact spec: 5 attempts / 15 min / (IP + username).
 */
class LoginRateLimiterTest {

    @Test
    @DisplayName("Not locked before any failures")
    void notLockedInitially() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        assertThat(limiter.isLocked("1.2.3.4", "admin")).isFalse();
    }

    @Test
    @DisplayName("Locks out after the 5th failed attempt, not before")
    void locksAfterFifthFailure() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure("1.2.3.4", "admin");
            assertThat(limiter.isLocked("1.2.3.4", "admin")).as("attempt " + (i + 1)).isFalse();
        }
        limiter.recordFailure("1.2.3.4", "admin");
        assertThat(limiter.isLocked("1.2.3.4", "admin")).isTrue();
    }

    @Test
    @DisplayName("A successful login clears the counter")
    void successClearsCounter() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i < 5; i++) limiter.recordFailure("1.2.3.4", "admin");
        assertThat(limiter.isLocked("1.2.3.4", "admin")).isTrue();

        limiter.recordSuccess("1.2.3.4", "admin");

        assertThat(limiter.isLocked("1.2.3.4", "admin")).isFalse();
    }

    @Test
    @DisplayName("Lockout is scoped per (IP, username) — a different IP or username is unaffected")
    void lockoutIsScopedPerIpAndUsername() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i < 5; i++) limiter.recordFailure("1.2.3.4", "admin");
        assertThat(limiter.isLocked("1.2.3.4", "admin")).isTrue();

        assertThat(limiter.isLocked("5.6.7.8", "admin")).as("different IP").isFalse();
        assertThat(limiter.isLocked("1.2.3.4", "hr")).as("different username").isFalse();
    }

    @Test
    @DisplayName("Username matching is case-insensitive")
    void usernameMatchingIsCaseInsensitive() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i < 5; i++) limiter.recordFailure("1.2.3.4", "Admin@OryFolks.com");
        assertThat(limiter.isLocked("1.2.3.4", "admin@oryfolks.com")).isTrue();
    }

    @Test
    @DisplayName("IPv4 and IPv6 localhost addresses share the same rate-limit bucket")
    void localhostIpv4AndIpv6ShareBucket() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        limiter.recordFailure("127.0.0.1", "admin");
        limiter.recordFailure("0:0:0:0:0:0:0:1", "admin");
        limiter.recordFailure("::1", "admin");
        limiter.recordFailure("[::1]", "admin");
        limiter.recordFailure("127.0.0.1", "admin");
        assertThat(limiter.isLocked("127.0.0.1", "admin")).isTrue();
        assertThat(limiter.isLocked("::1", "admin")).isTrue();
    }

    @Test
    @DisplayName("IP with port is cleaned to base IP")
    void stripsPortFromIp() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i < 5; i++) limiter.recordFailure("10.0.0.1:5432" + i, "admin");
        assertThat(limiter.isLocked("10.0.0.1", "admin")).isTrue();
    }
}
