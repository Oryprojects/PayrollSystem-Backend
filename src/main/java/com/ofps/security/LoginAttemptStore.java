package com.ofps.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;

/**
 * The attempt counters of {@link LoginRateLimiter} (table {@code login_attempts},
 * migration V101): shared by every running instance, and still there after a restart.
 *
 * <p>Plain JDBC rather than a JPA entity on purpose: it is bookkeeping, not domain data, and a
 * mapped entity would make a mismatch between the class and the table a startup failure. If the
 * table is missing or the database is down the limiter keeps working from its own memory.
 *
 * <p>Each method runs in a short transaction of its own, committed before it returns: another
 * instance has to see an attempt as soon as it is saved.
 *
 * <p>The transaction also keeps a web request to <b>one</b> database connection. A request already
 * holds one for JPA (open-in-view), and JDBC outside a transaction took a second from the same
 * small pool. A burst of sign-ins then left every connection held by a request waiting for another,
 * for 15 seconds, after which each instance fell back to counting in its own memory. Inside a
 * transaction, JDBC uses the connection the request already has.
 */
@Component
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class LoginAttemptStore {

    /** Mirrors the column width in V101; a longer key is simply not persisted. */
    static final int MAX_KEY_LENGTH = 512;

    private final JdbcTemplate jdbc;

    public LoginAttemptStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Saves one attempt and returns its row id. Null when it cannot be stored (the key is longer than the column). */
    public Long insert(String key, long attemptedAtMs) {
        if (tooLong(key)) return null;
        KeyHolder generated = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO login_attempts (attempt_key, attempted_at_ms) VALUES (?, ?)", new String[] { "id" });
            statement.setString(1, key);
            statement.setLong(2, attemptedAtMs);
            return statement;
        }, generated);
        Number id = generated.getKey();
        return id == null ? null : id.longValue();
    }

    /** How many attempts are saved for this key after {@code sinceMs}, whichever instance saw them. */
    public int countSince(String key, long sinceMs) {
        if (tooLong(key)) return 0;
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM login_attempts WHERE attempt_key = ? AND attempted_at_ms > ?",
                Integer.class, key, sinceMs);
        return count == null ? 0 : count;
    }

    /** Takes back one saved attempt. */
    public void delete(long rowId) {
        jdbc.update("DELETE FROM login_attempts WHERE id = ?", rowId);
    }

    /** Forget every recorded attempt for one key (a successful sign-in clears the counter). */
    public void deleteKey(String key) {
        if (tooLong(key)) return;
        jdbc.update("DELETE FROM login_attempts WHERE attempt_key = ?", key);
    }

    /** Drop everything at or before {@code cutoffMs} (outside the lockout window, so irrelevant). */
    public int deleteOlderThan(long cutoffMs) {
        return jdbc.update("DELETE FROM login_attempts WHERE attempted_at_ms <= ?", cutoffMs);
    }

    private static boolean tooLong(String key) {
        return key == null || key.length() > MAX_KEY_LENGTH;
    }
}
