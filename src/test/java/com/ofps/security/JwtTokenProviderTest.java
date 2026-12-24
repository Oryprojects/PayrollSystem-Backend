package com.ofps.security;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/** Every token carries a unique id (so logout can revoke exactly it), and parsing never throws. */
class JwtTokenProviderTest {

    private JwtTokenProvider provider;

    private JwtTokenProvider newProvider(String secret, long expirationMs) {
        JwtTokenProvider p = new JwtTokenProvider();
        ReflectionTestUtils.setField(p, "jwtSecret", secret);
        ReflectionTestUtils.setField(p, "jwtExpirationInMs", expirationMs);
        p.init();
        return p;
    }

    @BeforeEach
    void setUp() {
        provider = newProvider("unit-test-secret-that-is-comfortably-longer-than-32-bytes", 1_800_000L);
    }

    @Test
    void everyTokenHasItsOwnId() {
        Claims a = provider.parseClaimsOrNull(provider.generateToken("alice", "employee", "a@x.com", 1L));
        Claims b = provider.parseClaimsOrNull(provider.generateToken("alice", "employee", "a@x.com", 1L));

        assertThat(a.getId()).isNotBlank();
        assertThat(b.getId()).isNotBlank();
        assertThat(a.getId()).isNotEqualTo(b.getId());
    }

    @Test
    void claimsCarryTheIdentityAndTheTimes() {
        Claims c = provider.parseClaimsOrNull(provider.generateToken("alice", "hr", "alice@x.com", 7L));

        assertThat(c.getSubject()).isEqualTo("alice");
        assertThat(c.get("role", String.class)).isEqualTo("hr");
        assertThat(c.get("email", String.class)).isEqualTo("alice@x.com");
        assertThat(c.getIssuedAt()).isNotNull();
        assertThat(c.getExpiration()).isAfter(c.getIssuedAt());
    }

    @Test
    void garbageBlankAndNullYieldNullNotAnException() {
        assertThat(provider.parseClaimsOrNull("not-a-jwt")).isNull();
        assertThat(provider.parseClaimsOrNull("a.b.c")).isNull();
        assertThat(provider.parseClaimsOrNull("")).isNull();
        assertThat(provider.parseClaimsOrNull("   ")).isNull();
        assertThat(provider.parseClaimsOrNull(null)).isNull();
    }

    @Test
    void aTamperedTokenIsRejected() {
        String token = provider.generateToken("alice", "employee", "a@x.com", 1L);
        String tampered = token.substring(0, token.length() - 4) + (token.endsWith("AAAA") ? "BBBB" : "AAAA");

        assertThat(provider.parseClaimsOrNull(tampered)).isNull();
    }

    @Test
    void aTokenSignedWithAnotherSecretIsRejected() {
        JwtTokenProvider other = newProvider("a-completely-different-secret-also-longer-than-32-bytes", 1_800_000L);

        assertThat(provider.parseClaimsOrNull(other.generateToken("alice", "admin", "a@x.com", 1L))).isNull();
    }

    @Test
    void anExpiredTokenIsRejected() {
        JwtTokenProvider shortLived = newProvider("unit-test-secret-that-is-comfortably-longer-than-32-bytes", -1_000L);

        assertThat(shortLived.parseClaimsOrNull(shortLived.generateToken("alice", "employee", "a@x.com", 1L))).isNull();
    }

    @Test
    void existingValidationStillWorks() {
        String token = provider.generateToken("alice", "employee", "a@x.com", 1L);

        assertThat(provider.validateToken(token)).isTrue();
        assertThat(provider.getUsernameFromJWT(token)).isEqualTo("alice");
        assertThat(provider.validateToken("nope")).isFalse();
    }
}
