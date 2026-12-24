package com.ofps.controller;

import com.ofps.dto.AuthResponse;
import com.ofps.dto.LoginRequest;
import com.ofps.security.LoginRateLimiter;
import com.ofps.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA bug found 2026-08-21 (Final Phase security review): POST /api/auth/login had no
 * throttling at all. Wired here to LoginRateLimiter (unit-tested separately) — these
 * tests pin the controller's own logic: every try is counted BEFORE AuthService sees the
 * password, locked requests never reach it, a failed login stays counted, and a
 * successful login clears the counter.
 */
class AuthControllerLoginRateLimitTest {

    private AuthController ctrl;
    private AuthService authService;
    private LoginRateLimiter loginRateLimiter;
    private HttpServletRequest request;
    private HttpServletResponse response;
    private final LoginRateLimiter.Attempt attempt = new LoginRateLimiter.Attempt("1.2.3.4|admin", 1L, 7L);

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        loginRateLimiter = mock(LoginRateLimiter.class);
        request = mock(HttpServletRequest.class);
        response = mock(HttpServletResponse.class);
        when(request.getRemoteAddr()).thenReturn("1.2.3.4");

        ctrl = new AuthController();
        ReflectionTestUtils.setField(ctrl, "authService", authService);
        ReflectionTestUtils.setField(ctrl, "loginRateLimiter", loginRateLimiter);
    }

    private LoginRequest req(String user, String pw) {
        LoginRequest r = new LoginRequest();
        r.setUsernameOrEmail(user);
        r.setPassword(pw);
        return r;
    }

    private void aTryIsLeft() {
        when(loginRateLimiter.tryAttempt("1.2.3.4", "admin")).thenReturn(Optional.of(attempt));
    }

    @Test
    @DisplayName("A locked (ip, username) pair is refused before AuthService is ever called")
    void lockedRequestNeverReachesAuthService() {
        when(loginRateLimiter.tryAttempt("1.2.3.4", "admin")).thenReturn(Optional.empty());

        ResponseEntity<?> resp = ctrl.authenticateUser(req("admin", "wrong"), request, response);

        assertThat(resp.getStatusCode().value()).isEqualTo(429);
        assertThat(resp.getHeaders().getFirst("Retry-After")).isEqualTo("900");
        verify(authService, never()).authenticateUser(any());
    }

    @Test
    @DisplayName("A try is counted before the password is checked, and a wrong password leaves it counted")
    void failedLoginStaysCounted() {
        aTryIsLeft();
        when(authService.authenticateUser(any())).thenThrow(new BadCredentialsException("bad creds"));

        // handled by @ExceptionHandler in real dispatch; calling the method directly
        // in a unit test lets the exception propagate, which is fine here.
        assertThatThrownBy(() -> ctrl.authenticateUser(req("admin", "wrong"), request, response))
                .isInstanceOf(BadCredentialsException.class);

        org.mockito.InOrder order = inOrder(loginRateLimiter, authService);
        order.verify(loginRateLimiter).tryAttempt("1.2.3.4", "admin");
        order.verify(authService).authenticateUser(any());
        verify(loginRateLimiter, never()).release(any());
        verify(loginRateLimiter, never()).recordSuccess(anyString(), anyString());
    }

    @Test
    @DisplayName("A try that ends in a server fault is handed back: it was not a wrong guess")
    void aServerFaultIsNotCounted() {
        aTryIsLeft();
        when(authService.authenticateUser(any())).thenThrow(new IllegalStateException("database away"));

        assertThatThrownBy(() -> ctrl.authenticateUser(req("admin", "right"), request, response))
                .isInstanceOf(IllegalStateException.class);

        verify(loginRateLimiter).release(attempt);
    }

    @Test
    @DisplayName("A successful login clears the rate-limit counter")
    void successfulLoginClearsCounter() {
        aTryIsLeft();
        AuthResponse auth = new AuthResponse("token123", "admin", "ADMIN", "admin@oryfolks.com", 1L, "EMP-1", "Admin");
        when(authService.authenticateUser(any())).thenReturn(auth);

        ResponseEntity<?> resp = ctrl.authenticateUser(req("admin", "right"), request, response);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        verify(loginRateLimiter).recordSuccess("1.2.3.4", "admin");
    }

    @Test
    @DisplayName("60 wrong passwords sent at once: no more than five are ever checked")
    void wrongPasswordsSentAtOnceAreCapped() throws Exception {
        AtomicInteger checked = new AtomicInteger();
        when(authService.authenticateUser(any())).thenAnswer(call -> {
            checked.incrementAndGet();
            Thread.sleep(100);                     // a real password check is slow; everyone overlaps
            throw new BadCredentialsException("bad creds");
        });
        ReflectionTestUtils.setField(ctrl, "loginRateLimiter", new LoginRateLimiter());

        ExecutorService pool = Executors.newFixedThreadPool(60);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> sent = new ArrayList<>();
            for (int i = 0; i < 60; i++) {
                sent.add(pool.submit(() -> {
                    go.await();
                    try {
                        ctrl.authenticateUser(req("admin", "wrong"), request, response);
                    } catch (BadCredentialsException expected) {
                        // one of the tries that was let through
                    }
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> one : sent) one.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(checked.get()).isLessThanOrEqualTo(5);
    }
}
