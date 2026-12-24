package com.ofps.security;

import com.ofps.util.ClientIpUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.util.LinkedList;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * QA bug found 2026-08-21 (Final Phase security review): unlike OTP verification
 * (5-attempt lock per code) and send-otp/forgot-password (60s cooldown),
 * POST /api/auth/login had NO throttling of any kind — an unthrottled online
 * password-guessing surface against every account, including ADMIN. This closes
 * that gap per CLAUDE.md §12's exact spec: 5 attempts / 15 min / (IP + username).
 * The same limiter, under prefixed keys, also covers the 2FA code ("2fa:"), the 2FA
 * management actions ("2fa-manage:"), an Admin's 2FA reset ("2fa-reset:") and the
 * password-reset code ("reset:").
 *
 * <p><b>A try is counted before it is checked.</b> Reading the count, checking the password and
 * only then recording the failure let every request sent in the same instant read the same low
 * count: 100 wrong passwords sent at once were all checked. {@link #tryAttempt} writes the try
 * first and counts afterwards, so however many arrive together, on however many instances, no more
 * than five that stay counted are ever let through. A try that turns out not to be a wrong guess is
 * handed back with {@link #release}; a successful sign-in clears the key.
 *
 * <p><b>Where the count lives.</b> The server can run more than one instance behind a load
 * balancer, so a count kept in one instance's memory is not the real count: with two instances
 * each saw only its share, and the lock began at the 11th wrong password instead of the 6th
 * (API-BUG-01). Each try is therefore written to the {@code login_attempts} table, the count is
 * taken from the rows there, and a success deletes them. That also keeps a lockout in force across
 * a restart.
 *
 * <p>Memory holds this instance's own tries as the fallback: if the table cannot be read the
 * limiter counts those alone, and a try that could not be written is added to the table's
 * count. A problem with the table never fails a sign-in.
 */
@Component
public class LoginRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(LoginRateLimiter.class);

    private static final int MAX_ATTEMPTS = 5;
    private static final long WINDOW_MINUTES = 15;
    private static final long WINDOW_MS = TimeUnit.MINUTES.toMillis(WINDOW_MINUTES);
    /** Delete expired rows from the table after this many recorded failures. */
    private static final int PURGE_EVERY = 100;

    /** A try that has been counted against the cap. {@code rowId} is null when only this instance holds it. */
    public record Attempt(String key, long atMs, Long rowId) {}

    /** One counted try seen by this instance; {@code rowId} is its row in the table, if it got there. */
    private record Failure(long atMs, Long rowId) {}

    // Key: "<ip>|<username lowercased>" -> this instance's failures inside the window.
    private final Map<String, Queue<Failure>> failedAttempts = new ConcurrentHashMap<>();

    /** The shared count; null = in-memory only (unit tests). */
    private LoginAttemptStore store;
    /** Runs the housekeeping delete off the request thread. */
    private final Executor cleanupExecutor;
    private final ThreadPoolExecutor ownedExecutor;
    private final AtomicInteger failuresSincePurge = new AtomicInteger();

    /** In-memory until a store is injected. A thread is only created if there is something to clean up. */
    public LoginRateLimiter() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(100),
                runnable -> {
                    Thread t = new Thread(runnable, "login-attempt-cleanup");
                    t.setDaemon(true);
                    return t;
                },
                (task, executor) -> log.warn("[LoginRateLimiter] cleanup queue full — skipped"));
        this.ownedExecutor = exec;
        this.cleanupExecutor = exec;
    }

    /** Test seam: a store plus an executor the test controls (e.g. run on the calling thread). */
    LoginRateLimiter(LoginAttemptStore store, Executor executor) {
        this.store = store;
        this.cleanupExecutor = executor;
        this.ownedExecutor = null;
    }

    @Autowired(required = false)
    public void setStore(LoginAttemptStore store) {
        this.store = store;
    }

    private String key(String ip, String username) {
        String cleanIp = ClientIpUtil.cleanIp(ip);
        String cleanUser = (username == null ? "" : username.trim().toLowerCase());
        return cleanIp + "|" + cleanUser;
    }

    /** True if this (ip, username) pair has hit the attempt cap within the window, on any instance. */
    public boolean isLocked(String ip, String username) {
        return countInWindow(key(ip, username)) >= MAX_ATTEMPTS;
    }

    /**
     * Takes one of the pair's tries <b>before</b> the password or code is looked at; this is how every
     * check of a guessable secret must start.
     *
     * <p>Empty: the pair is locked, so nothing may be checked. Otherwise the try is already counted.
     * Leave it there if the guess is wrong, {@link #release} it if it was not a wrong guess, or call
     * {@link #recordSuccess}.
     *
     * <p>When many tries arrive in the same instant, more of them may be refused than strictly
     * necessary. A refused try is not counted, so asking again works.
     */
    public Optional<Attempt> tryAttempt(String ip, String username) {
        if (isLocked(ip, username)) return Optional.empty();    // nothing to write while already locked
        Attempt attempt = add(key(ip, username));
        if (countInWindow(attempt.key()) > MAX_ATTEMPTS) {      // others got there first
            release(attempt);
            return Optional.empty();
        }
        return Optional.of(attempt);
    }

    /** Hands back a try that turned out not to be a wrong guess, e.g. a right password still awaiting its 2FA code. */
    public void release(Attempt attempt) {
        Queue<Failure> queue = failedAttempts.get(attempt.key());
        if (queue != null) {
            synchronized (queue) {
                queue.remove(new Failure(attempt.atMs(), attempt.rowId()));
            }
        }
        LoginAttemptStore s = this.store;
        if (s == null || attempt.rowId() == null) return;
        try {
            s.delete(attempt.rowId());
        } catch (RuntimeException e) {
            log.warn("[LoginRateLimiter] could not hand back an attempt (it stays counted): {}", e.toString());
        }
    }

    /**
     * Adds a counted failure without asking first. Package-private on purpose: it lets tests fill a
     * count, and code that checks a guess must start with {@link #tryAttempt} instead.
     */
    void recordFailure(String ip, String username) {
        add(key(ip, username));
    }

    /** Clear the counter on a successful login — a genuine login shouldn't stay throttled. */
    public void recordSuccess(String ip, String username) {
        String key = key(ip, username);
        failedAttempts.remove(key);
        LoginAttemptStore s = this.store;
        if (s == null) return;
        try {
            s.deleteKey(key);   // includes whatever other instances recorded
        } catch (RuntimeException e) {
            log.warn("[LoginRateLimiter] could not clear the saved attempts: {}", e.toString());
        }
    }

    private Attempt add(String key) {
        long nowMs = System.currentTimeMillis();
        Long rowId = save(key, nowMs);   // straight to the table: the next try may reach another instance
        Queue<Failure> queue = failedAttempts.computeIfAbsent(key, k -> new LinkedList<>());
        synchronized (queue) {
            evictExpired(queue, nowMs - WINDOW_MS);
            queue.add(new Failure(nowMs, rowId));
        }
        purgeNowAndThen(nowMs);
        return new Attempt(key, nowMs, rowId);
    }

    private int countInWindow(String key) {
        long cutoffMs = System.currentTimeMillis() - WINDOW_MS;
        LoginAttemptStore s = this.store;
        if (s != null) {
            try {
                return s.countSince(key, cutoffMs) + countHere(key, cutoffMs, true);
            } catch (RuntimeException e) {
                log.warn("[LoginRateLimiter] could not read the shared count (is table login_attempts / "
                        + "migration V101 present?) — using this instance's own: {}", e.toString());
            }
        }
        return countHere(key, cutoffMs, false);
    }

    private Long save(String key, long atMs) {
        LoginAttemptStore s = this.store;
        if (s == null) return null;
        try {
            return s.insert(key, atMs);
        } catch (RuntimeException e) {
            log.warn("[LoginRateLimiter] could not save a login attempt (counted on this instance only): {}", e.toString());
            return null;
        }
    }

    /** This instance's tries for the key inside the window; with {@code unsavedOnly}, just those the table lacks. */
    private int countHere(String key, long cutoffMs, boolean unsavedOnly) {
        Queue<Failure> queue = failedAttempts.get(key);
        if (queue == null) return 0;
        synchronized (queue) {
            evictExpired(queue, cutoffMs);
            return unsavedOnly ? (int) queue.stream().filter(f -> f.rowId() == null).count() : queue.size();
        }
    }

    private void purgeNowAndThen(long nowMs) {
        LoginAttemptStore s = this.store;
        if (s == null || failuresSincePurge.incrementAndGet() < PURGE_EVERY) return;
        failuresSincePurge.set(0);
        try {
            cleanupExecutor.execute(() -> {
                try {
                    s.deleteOlderThan(nowMs - WINDOW_MS);
                } catch (RuntimeException e) {
                    log.warn("[LoginRateLimiter] could not delete expired attempts: {}", e.toString());
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("[LoginRateLimiter] cleanup was rejected: {}", e.toString());
        }
    }

    @PreDestroy
    void shutdown() {
        if (ownedExecutor != null) ownedExecutor.shutdown();
    }

    private void evictExpired(Queue<Failure> queue, long cutoffMs) {
        while (!queue.isEmpty() && queue.peek().atMs() <= cutoffMs) {
            queue.poll();
        }
    }
}
