package com.ofps.security;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Runs the REAL migration (V101__login_attempts.sql) and the real {@link LoginAttemptStore} SQL against an
 * in-memory H2 in PostgreSQL mode — a syntax check of the migration and of every statement the store issues
 * — then runs two limiters on the one table, as two server instances do, and a restart.
 *
 * (Never touches a real database: the URL is an in-memory H2 created and destroyed by this test.)
 */
class LoginAttemptStoreTest {

    private static JdbcTemplate jdbc;
    private LoginAttemptStore store;

    @BeforeAll
    static void createSchemaFromTheRealMigration() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:login_attempt_store_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V101__login_attempts.sql"));
        populator.execute(ds);
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM login_attempts");
        store = new LoginAttemptStore(jdbc);
    }

    private long now() { return System.currentTimeMillis(); }

    private int rows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM login_attempts", Integer.class);
    }

    private LoginRateLimiter instance() {
        return new LoginRateLimiter(new LoginAttemptStore(jdbc), Runnable::run);
    }

    @Test
    @DisplayName("the migration is idempotent — running it again (e.g. a re-baseline) changes nothing and does not fail")
    void migrationCanRunTwice() {
        ResourceDatabasePopulator again = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V101__login_attempts.sql"));

        assertThatCode(() -> again.execute(jdbc.getDataSource())).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("countSince counts one key's rows after the lower bound")
    void insertAndCount() {
        long t = now();
        store.insert("a|x", t - 3000);
        store.insert("a|x", t - 1000);
        store.insert("b|y", t - 2000);
        store.insert("a|x", t - 20 * 60_000);          // outside the window

        assertThat(store.countSince("a|x", t - 15 * 60_000)).isEqualTo(2);
        assertThat(store.countSince("b|y", t - 15 * 60_000)).isEqualTo(1);
        assertThat(store.countSince("c|z", t - 15 * 60_000)).isZero();
    }

    @Test
    @DisplayName("deleteKey removes that key's rows only")
    void deleteKeyIsScoped() {
        store.insert("a|x", now());
        store.insert("a|x", now());
        store.insert("b|y", now());

        store.deleteKey("a|x");

        assertThat(store.countSince("a|x", 0)).isZero();
        assertThat(store.countSince("b|y", 0)).isEqualTo(1);
    }

    @Test
    @DisplayName("deleteOlderThan drops only rows at or before the cutoff and reports how many")
    void deleteOlderThanIsAnExactCutoff() {
        long t = now();
        store.insert("a|x", t - 30 * 60_000);
        store.insert("a|x", t - 16 * 60_000);
        store.insert("a|x", t - 60_000);

        int removed = store.deleteOlderThan(t - 15 * 60_000);

        assertThat(removed).isEqualTo(2);
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    @DisplayName("a key longer than the column is skipped quietly instead of failing the write")
    void overlongKeysAreNotPersisted() {
        String tooLong = "k".repeat(LoginAttemptStore.MAX_KEY_LENGTH + 1);

        assertThat(store.insert(tooLong, now())).isNull();
        assertThatCode(() -> store.deleteKey(tooLong)).doesNotThrowAnyException();
        assertThat(rows()).isZero();
    }

    @Test
    @DisplayName("a key of exactly the column width is stored")
    void maxWidthKeyIsStored() {
        String exactly = "k".repeat(LoginAttemptStore.MAX_KEY_LENGTH);

        assertThat(store.insert(exactly, now())).isNotNull();

        assertThat(store.countSince(exactly, 0)).isEqualTo(1);
    }

    @Test
    @DisplayName("an over-long key, which the table cannot hold, still locks on the instance that saw the failures")
    void overlongKeysStillLockInMemory() {
        LoginRateLimiter limiter = instance();
        String longName = "k".repeat(LoginAttemptStore.MAX_KEY_LENGTH + 1);

        for (int i = 0; i < 5; i++) limiter.recordFailure("1.2.3.4", longName);

        assertThat(limiter.isLocked("1.2.3.4", longName)).isTrue();
    }

    @Test
    @DisplayName("insert returns the new row's id, and delete takes back that row only — even among identical ones")
    void deleteTakesBackOneRow() {
        long t = now();
        Long first = store.insert("a|x", t);
        Long second = store.insert("a|x", t);

        store.delete(first);

        assertThat(second).isNotNull().isNotEqualTo(first);
        assertThat(jdbc.queryForList("SELECT id FROM login_attempts", Long.class)).containsExactly(second);
    }

    // ── counted before checked ───────────────────────────────────────────────

    @Test
    @DisplayName("five tries are let through, the sixth is refused, and a refused try is not saved")
    void fiveTriesThenNone() {
        LoginRateLimiter limiter = instance();

        for (int i = 0; i < 5; i++) assertThat(limiter.tryAttempt("1.2.3.4", "admin")).as("try " + (i + 1)).isPresent();

        assertThat(limiter.tryAttempt("1.2.3.4", "admin")).isEmpty();
        assertThat(rows()).isEqualTo(5);
    }

    @Test
    @DisplayName("a try handed back can be used again, on either instance")
    void aReleasedTryIsFree() {
        LoginRateLimiter first = instance();
        LoginRateLimiter second = instance();
        for (int i = 0; i < 4; i++) first.tryAttempt("1.2.3.4", "admin").orElseThrow();

        first.release(first.tryAttempt("1.2.3.4", "admin").orElseThrow());

        assertThat(rows()).isEqualTo(4);
        assertThat(first.isLocked("1.2.3.4", "admin")).isFalse();
        assertThat(second.tryAttempt("1.2.3.4", "admin")).isPresent();
        assertThat(first.tryAttempt("1.2.3.4", "admin")).isEmpty();
    }

    @Test
    @DisplayName("TWO INSTANCES, 100 tries at once: no more than five are let through, and only those stay saved")
    void triesSentAtOnceAreCapped() throws Exception {
        LoginRateLimiter first = instance();
        LoginRateLimiter second = instance();

        for (int round = 0; round < 5; round++) {
            String user = "burst" + round;
            ExecutorService pool = Executors.newFixedThreadPool(20);
            int passed = 0;
            try {
                CountDownLatch go = new CountDownLatch(1);
                List<Future<Boolean>> tries = new ArrayList<>();
                for (int i = 0; i < 100; i++) {
                    LoginRateLimiter taking = i % 2 == 0 ? first : second;
                    tries.add(pool.submit(() -> {
                        go.await();
                        return taking.tryAttempt("1.2.3.4", user).isPresent();
                    }));
                }
                go.countDown();
                for (Future<Boolean> one : tries) {
                    if (one.get(60, TimeUnit.SECONDS)) passed++;
                }
            } finally {
                pool.shutdownNow();
            }

            assertThat(passed).as("let through, round " + round).isLessThanOrEqualTo(5);
            assertThat(store.countSince("1.2.3.4|" + user, 0)).as("saved, round " + round).isEqualTo(passed);
            // Whatever the burst left unused is still there for the person to use afterwards.
            for (int i = passed; i < 5; i++) assertThat(second.tryAttempt("1.2.3.4", user)).isPresent();
            assertThat(first.tryAttempt("1.2.3.4", user)).isEmpty();
        }
    }

    // ── API-BUG-01: several instances, one count ─────────────────────────────

    @Test
    @DisplayName("TWO INSTANCES: failures taken in turn lock after the 5th, not after 5 on each")
    void twoInstancesShareOneCount() {
        LoginRateLimiter first = instance();
        LoginRateLimiter second = instance();

        for (int attempt = 1; attempt <= 5; attempt++) {
            LoginRateLimiter taking = attempt % 2 == 1 ? first : second;
            assertThat(taking.isLocked("1.2.3.4", "admin@oryfolks.com")).as("attempt " + attempt).isFalse();
            taking.recordFailure("1.2.3.4", "admin@oryfolks.com");
        }

        assertThat(first.isLocked("1.2.3.4", "admin@oryfolks.com")).as("6th attempt, first instance").isTrue();
        assertThat(second.isLocked("1.2.3.4", "admin@oryfolks.com")).as("6th attempt, second instance").isTrue();
        assertThat(second.isLocked("1.2.3.4", "hr@oryfolks.com")).as("others are unaffected").isFalse();
    }

    @Test
    @DisplayName("TWO INSTANCES: a success on one clears the count for both (e.g. asking for a new reset code)")
    void aSuccessOnOneInstanceClearsBoth() {
        LoginRateLimiter first = instance();
        LoginRateLimiter second = instance();
        for (int i = 0; i < 5; i++) first.recordFailure("1.2.3.4", "reset:asha@oryfolks.com");

        second.recordSuccess("1.2.3.4", "reset:asha@oryfolks.com");

        assertThat(first.isLocked("1.2.3.4", "reset:asha@oryfolks.com")).isFalse();
        assertThat(second.isLocked("1.2.3.4", "reset:asha@oryfolks.com")).isFalse();
        assertThat(rows()).isZero();
    }

    // ── a restart ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("RESTART: five failed logins, then a brand-new limiter is still locked out")
    void lockoutSurvivesARestartEndToEnd() {
        LoginRateLimiter beforeRestart = instance();
        for (int i = 0; i < 5; i++) beforeRestart.recordFailure("1.2.3.4", "admin@oryfolks.com");

        assertThat(instance().isLocked("1.2.3.4", "admin@oryfolks.com")).isTrue();
    }

    @Test
    @DisplayName("RESTART: failures older than the window no longer count")
    void staleFailuresDoNotCount() {
        long old = now() - TimeUnit.MINUTES.toMillis(20);
        for (int i = 0; i < 5; i++) store.insert("1.2.3.4|admin", old + i);

        assertThat(instance().isLocked("1.2.3.4", "admin")).isFalse();
    }
}
