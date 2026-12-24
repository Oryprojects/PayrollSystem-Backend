package com.ofps.security;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The master switch SESSION_EXPIRY_ENABLED. ON = the 30-minute idle window; OFF = a session lasts until the
 * person signs out (a token valid for a year). Switching it back ON must also retire tokens minted while it
 * was OFF, otherwise the policy would change nothing for people who are already signed in.
 */
class SessionExpirySwitchTest {

    private static final String SECRET = "unit-test-secret-that-is-comfortably-longer-than-32-bytes";
    private static final long THIRTY_MIN = 1_800_000L;

    private static JwtTokenProvider provider(boolean expiryEnabled) {
        JwtTokenProvider p = new JwtTokenProvider();
        ReflectionTestUtils.setField(p, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(p, "jwtExpirationInMs", THIRTY_MIN);
        ReflectionTestUtils.setField(p, "sessionExpiryEnabled", expiryEnabled);
        p.init();
        return p;
    }

    private static AuthCookieFactory cookies(boolean expiryEnabled) {
        AuthCookieFactory f = new AuthCookieFactory();
        ReflectionTestUtils.setField(f, "jwtExpirationMs", THIRTY_MIN);
        ReflectionTestUtils.setField(f, "sessionExpiryEnabled", expiryEnabled);
        return f;
    }

    private static long lifetimeMs(Claims c) {
        return c.getExpiration().getTime() - c.getIssuedAt().getTime();
    }

    @Test
    @DisplayName("on: a token lasts the 30-minute idle window")
    void onTokenLastsThirtyMinutes() {
        JwtTokenProvider p = provider(true);
        Claims c = p.parseClaimsOrNull(p.generateToken("alice", "employee", "a@x.com", 1L));
        assertThat(lifetimeMs(c)).isBetween(THIRTY_MIN - 1000, THIRTY_MIN + 1000);
    }

    @Test
    @DisplayName("off: a token lasts a year, and is accepted")
    void offTokenLastsAYear() {
        JwtTokenProvider p = provider(false);
        Claims c = p.parseClaimsOrNull(p.generateToken("alice", "employee", "a@x.com", 1L));
        assertThat(c).isNotNull();
        assertThat(lifetimeMs(c)).isBetween(JwtTokenProvider.NO_EXPIRY_LIFETIME_MS - 1000,
                JwtTokenProvider.NO_EXPIRY_LIFETIME_MS + 1000);
    }

    @Test
    @DisplayName("off: the session cookie lasts a year too, so the browser does not drop it")
    void offCookieLastsAYear() {
        long seconds = JwtTokenProvider.NO_EXPIRY_LIFETIME_MS / 1000;
        assertThat(cookies(false).accessTokenCookie("a.b.c")).contains("Max-Age=" + seconds + ";");
    }

    @Test
    @DisplayName("on: the session cookie keeps the 30-minute lifetime")
    void onCookieKeepsThirtyMinutes() {
        assertThat(cookies(true).accessTokenCookie("a.b.c")).contains("Max-Age=1800;");
    }

    @Test
    @DisplayName("switched back on: a year-long token minted while off is refused")
    void longTokenIsRefusedOnceExpiryIsBackOn() {
        String longToken = provider(false).generateToken("alice", "employee", "a@x.com", 1L);

        assertThat(provider(false).parseClaimsOrNull(longToken)).isNotNull();   // fine while off
        assertThat(provider(true).parseClaimsOrNull(longToken)).isNull();       // retired when expiry returns
    }

    @Test
    @DisplayName("switched back on: a normal 30-minute token is still accepted")
    void shortTokenSurvivesTheSwitchBackOn() {
        String shortToken = provider(true).generateToken("alice", "employee", "a@x.com", 1L);
        assertThat(provider(true).parseClaimsOrNull(shortToken)).isNotNull();
    }
}
