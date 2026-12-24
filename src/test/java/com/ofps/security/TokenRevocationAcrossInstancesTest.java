package com.ofps.security;

import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.service.AuthService;
import com.ofps.service.EmailService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Logout and password reset on a server running two instances (and across a restart). Runs the REAL migration
 * (V113__session_revocations.sql) and the real {@link TokenRevocationStore} SQL against an in-memory H2 in
 * PostgreSQL mode, with several services on the one database, as the instances are. Time is injected.
 *
 * (Never touches a real database: the URL is an in-memory H2 created and destroyed by this test.)
 */
class TokenRevocationAcrossInstancesTest {

    private static final long CHECK_EVERY = 5_000;
    private static final long YEAR = JwtTokenProvider.NO_EXPIRY_LIFETIME_MS;

    private static JdbcTemplate jdbc;

    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);

    @BeforeAll
    static void createSchemaFromTheRealMigration() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:token_revocation_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V113__session_revocations.sql")).execute(ds);
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM revoked_tokens");
        jdbc.update("DELETE FROM session_cutoffs");
    }

    /** A server instance: its own memory, the shared tables. Also what a restarted server looks like. */
    private TokenRevocationService instance() {
        return new TokenRevocationService(now::get, new TokenRevocationStore(jdbc), CHECK_EVERY);
    }

    private Date at(long offsetMs) { return new Date(now.get() + offsetMs); }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    @Test
    @DisplayName("the migration is idempotent — running it again changes nothing and does not fail")
    void migrationCanRunTwice() {
        ResourceDatabasePopulator again = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V113__session_revocations.sql"));

        assertThatCode(() -> again.execute(jdbc.getDataSource())).doesNotThrowAnyException();
    }

    // ── changing your own password ───────────────────────────────────────────

    /** The real password-change service, on one instance, for an account whose current password is "Old!Pass123". */
    private AuthService passwordServiceOn(TokenRevocationService sessions) {
        User account = new User();
        account.setUsername("Alice");
        account.setEmail("alice@oryfolks.com");
        account.setPassword("old-hash");
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsernameIgnoreCase("Alice")).thenReturn(Optional.of(account));
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.matches("Old!Pass123", "old-hash")).thenReturn(true);
        when(encoder.encode(anyString())).thenReturn("new-hash");
        AuthService service = new AuthService();
        ReflectionTestUtils.setField(service, "userRepository", users);
        ReflectionTestUtils.setField(service, "passwordEncoder", encoder);
        ReflectionTestUtils.setField(service, "emailService", mock(EmailService.class));
        ReflectionTestUtils.setField(service, "tokenRevocationService", sessions);
        return service;
    }

    @Test
    @DisplayName("TWO INSTANCES: changing your password ends that account's other sign-ins on both; the token issued with the change works")
    void changingYourOwnPasswordEndsTheOtherSignIns() {
        TokenRevocationService first = instance();
        TokenRevocationService second = instance();
        Date anotherDevice = at(-3_600_000);
        assertThat(second.isRevoked("phone", "Alice", anotherDevice)).as("signed in until the change").isFalse();

        passwordServiceOn(first).changePasswordForPrincipal("Alice", "Old!Pass123", "N3w!Passw0rd");
        Date issuedWithTheChange = new Date(now.get() / 1000 * 1000);   // iat has one-second resolution

        assertThat(first.isRevoked("phone", "Alice", anotherDevice)).isTrue();
        assertThat(second.isRevoked("phone", "Alice", anotherDevice, true)).isTrue();
        assertThat(second.isRevoked("kept", "Alice", issuedWithTheChange, true)).isFalse();
        assertThat(second.isRevoked("other", "bob", anotherDevice, true)).as("nobody else").isFalse();
    }

    @Test
    @DisplayName("a refused password change ends nothing")
    void aRefusedPasswordChangeEndsNothing() {
        TokenRevocationService first = instance();

        assertThatThrownBy(() -> passwordServiceOn(first).changePasswordForPrincipal("Alice", "wrong", "N3w!Passw0rd"))
                .hasMessageContaining("Current password is incorrect");

        assertThat(instance().isRevoked("phone", "Alice", at(-3_600_000), true)).isFalse();
        assertThat(rows("session_cutoffs")).isZero();
    }

    // ── logout ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("TWO INSTANCES: a token logged out on one is refused by the other; other tokens are not")
    void logoutReachesTheOtherInstance() {
        TokenRevocationService first = instance();
        TokenRevocationService second = instance();
        Date issued = at(-60_000);

        first.revokeToken("jti-1", at(YEAR));

        assertThat(second.isRevoked("jti-1", "alice", issued)).isTrue();
        assertThat(second.isRevoked("jti-2", "alice", issued)).as("the same person's other sign-in").isFalse();
    }

    @Test
    @DisplayName("the same token saved twice (cookie and Bearer header) is one row and no error")
    void sameTokenTwice() {
        TokenRevocationService first = instance();

        first.revokeToken("jti-1", at(YEAR));
        assertThatCode(() -> first.revokeToken("jti-1", at(YEAR))).doesNotThrowAnyException();

        assertThat(rows("revoked_tokens")).isEqualTo(1);
    }

    @Test
    @DisplayName("RESTART: a brand-new instance still refuses a logged-out token, months later")
    void logoutSurvivesARestart() {
        instance().revokeToken("jti-1", at(YEAR));
        Date issued = at(0);
        now.addAndGet(TimeUnit.DAYS.toMillis(200));

        assertThat(instance().isRevoked("jti-1", "alice", issued)).isTrue();
    }

    // ── password reset ───────────────────────────────────────────────────────

    @Test
    @DisplayName("TWO INSTANCES: a reset on one ends the person's earlier sign-ins on the other, not later ones")
    void resetReachesTheOtherInstance() {
        TokenRevocationService first = instance();
        TokenRevocationService second = instance();
        Date before = at(-60_000);

        first.revokeAllForUser(" Alice ");
        now.addAndGet(2_000);

        assertThat(second.isRevoked("jti-old", "alice", before)).isTrue();
        assertThat(second.isRevoked("jti-new", "alice", at(0))).as("signed in after the reset").isFalse();
        assertThat(second.isRevoked("jti-bob", "bob", before)).isFalse();
    }

    @Test
    @DisplayName("a reset still holds after two hours, after a restart, and for as long as an old token could live")
    void resetIsNotForgotten() {
        TokenRevocationService first = instance();
        Date before = at(-60_000);
        first.revokeAllForUser("alice");

        now.addAndGet(TimeUnit.HOURS.toMillis(3));
        first.revokeToken("something-else", at(60_000));   // any write used to purge the cut-off
        assertThat(first.isRevoked("jti-old", "alice", before)).as("same instance, 3 hours on").isTrue();

        now.addAndGet(YEAR - TimeUnit.DAYS.toMillis(1));
        first.purgeExpiredTokens();
        assertThat(instance().isRevoked("jti-old", "alice", before)).as("restarted, a year on").isTrue();
    }

    @Test
    @DisplayName("a second reset moves the cut-off forward; an earlier time never moves it back")
    void cutoffOnlyMovesForward() {
        TokenRevocationStore store = new TokenRevocationStore(jdbc);

        store.saveCutoff("alice", 5_000);
        store.saveCutoff("alice", 9_000);
        store.saveCutoff("alice", 7_000);

        assertThat(store.find(null, "alice").cutoffMs()).isEqualTo(9_000L);
        assertThat(rows("session_cutoffs")).isEqualTo(1);
    }

    // ── how fresh the answer is ──────────────────────────────────────────────

    @Test
    @DisplayName("a read may rely on a look taken a moment ago, and no longer than the window")
    void readsCatchUpWithinTheWindow() {
        TokenRevocationService first = instance();
        TokenRevocationService second = instance();
        Date issued = at(-60_000);
        assertThat(second.isRevoked("jti-1", "alice", issued)).isFalse();   // the second instance has just looked

        first.revokeToken("jti-1", at(YEAR));
        now.addAndGet(CHECK_EVERY - 1);
        assertThat(second.isRevoked("jti-1", "alice", issued)).as("inside the window").isFalse();

        now.addAndGet(1);
        assertThat(second.isRevoked("jti-1", "alice", issued)).as("window over").isTrue();
    }

    @Test
    @DisplayName("a request that changes something asks the database now, so it is refused at once")
    void writesDoNotRelyOnAnEarlierLook() {
        TokenRevocationService first = instance();
        TokenRevocationService second = instance();
        Date issued = at(-60_000);
        assertThat(second.isRevoked("jti-1", "alice", issued)).isFalse();

        first.revokeToken("jti-1", at(YEAR));

        assertThat(second.isRevoked("jti-1", "alice", issued, true)).isTrue();
        assertThat(second.isRevoked("jti-1", "alice", issued)).as("and reads on it know from then on").isTrue();
    }

    @Test
    @DisplayName("reads inside the window do not go to the database again")
    void readsShareOneLook() {
        TokenRevocationStore store = mock(TokenRevocationStore.class);
        when(store.find(anyString(), anyString())).thenReturn(new TokenRevocationStore.Ended(null, null));
        TokenRevocationService service = new TokenRevocationService(now::get, store, CHECK_EVERY);

        for (int i = 0; i < 10; i++) service.isRevoked("jti-1", "alice", at(-60_000));
        verify(store, times(1)).find("jti-1", "alice");

        service.isRevoked("jti-1", "alice", at(-60_000), true);
        now.addAndGet(CHECK_EVERY);
        service.isRevoked("jti-1", "alice", at(-60_000));
        verify(store, times(3)).find("jti-1", "alice");
    }

    // ── trouble with the table ───────────────────────────────────────────────

    @Test
    @DisplayName("if the table cannot be used nothing fails: the instance goes by what it knows itself")
    void databaseTroubleDoesNotSignPeopleOut() {
        TokenRevocationStore broken = mock(TokenRevocationStore.class);
        when(broken.find(any(), any())).thenThrow(new RuntimeException("relation \"revoked_tokens\" does not exist"));
        doThrow(new RuntimeException("down")).when(broken).saveRevokedToken(anyString(), anyLong());
        doThrow(new RuntimeException("down")).when(broken).saveCutoff(anyString(), anyLong());
        when(broken.deleteExpiredTokens(anyLong())).thenThrow(new RuntimeException("down"));
        TokenRevocationService service = new TokenRevocationService(now::get, broken, CHECK_EVERY);

        assertThat(service.isRevoked("jti-1", "alice", at(-60_000))).isFalse();
        assertThatCode(() -> {
            service.revokeToken("jti-1", at(YEAR));
            service.revokeAllForUser("bob");
            service.purgeExpiredTokens();
        }).doesNotThrowAnyException();
        assertThat(service.isRevoked("jti-1", "alice", at(-60_000), true)).isTrue();
        assertThat(service.isRevoked("jti-x", "bob", at(-60_000), true)).isTrue();
    }

    // ── housekeeping ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("the nightly purge drops expired tokens only")
    void purgeDropsExpiredTokensOnly() {
        TokenRevocationService service = instance();
        service.revokeToken("short", at(60_000));
        service.revokeToken("long", at(YEAR));
        service.revokeAllForUser("alice");

        now.addAndGet(61_000);
        service.purgeExpiredTokens();

        assertThat(rows("revoked_tokens")).isEqualTo(1);
        assertThat(rows("session_cutoffs")).isEqualTo(1);
        assertThat(instance().isRevoked("long", "carol", at(-120_000))).isTrue();
    }
}
