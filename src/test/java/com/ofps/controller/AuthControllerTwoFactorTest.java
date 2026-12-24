package com.ofps.controller;

import com.ofps.dto.AuthResponse;
import com.ofps.dto.LoginRequest;
import com.ofps.model.Role;
import com.ofps.model.TwoFactorChallenge;
import com.ofps.model.User;
import com.ofps.security.LoginRateLimiter;
import com.ofps.service.AuthService;
import com.ofps.service.TwoFactorService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the rate-limiter fix and the /2fa/verify-login endpoint: a correct
 * PASSWORD must never, by itself, hand out a fresh attempt budget at the 2FA
 * CODE (that's what LoginRateLimiter.recordSuccess being called unconditionally
 * on /login used to do — see AuthController's inline comment), and the
 * challenge-token identity must be resolved without ever consulting
 * Authentication/Principal.
 */
@ExtendWith(MockitoExtension.class)
class AuthControllerTwoFactorTest {

    @Mock private AuthService authService;
    @Mock private com.ofps.repository.OtpTokenRepository otpTokenRepository;
    @Mock private com.ofps.service.EmailService emailService;
    @Mock private com.ofps.repository.AllowedEmailRepository allowedEmailRepository;
    @Mock private com.ofps.repository.UserRepository userRepository;
    @Mock private com.ofps.security.JwtTokenProvider tokenProvider;
    @Mock private LoginRateLimiter loginRateLimiter;
    @Mock private TwoFactorService twoFactorService;
    @Mock private com.ofps.repository.TwoFactorChallengeRepository twoFactorChallengeRepository;

    @Mock private HttpServletRequest httpRequest;
    @Mock private HttpServletResponse httpResponse;

    @InjectMocks private AuthController authController;

    private LoginRequest loginRequest;
    private User user;
    private final LoginRateLimiter.Attempt attempt = new LoginRateLimiter.Attempt("key", 1L, 7L);

    private void aTryIsLeft(String bucket) {
        when(loginRateLimiter.tryAttempt("10.0.0.5", bucket)).thenReturn(Optional.of(attempt));
    }

    @BeforeEach
    void setUp() {
        loginRequest = new LoginRequest();
        loginRequest.setUsernameOrEmail("jdoe");
        loginRequest.setPassword("correct-horse-battery-staple");

        user = new User();
        user.setId(42L);
        user.setUsername("jdoe");
        user.setEmail("jdoe@oryfolks.com");
        user.setRole(Role.EMPLOYEE);
    }

    // ── /login: the rate-limiter / cookie guard ─────────────────────────────

    @Test
    @DisplayName("/login with 2FA pending: no cookie, no rate-limit reset (real bug fix)")
    void loginTwoFactorRequiredSkipsCookieAndRateLimitReset() {
        when(httpRequest.getRemoteAddr()).thenReturn("10.0.0.5");
        AuthResponse pending = new AuthResponse(null, "jdoe", null, null, null, null, null);
        pending.setTwoFactorRequired(true);
        pending.setChallengeToken("chal-token-abc");
        aTryIsLeft("jdoe");
        when(authService.authenticateUser(loginRequest)).thenReturn(pending);

        ResponseEntity<?> response = authController.authenticateUser(loginRequest, httpRequest, httpResponse);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(((AuthResponse) response.getBody()).isTwoFactorRequired()).isTrue();
        verify(httpResponse, never()).addHeader(eq("Set-Cookie"), anyString());
        // The critical fix: a correct password must NOT reset the (ip+username)
        // failed-attempt counter while 2FA is still pending — otherwise every
        // resubmission of the (already-known) correct password hands out a
        // fresh 5-attempt budget at the 6-digit code. Only this one try is handed
        // back, so signing in with the right password never counts against anyone.
        verify(loginRateLimiter, never()).recordSuccess(anyString(), anyString());
        verify(loginRateLimiter).release(attempt);
    }

    @Test
    @DisplayName("/login without 2FA: unchanged — cookie set, rate limit cleared")
    void loginNoTwoFactorSetsCookieAndClearsRateLimit() {
        when(httpRequest.getRemoteAddr()).thenReturn("10.0.0.5");
        AuthResponse full = new AuthResponse("real.jwt.token", "jdoe", "employee", "jdoe@oryfolks.com", 42L, "EMP-001", "Jane Doe");
        aTryIsLeft("jdoe");
        when(authService.authenticateUser(loginRequest)).thenReturn(full);

        ResponseEntity<?> response = authController.authenticateUser(loginRequest, httpRequest, httpResponse);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(httpResponse).addHeader(eq("Set-Cookie"), org.mockito.ArgumentMatchers.contains("access_token=real.jwt.token"));
        verify(loginRateLimiter).recordSuccess("10.0.0.5", "jdoe");
    }

    // ── /2fa/verify-login ────────────────────────────────────────────────────

    private TwoFactorChallenge validChallenge() {
        TwoFactorChallenge challenge = new TwoFactorChallenge();
        challenge.setUser(user);
        challenge.setToken("chal-token-abc");
        challenge.setUsed(false);
        challenge.setExpiresAt(LocalDateTime.now().plusMinutes(4));
        return challenge;
    }

    @Test
    @DisplayName("unknown/expired/used challenge token is rejected with 400")
    void verifyLoginRejectsBadChallenge() {
        when(twoFactorChallengeRepository.findByToken("nope")).thenReturn(Optional.empty());

        ResponseEntity<?> response = authController.verifyTwoFactorLogin(
                Map.of("challengeToken", "nope", "code", "123456"), httpRequest, httpResponse);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verify(twoFactorService, never()).verifyLoginCode(org.mockito.ArgumentMatchers.any(), anyString());
    }

    @Test
    @DisplayName("locked out (2fa-prefixed bucket) returns 429 without checking the code")
    void verifyLoginRespectsRateLimit() {
        when(httpRequest.getRemoteAddr()).thenReturn("10.0.0.5");
        when(twoFactorChallengeRepository.findByToken("chal-token-abc")).thenReturn(Optional.of(validChallenge()));
        when(loginRateLimiter.tryAttempt("10.0.0.5", "2fa:jdoe")).thenReturn(Optional.empty());

        ResponseEntity<?> response = authController.verifyTwoFactorLogin(
                Map.of("challengeToken", "chal-token-abc", "code", "123456"), httpRequest, httpResponse);

        assertThat(response.getStatusCode().value()).isEqualTo(429);
        verify(twoFactorService, never()).verifyLoginCode(org.mockito.ArgumentMatchers.any(), anyString());
    }

    @Test
    @DisplayName("wrong code stays counted in the 2fa-prefixed bucket, NOT the plain login bucket")
    void verifyLoginWrongCodeUsesNamespacedBucket() {
        when(httpRequest.getRemoteAddr()).thenReturn("10.0.0.5");
        when(twoFactorChallengeRepository.findByToken("chal-token-abc")).thenReturn(Optional.of(validChallenge()));
        aTryIsLeft("2fa:jdoe");
        when(twoFactorService.verifyLoginCode(user, "000000")).thenReturn(false);

        ResponseEntity<?> response = authController.verifyTwoFactorLogin(
                Map.of("challengeToken", "chal-token-abc", "code", "000000"), httpRequest, httpResponse);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verify(loginRateLimiter).tryAttempt("10.0.0.5", "2fa:jdoe");
        verify(loginRateLimiter, never()).tryAttempt("10.0.0.5", "jdoe"); // not the password bucket
        verify(loginRateLimiter, never()).release(attempt);
        verify(loginRateLimiter, never()).recordSuccess(anyString(), anyString());
        verify(httpResponse, never()).addHeader(eq("Set-Cookie"), anyString());
    }

    @Test
    @DisplayName("correct code completes the login, marks the challenge used, sets the cookie")
    void verifyLoginCorrectCodeCompletesLogin() {
        when(httpRequest.getRemoteAddr()).thenReturn("10.0.0.5");
        TwoFactorChallenge challenge = validChallenge();
        when(twoFactorChallengeRepository.findByToken("chal-token-abc")).thenReturn(Optional.of(challenge));
        aTryIsLeft("2fa:jdoe");
        when(twoFactorService.verifyLoginCode(user, "123456")).thenReturn(true);

        AuthResponse full = new AuthResponse("real.jwt.token", "jdoe", "employee", "jdoe@oryfolks.com", 42L, "EMP-001", "Jane Doe");
        when(authService.issueSession(user)).thenReturn(full);

        ResponseEntity<?> response = authController.verifyTwoFactorLogin(
                Map.of("challengeToken", "chal-token-abc", "code", "123456"), httpRequest, httpResponse);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(((AuthResponse) response.getBody()).getAccessToken()).isEqualTo("real.jwt.token");
        verify(loginRateLimiter).recordSuccess("10.0.0.5", "2fa:jdoe");
        verify(httpResponse).addHeader(eq("Set-Cookie"), org.mockito.ArgumentMatchers.contains("access_token=real.jwt.token"));

        ArgumentCaptor<TwoFactorChallenge> saved = ArgumentCaptor.forClass(TwoFactorChallenge.class);
        verify(twoFactorChallengeRepository).save(saved.capture());
        assertThat(saved.getValue().isUsed()).isTrue();
    }
}
