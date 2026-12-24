package com.ofps.security;

import com.ofps.util.ClientIpUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The attack the address rule closes: guess one account's password from one machine, writing a new X-Forwarded-For on every try so
 * that every failure is counted in a fresh (address, username) bucket. Before, the sixth guess was as welcome as the first.
 */
class LoginRateLimiterForgedAddressTest {

    /** A request as the backend sees it through the supplied nginx: nginx appends the address it accepted the connection from. */
    private static MockHttpServletRequest throughNginx(String forgedByTheCaller, String realClient) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr("172.18.0.3");
        r.addHeader("X-Forwarded-For", forgedByTheCaller + ", " + realClient);
        return r;
    }

    @Test
    @DisplayName("five wrong guesses lock the account for that machine even when each guess carries a different forged address")
    void forgedAddressesDoNotEscapeTheLimit() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        String account = "admin@oryfolks.com";

        for (int guess = 1; guess <= 5; guess++) {
            String ip = ClientIpUtil.getClientIp(throughNginx("10.9.8." + guess, "203.0.113.50"));
            assertThat(limiter.isLocked(ip, account)).as("guess %d is still allowed", guess).isFalse();
            limiter.recordFailure(ip, account);
        }

        String sixth = ClientIpUtil.getClientIp(throughNginx("10.9.8.99", "203.0.113.50"));
        assertThat(limiter.isLocked(sixth, account)).isTrue();
    }

    @Test
    @DisplayName("another machine is not locked out by it")
    void otherMachinesAreNotAffected() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        String account = "admin@oryfolks.com";
        for (int guess = 1; guess <= 5; guess++) {
            limiter.recordFailure(ClientIpUtil.getClientIp(throughNginx("1.1.1." + guess, "203.0.113.50")), account);
        }

        String colleague = ClientIpUtil.getClientIp(throughNginx("1.1.1.1", "198.51.100.9"));
        assertThat(limiter.isLocked(colleague, account)).isFalse();
    }
}
