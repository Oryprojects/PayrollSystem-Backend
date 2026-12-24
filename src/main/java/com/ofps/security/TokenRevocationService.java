package com.ofps.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Server-side "this token is no longer valid" list for the otherwise stateless JWTs.
 *
 * <p>Two things end a session early:
 * <ul>
 *   <li><b>Logout</b> — {@link #revokeToken} denies that one token (by its {@code jti})
 *       until it would have expired anyway. Before this, logging out only cleared the
 *       browser: a copied token (or the httpOnly cookie) kept working until it expired.</li>
 *   <li><b>Password reset</b> (and an administrator's two-factor reset) —
 *       {@link #revokeAllForUser} denies every token issued to that user before now, so
 *       someone who reset a password because the account was compromised also ends the
 *       intruder's sessions.</li>
 * </ul>
 *
 * <p><b>Several instances.</b> The server can run more than one instance behind a load
 * balancer, so both are written to the database ({@link TokenRevocationStore}) before the
 * answer goes out, and every instance reads them there. That also keeps them in force
 * across a restart. A token lives up to a year when session expiry is off, so nothing is
 * forgotten while the token could still be used: a logged-out token is remembered until it
 * expires, and a password reset's cut-off for good (at most one per account).
 *
 * <p><b>How fresh the answer is.</b> The instance that handled the logout or reset refuses
 * the token at once. So does every other instance for any request that changes something
 * ({@code askNow}). For a read, another instance may rely for up to
 * {@code app.security.revocation-check-ms} (5 s) on its last look, so that each of the
 * dashboard's many calls does not cost a database round trip; 0 asks every time.
 *
 * <p>If the table cannot be read or written, the instance goes by what it knows itself; a
 * problem here never signs people out or fails a logout.
 *
 * <p>JWT {@code iat} has one-second resolution, so a reset only revokes tokens issued in
 * an EARLIER second; a token minted in the very same second as the reset is not touched.
 * That is what lets the legitimate user log in immediately after resetting.
 */
@Component
public class TokenRevocationService {

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationService.class);

    /** Hard bound on the "when did I last look" notes; they are tiny, and dropping them only costs a query. */
    private static final int MAX_REMEMBERED_LOOKS = 5000;

    /** What this instance knows: jti -> when that token expires (epoch ms). */
    private final Map<String, Long> revokedTokens = new ConcurrentHashMap<>();
    /** What this instance knows: lower-cased username -> "everything issued before this is revoked" (epoch ms). */
    private final Map<String, Long> userCutoffs = new ConcurrentHashMap<>();
    /** When the database was last asked about a token. */
    private final Map<String, Look> looks = new ConcurrentHashMap<>();

    private static final class Look {
        private Long atMs;
    }

    private final LongSupplier clock;
    /** The shared list; null = in-memory only (unit tests). */
    private TokenRevocationStore store;

    /** How long a read request may rely on the last look at the database. */
    @Value("${app.security.revocation-check-ms:5000}")
    private long checkEveryMs = 5_000;

    public TokenRevocationService() {
        this(System::currentTimeMillis);
    }

    /** Test seam — lets a test move time without sleeping. */
    TokenRevocationService(LongSupplier clock) {
        this.clock = clock;
    }

    /** Test seam — an instance of a server whose list is the given store. */
    TokenRevocationService(LongSupplier clock, TokenRevocationStore store, long checkEveryMs) {
        this.clock = clock;
        this.store = store;
        this.checkEveryMs = checkEveryMs;
    }

    @Autowired(required = false)
    public void setStore(TokenRevocationStore store) {
        this.store = store;
    }

    private static String key(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }

    /** Deny one token until it would have expired anyway. A token without a jti (issued before
     *  jti was added) cannot be singled out and is ignored. */
    public void revokeToken(String jti, Date expiresAt) {
        if (jti == null || jti.isBlank()) return;
        long now = clock.getAsLong();
        // Without a stated expiry, assume the longest a token can live.
        long expiry = expiresAt != null ? expiresAt.getTime() : now + JwtTokenProvider.NO_EXPIRY_LIFETIME_MS;
        if (expiry <= now) return;            // already dead — nothing to remember
        revokedTokens.put(jti, expiry);
        forgetExpiredTokens(now);
        share("a logout", s -> s.saveRevokedToken(jti, expiry));
    }

    /** Deny every token issued to this user before now. */
    public void revokeAllForUser(String username) {
        if (username == null || username.isBlank()) return;
        long now = clock.getAsLong();
        String user = key(username);
        userCutoffs.merge(user, now, Math::max);
        share("the end of an account's sessions", s -> s.saveCutoff(user, now));
    }

    /** {@link #isRevoked(String, String, Date, boolean)} for a request that only reads. */
    public boolean isRevoked(String jti, String username, Date issuedAt) {
        return isRevoked(jti, username, issuedAt, false);
    }

    /**
     * @param jti       the token's id, or null for an old token
     * @param username  the token's subject
     * @param issuedAt  the token's iat (second resolution)
     * @param askNow    look in the database even if this instance did so a moment ago
     */
    public boolean isRevoked(String jti, String username, Date issuedAt, boolean askNow) {
        if (knownRevoked(jti, username, issuedAt)) return true;
        if (store == null) return false;
        look(jti, username, askNow);
        return knownRevoked(jti, username, issuedAt);
    }

    private boolean knownRevoked(String jti, String username, Date issuedAt) {
        if (jti != null) {
            Long expiry = revokedTokens.get(jti);
            if (expiry != null && expiry > clock.getAsLong()) return true;
        }
        if (username != null && !username.isBlank() && issuedAt != null) {
            Long cutoff = userCutoffs.get(key(username));
            if (cutoff != null) {
                long cutoffSecond = (cutoff / 1000) * 1000;   // compare at iat's resolution
                if (issuedAt.getTime() < cutoffSecond) return true;
            }
        }
        return false;
    }

    /** Brings what the database says about this token into this instance's memory, unless it just did. */
    private void look(String jti, String username, boolean askNow) {
        String id = jti == null || jti.isBlank() ? null : jti;
        String user = username == null || username.isBlank() ? null : key(username);
        if (id == null && user == null) return;
        if (looks.size() > MAX_REMEMBERED_LOOKS) looks.clear();
        Look last = looks.computeIfAbsent(id + "|" + user, k -> new Look());
        synchronized (last) {   // requests arriving together with one token share one question
            long now = clock.getAsLong();
            if (!askNow && last.atMs != null && now - last.atMs < checkEveryMs) return;
            last.atMs = now;
            try {
                TokenRevocationStore.Ended ended = store.find(id, user);
                if (id != null && ended.tokenExpiresAtMs() != null) revokedTokens.put(id, ended.tokenExpiresAtMs());
                if (user != null && ended.cutoffMs() != null) userCutoffs.merge(user, ended.cutoffMs(), Math::max);
            } catch (RuntimeException e) {
                log.warn("[TokenRevocationService] could not read the ended sessions (is migration V113 "
                        + "applied?) — going by this instance's own: {}", e.toString());
            }
        }
    }

    private void share(String what, Consumer<TokenRevocationStore> write) {
        TokenRevocationStore s = this.store;
        if (s == null) return;
        try {
            write.accept(s);
        } catch (RuntimeException e) {
            log.error("[TokenRevocationService] could not save {} — only this instance knows about it, "
                    + "until it restarts: {}", what, e.toString());
        }
    }

    /** Nightly: expired tokens need no remembering. Harmless if several instances do it. */
    @Scheduled(cron = "0 45 3 * * ?")
    public void purgeExpiredTokens() {
        long now = clock.getAsLong();
        forgetExpiredTokens(now);
        TokenRevocationStore s = this.store;
        if (s == null) return;
        try {
            s.deleteExpiredTokens(now);
        } catch (RuntimeException e) {
            log.warn("[TokenRevocationService] could not delete expired tokens: {}", e.toString());
        }
    }

    private void forgetExpiredTokens(long now) {
        revokedTokens.values().removeIf(expiry -> expiry <= now);
    }
}
