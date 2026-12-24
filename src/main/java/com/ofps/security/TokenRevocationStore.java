package com.ofps.security;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The ended sign-ins of {@link TokenRevocationService} (tables {@code revoked_tokens} and
 * {@code session_cutoffs}, migration V113): shared by every running instance, and still there after a
 * restart.
 *
 * <p>Plain JDBC rather than JPA entities on purpose, like {@link LoginAttemptStore}: it is
 * bookkeeping, not domain data, and a mapped entity would make a mismatch between the class and the
 * table a startup failure.
 */
@Component
public class TokenRevocationStore {

    /** What the tables say about one token. A null means "nothing on record". */
    public record Ended(Long tokenExpiresAtMs, Long cutoffMs) {}

    private final JdbcTemplate jdbc;

    public TokenRevocationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Records that one token was ended by logout; it matters until {@code expiresAtMs}. */
    public void saveRevokedToken(String jti, long expiresAtMs) {
        try {
            jdbc.update("INSERT INTO revoked_tokens (jti, expires_at_ms) VALUES (?, ?)", jti, expiresAtMs);
        } catch (DataIntegrityViolationException alreadyRecorded) {
            // The cookie and the Bearer header usually carry the same token, so logout saves it twice.
        }
    }

    /** Records that every token issued to this account before {@code cutoffMs} is ended. Never moves back. */
    public void saveCutoff(String username, long cutoffMs) {
        if (raiseCutoff(username, cutoffMs) > 0) return;
        try {
            jdbc.update("INSERT INTO session_cutoffs (username, cutoff_ms) VALUES (?, ?)", username, cutoffMs);
        } catch (DataIntegrityViolationException rowExists) {
            raiseCutoff(username, cutoffMs);   // another instance created it in between, or it is already later
        }
    }

    private int raiseCutoff(String username, long cutoffMs) {
        return jdbc.update("UPDATE session_cutoffs SET cutoff_ms = ? WHERE username = ? AND cutoff_ms < ?",
                cutoffMs, username, cutoffMs);
    }

    /** One round trip for both questions. Either argument may be null (nothing to look up). */
    public Ended find(String jti, String username) {
        return jdbc.queryForObject(
                "SELECT (SELECT expires_at_ms FROM revoked_tokens WHERE jti = ?),"
                        + " (SELECT cutoff_ms FROM session_cutoffs WHERE username = ?)",
                (rs, row) -> new Ended(nullableLong(rs, 1), nullableLong(rs, 2)),
                jti == null ? "" : jti, username == null ? "" : username);
    }

    /** Drops tokens that have expired by now: they are refused for that reason alone. */
    public int deleteExpiredTokens(long nowMs) {
        return jdbc.update("DELETE FROM revoked_tokens WHERE expires_at_ms <= ?", nowMs);
    }

    private static Long nullableLong(ResultSet rs, int column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
