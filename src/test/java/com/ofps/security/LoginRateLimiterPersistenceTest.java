package com.ofps.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * How the limiter uses the shared {@code login_attempts} table: it is where the count lives (so several
 * instances agree, API-BUG-01), and a problem with it never fails a sign-in. These tests use a mocked
 * store; LoginAttemptStoreTest runs the real SQL against H2.
 */
class LoginRateLimiterPersistenceTest {

    private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);

    private LoginAttemptStore store;
    private LoginRateLimiter limiter;

    @BeforeEach
    void setUp() {
        store = mock(LoginAttemptStore.class);
        when(store.insert(anyString(), anyLong())).thenReturn(1L);
        limiter = new LoginRateLimiter(store, Runnable::run);     // cleanup runs on the calling thread
    }

    // ── writing ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("every failure is in the table before recordFailure returns, under the limiter's own key")
    void failureIsSavedBeforeTheAnswer() {
        LoginRateLimiter queuedCleanup = new LoginRateLimiter(store, r -> { /* never runs anything handed to it */ });
        long before = System.currentTimeMillis();

        queuedCleanup.recordFailure("1.2.3.4", "Admin@OryFolks.com");

        verify(store).insert(eq("1.2.3.4|admin@oryfolks.com"),
                longThat(ms -> ms >= before && ms <= System.currentTimeMillis()));
    }

    @Test
    @DisplayName("a success deletes the key's rows even when this instance saw no failure: another one may have")
    void successAlwaysClearsTheTable() {
        limiter.recordSuccess("1.2.3.4", "admin");

        verify(store).deleteKey("1.2.3.4|admin");
    }

    @Test
    @DisplayName("expired rows are purged from the table every 100 failures, off the request thread")
    void expiredRowsArePurgedPeriodically() {
        List<Runnable> queued = new ArrayList<>();
        LoginRateLimiter async = new LoginRateLimiter(store, queued::add);
        for (int i = 0; i < 99; i++) async.recordFailure("1.2.3.4", "user" + i);
        assertThat(queued).isEmpty();

        async.recordFailure("1.2.3.4", "user99");

        verify(store, never()).deleteOlderThan(anyLong());       // handed off, not run on the request thread
        assertThat(queued).hasSize(1);
        queued.get(0).run();
        verify(store, times(1)).deleteOlderThan(anyLong());
    }

    // ── reading ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("the lock is decided by the table's count, asked for the 15-minute window only")
    void theTableDecides() {
        long before = System.currentTimeMillis();
        when(store.countSince(eq("1.2.3.4|admin"), anyLong())).thenReturn(5);

        assertThat(limiter.isLocked("1.2.3.4", "Admin")).as("no failure seen by this instance").isTrue();

        verify(store).countSince(eq("1.2.3.4|admin"),
                longThat(since -> since >= before - 15 * MINUTE - 5_000 && since <= System.currentTimeMillis() - 15 * MINUTE));
    }

    @Test
    @DisplayName("a success on another instance clears the lock here too: this instance's saved failures are not added")
    void savedFailuresAreNotCountedTwice() {
        for (int i = 0; i < 5; i++) limiter.recordFailure("1.2.3.4", "admin");
        when(store.countSince(anyString(), anyLong())).thenReturn(0);      // cleared elsewhere

        assertThat(limiter.isLocked("1.2.3.4", "admin")).isFalse();
    }

    @Test
    @DisplayName("a failure that could not be saved is added to the table's count")
    void unsavedFailuresAreAdded() {
        doThrow(new RuntimeException("connection refused")).when(store).insert(anyString(), anyLong());
        when(store.countSince(anyString(), anyLong())).thenReturn(3);

        limiter.recordFailure("1.2.3.4", "admin");
        assertThat(limiter.isLocked("1.2.3.4", "admin")).isFalse();
        limiter.recordFailure("1.2.3.4", "admin");

        assertThat(limiter.isLocked("1.2.3.4", "admin")).isTrue();
    }

    // ── a database problem never affects sign-in ─────────────────────────────

    @Test
    @DisplayName("if the table cannot be written, the limiter still counts and locks from memory")
    void aFailingStoreDoesNotBreakTheLimiter() {
        doThrow(new RuntimeException("connection refused")).when(store).insert(anyString(), anyLong());
        doThrow(new RuntimeException("connection refused")).when(store).deleteKey(anyString());

        assertThatCode(() -> {
            for (int i = 0; i < 5; i++) limiter.recordFailure("1.2.3.4", "admin");
        }).doesNotThrowAnyException();
        assertThat(limiter.isLocked("1.2.3.4", "admin")).isTrue();
        assertThatCode(() -> limiter.recordSuccess("1.2.3.4", "admin")).doesNotThrowAnyException();
        assertThat(limiter.isLocked("1.2.3.4", "admin")).isFalse();
    }

    @Test
    @DisplayName("if the table cannot be read (migration not applied), this instance's own failures still lock")
    void unreadableTableFallsBackToMemory() {
        when(store.countSince(anyString(), anyLong()))
                .thenThrow(new RuntimeException("relation \"login_attempts\" does not exist"));

        for (int i = 0; i < 4; i++) limiter.recordFailure("1.2.3.4", "admin");
        assertThat(limiter.isLocked("1.2.3.4", "admin")).isFalse();
        limiter.recordFailure("1.2.3.4", "admin");

        assertThat(limiter.isLocked("1.2.3.4", "admin")).isTrue();
    }

    @Test
    @DisplayName("with the table gone entirely, tryAttempt still lets only five through")
    void tryAttemptStillCapsWithoutTheTable() {
        doThrow(new RuntimeException("connection refused")).when(store).insert(anyString(), anyLong());
        when(store.countSince(anyString(), anyLong())).thenThrow(new RuntimeException("connection refused"));

        for (int i = 0; i < 5; i++) assertThat(limiter.tryAttempt("1.2.3.4", "admin")).isPresent();

        assertThat(limiter.tryAttempt("1.2.3.4", "admin")).isEmpty();
    }

    @Test
    @DisplayName("a try handed back is taken out of the table by its own row")
    void releaseDeletesThatRow() {
        when(store.insert(anyString(), anyLong())).thenReturn(41L);
        LoginRateLimiter.Attempt attempt = limiter.tryAttempt("1.2.3.4", "admin").orElseThrow();

        limiter.release(attempt);

        verify(store).delete(41L);
        verify(store, never()).deleteKey(anyString());
    }

    @Test
    @DisplayName("if the row cannot be taken back, nothing fails: it simply stays counted")
    void aFailingReleaseIsHarmless() {
        doThrow(new RuntimeException("connection refused")).when(store).delete(anyLong());
        LoginRateLimiter.Attempt attempt = limiter.tryAttempt("1.2.3.4", "admin").orElseThrow();

        assertThatCode(() -> limiter.release(attempt)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("while the key is locked, a refused try writes nothing")
    void aLockedKeyIsNotWrittenTo() {
        when(store.countSince(anyString(), anyLong())).thenReturn(5);

        assertThat(limiter.tryAttempt("1.2.3.4", "admin")).isEmpty();

        verify(store, never()).insert(anyString(), anyLong());
    }

    @Test
    @DisplayName("a rejected cleanup is harmless")
    void aRejectingExecutorIsHarmless() {
        LoginRateLimiter rejecting = new LoginRateLimiter(store,
                r -> { throw new java.util.concurrent.RejectedExecutionException("full"); });

        assertThatCode(() -> {
            for (int i = 0; i < 100; i++) rejecting.recordFailure("1.2.3.4", "user" + i);
        }).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("with no store at all it is a plain in-memory limiter")
    void noStoreMeansInMemoryOnly() {
        LoginRateLimiter plain = new LoginRateLimiter();

        for (int i = 0; i < 5; i++) plain.recordFailure("1.2.3.4", "admin");

        assertThat(plain.isLocked("1.2.3.4", "admin")).isTrue();
        plain.recordSuccess("1.2.3.4", "admin");
        assertThat(plain.isLocked("1.2.3.4", "admin")).isFalse();
    }
}
