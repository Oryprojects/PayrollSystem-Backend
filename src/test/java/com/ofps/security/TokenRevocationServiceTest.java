package com.ofps.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The server-side revocation list behind logout and password reset. Time is injected so
 * the expiry / purge behaviour is tested without sleeping.
 */
class TokenRevocationServiceTest {

    // A round number of seconds, so "same second" cases are easy to build.
    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private final TokenRevocationService svc = new TokenRevocationService(now::get);

    private Date at(long offsetMs) { return new Date(now.get() + offsetMs); }

    // ── single-token revocation (logout) ─────────────────────────────────────

    @Test
    @DisplayName("a revoked token is refused, other tokens are not")
    void revokedTokenIsRefused() {
        svc.revokeToken("jti-1", at(TimeUnit.MINUTES.toMillis(20)));

        assertThat(svc.isRevoked("jti-1", "alice", at(-60_000))).isTrue();
        assertThat(svc.isRevoked("jti-2", "alice", at(-60_000))).isFalse();
    }

    @Test
    @DisplayName("revocation lasts only as long as the token could have lived")
    void revocationLapsesWithTheToken() {
        svc.revokeToken("jti-1", at(TimeUnit.MINUTES.toMillis(20)));

        now.addAndGet(TimeUnit.MINUTES.toMillis(21));   // the token itself is dead by now

        assertThat(svc.isRevoked("jti-1", "alice", at(-TimeUnit.MINUTES.toMillis(30)))).isFalse();
    }

    @Test
    @DisplayName("a token that has already expired is not remembered")
    void alreadyExpiredTokenIsIgnored() {
        svc.revokeToken("jti-old", at(-1));
        assertThat(svc.isRevoked("jti-old", "alice", at(-60_000))).isFalse();
    }

    @Test
    @DisplayName("a token with no id (issued before ids existed) cannot be singled out, and nothing breaks")
    void tokenWithoutIdIsIgnored() {
        svc.revokeToken(null, at(60_000));
        svc.revokeToken("  ", at(60_000));
        assertThat(svc.isRevoked(null, "alice", at(-60_000))).isFalse();
    }

    // ── revoke everything for a user (password reset) ────────────────────────

    @Test
    @DisplayName("a reset revokes tokens issued before it")
    void resetRevokesEarlierTokens() {
        svc.revokeAllForUser("alice");

        assertThat(svc.isRevoked("any", "alice", at(-10_000))).isTrue();
        assertThat(svc.isRevoked(null, "alice", at(-3_600_000))).isTrue();
    }

    @Test
    @DisplayName("a token issued after the reset is fine — the user can sign in right away")
    void tokenIssuedAfterTheResetIsAccepted() {
        svc.revokeAllForUser("alice");
        now.addAndGet(2_000);

        assertThat(svc.isRevoked("any", "alice", at(0))).isFalse();
        assertThat(svc.isRevoked("any", "alice", at(500))).isFalse();
    }

    @Test
    @DisplayName("a token issued in the same second as the reset is not revoked (iat has 1 s resolution)")
    void sameSecondTokenIsAccepted() {
        now.addAndGet(500);                                   // reset happens 500 ms into a second
        svc.revokeAllForUser("alice");

        // iat is truncated to the second, i.e. 500 ms BEFORE the reset — it must still be accepted,
        // otherwise a login immediately after a reset would be refused.
        Date issuedThatSecond = new Date((now.get() / 1000) * 1000);
        assertThat(svc.isRevoked("any", "alice", issuedThatSecond)).isFalse();
    }

    @Test
    @DisplayName("a reset affects only that user, and the username match ignores case and padding")
    void resetIsPerUserAndCaseInsensitive() {
        svc.revokeAllForUser("  Alice ");

        assertThat(svc.isRevoked("any", "alice", at(-10_000))).isTrue();
        assertThat(svc.isRevoked("any", "ALICE", at(-10_000))).isTrue();
        assertThat(svc.isRevoked("any", "bob", at(-10_000))).isFalse();
    }

    @Test
    @DisplayName("blank usernames and missing issue times never revoke anything")
    void degenerateInputsAreHarmless() {
        svc.revokeAllForUser(null);
        svc.revokeAllForUser(" ");
        svc.revokeAllForUser("alice");

        assertThat(svc.isRevoked("any", null, at(-10_000))).isFalse();
        assertThat(svc.isRevoked("any", "alice", null)).isFalse();
    }

    @Test
    @DisplayName("a reset is not forgotten after a while: with expiry off a token from before it lives a year")
    void cutoffsAreKept() {
        svc.revokeAllForUser("alice");
        Date tokenFromBeforeTheReset = at(-60_000);
        assertThat(svc.isRevoked("any", "alice", tokenFromBeforeTheReset)).isTrue();

        now.addAndGet(TimeUnit.HOURS.toMillis(3));       // the cut-off used to be dropped after two hours
        svc.revokeToken("trigger-purge", at(60_000));      // any write triggers the purge of dead tokens

        assertThat(svc.isRevoked("any", "alice", tokenFromBeforeTheReset)).isTrue();
    }
}
