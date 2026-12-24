package com.ofps.controller;

import com.ofps.model.OtpToken;
import com.ofps.repository.OtpTokenRepository;
import com.ofps.security.LoginRateLimiter;
import com.ofps.service.AuthService;
import com.ofps.service.EmailService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Brute-force limits on the password-reset code.
 *
 * <p>Two layers cap guessing: the code itself locks after {@code MAX_OTP_ATTEMPTS} wrong guesses
 * (counted here on the stored token), and the per-(address, email) lockout in
 * {@link LoginRateLimiter} answers 429. Both are deliberately invisible to a stranger as a
 * difference between a real and an invented email: the first four wrong guesses are a plain 400,
 * and the 5th and every later one are 429 for any email. See {@code AuthControllerForgotPasswordTest}
 * for the enumeration-resistance cases; this class covers the code's own counter and the password rules.
 */
class AuthControllerOtpBruteForceTest {

    private AuthService authService;
    private OtpTokenRepository otpTokenRepository;
    private EmailService emailService;
    private LoginRateLimiter limiter;
    private HttpServletRequest request;
    private AuthController authController;

    private OtpToken token;
    private final String email = "test@oryfolks.com";
    private final String correctOtp = "123456";

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        otpTokenRepository = mock(OtpTokenRepository.class);
        emailService = mock(EmailService.class);
        limiter = new LoginRateLimiter();   // the real one: the lockout is part of what is under test
        request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("10.0.0.1");

        authController = new AuthController();
        ReflectionTestUtils.setField(authController, "authService", authService);
        ReflectionTestUtils.setField(authController, "otpTokenRepository", otpTokenRepository);
        ReflectionTestUtils.setField(authController, "emailService", emailService);
        ReflectionTestUtils.setField(authController, "loginRateLimiter", limiter);
        when(authService.userExistsByEmail(email)).thenReturn(true);
        when(authService.codeAddressFor(email)).thenReturn(email);

        token = new OtpToken();
        token.setEmail(email);
        token.setOtp(correctOtp);
        token.setCreatedAt(LocalDateTime.now());
        token.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        token.setUsed(false);
        token.setFailedAttempts(0);

        when(otpTokenRepository.findTopByEmailOrderByCreatedAtDesc(email)).thenReturn(Optional.of(token));
        when(otpTokenRepository.save(any(OtpToken.class))).thenAnswer(inv -> inv.getArgument(0));
        OtpTries.on(otpTokenRepository, token);
    }

    private ResponseEntity<?> reset(String otp, String newPassword) {
        return authController.resetPassword(Map.of(
                "email", email,
                "otp", otp,
                "newPassword", newPassword), request);
    }

    @Test
    @DisplayName("Wrong OTP attempts 1 to 4 return 400 Bad Request and are counted on the code")
    void wrongOtp_attempts1To4_return400() {
        for (int i = 1; i <= 4; i++) {
            ResponseEntity<?> response = reset("000000", "StrongP@ss1");
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(token.getFailedAttempts()).isEqualTo(i);
        }
    }

    @Test
    @DisplayName("API-BUG-04: the 5th wrong OTP answers 429 and locks the code, and the right code is refused after it")
    void wrongOtp_fifthAttemptIs429_andLocksTheCode() {
        for (int i = 1; i <= 5; i++) {
            ResponseEntity<?> response = reset("00000" + i, "StrongP@ss1");
            assertThat(response.getStatusCode()).as("attempt " + i)
                    .isEqualTo(i < 5 ? HttpStatus.BAD_REQUEST : HttpStatus.TOO_MANY_REQUESTS);
        }
        assertThat(token.getFailedAttempts()).isEqualTo(5);

        ResponseEntity<?> sixth = reset(correctOtp, "StrongP@ss1");   // even the RIGHT code is refused now

        assertThat(sixth.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        verify(authService, never()).resetPassword(anyString(), anyString());
    }

    @Test
    @DisplayName("A code that has hit its own attempt limit refuses even the correct value, silently (400)")
    void correctOtp_afterTheCodeHitsItsLimit_isRefused() {
        token.setFailedAttempts(5);

        ResponseEntity<?> response = reset(correctOtp, "StrongP@ss1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(authService, never()).resetPassword(anyString(), anyString());
    }

    @Test
    @DisplayName("Correct OTP with weak password returns 400 and does NOT burn the OTP")
    void correctOtp_weakPassword_returns400_doesNotBurnOtp() {
        ResponseEntity<?> response = reset(correctOtp, "weak");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(token.isUsed()).isFalse();
        verify(authService, never()).resetPassword(anyString(), anyString());
    }

    @Test
    @DisplayName("A weak password is refused before the code is looked at: it is not a guess and is not counted")
    void wrongOtp_weakPassword_isNotCountedAsAGuess() {
        ResponseEntity<?> response = reset("000000", "weak");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(token.getFailedAttempts()).isZero();
    }

    @Test
    @DisplayName("Correct OTP with valid password returns 200, marks OTP used, and resets password")
    void correctOtp_validPassword_returns200() {
        ResponseEntity<?> response = reset(correctOtp, "StrongP@ss1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(token.isUsed()).isTrue();
        verify(authService).resetPassword(email, "StrongP@ss1");
    }

    @Test
    @DisplayName("A guess is compared only if the database still has a try to give, whatever the row read earlier said")
    void noTryLeftInTheDatabase_refusesTheRightCode() {
        when(otpTokenRepository.takeAttempt(any(), anyInt())).thenReturn(0);   // guesses sent alongside took them all

        ResponseEntity<?> response = reset(correctOtp, "StrongP@ss1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(authService, never()).resetPassword(anyString(), anyString());
    }

    // ── How soon, and how often, a new code can be had ───────────────────────
    // Each new code is five more guesses. A locked code used to be replaceable at once, so "ask for a code, guess five
    // times, ask again" went on without end.

    private ResponseEntity<?> askForACode() {
        return authController.forgotPassword(Map.of("email", email), request);
    }

    private void nothingWasIssued() {
        verify(emailService, never()).sendOtpEmail(anyString(), anyString());
        verify(otpTokenRepository, never()).save(any(OtpToken.class));
    }

    /** The latest code is old enough to be replaced, and this many were issued in the last 24 hours. */
    private void codesIssuedToday(long codes) {
        token.setCreatedAt(LocalDateTime.now().minusMinutes(5));
        when(otpTokenRepository.countByEmailAndCreatedAtAfter(eq(email), any())).thenReturn(codes);
    }

    @Test
    @DisplayName("A locked code does not buy a new one at once: the one-minute wait still applies")
    void lockedCode_stillWaitsAMinute() {
        token.setFailedAttempts(5);

        ResponseEntity<?> response = askForACode();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);        // the same answer as any other request
        nothingWasIssued();
    }

    @Test
    @DisplayName("After the minute a locked code is replaced")
    void lockedCode_isReplacedAfterAMinute() {
        token.setFailedAttempts(5);
        token.setCreatedAt(LocalDateTime.now().minusSeconds(61));

        askForACode();

        verify(emailService).sendOtpEmail(eq(email), anyString());
    }

    @Test
    @DisplayName("The tenth code of a day is sent; after it nothing is, and the answer does not change")
    void dailyLimit_stopsFurtherCodesSilently() {
        codesIssuedToday(9);
        ResponseEntity<?> tenth = askForACode();
        verify(emailService).sendOtpEmail(eq(email), anyString());
        clearInvocations(emailService, otpTokenRepository);

        codesIssuedToday(10);
        ResponseEntity<?> eleventh = askForACode();

        assertThat(eleventh.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(eleventh.getBody()).isEqualTo(tenth.getBody());
        nothingWasIssued();
    }

    @Test
    @DisplayName("The day is the last 24 hours")
    void dailyLimit_countsTheLast24Hours() {
        codesIssuedToday(0);

        askForACode();

        org.mockito.ArgumentCaptor<LocalDateTime> since = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
        verify(otpTokenRepository).countByEmailAndCreatedAtAfter(eq(email), since.capture());
        assertThat(since.getValue()).isBetween(LocalDateTime.now().minusHours(24).minusMinutes(1),
                LocalDateTime.now().minusHours(24).plusMinutes(1));
    }

    @Test
    @DisplayName("The limit can be set (OTP_CODES_PER_DAY)")
    void dailyLimit_isConfigurable() {
        ReflectionTestUtils.setField(authController, "otpCodesPerDay", 3);
        codesIssuedToday(3);

        askForACode();

        nothingWasIssued();
    }

    @Test
    @DisplayName("Sign-up codes have the same limit, and its refusal is told apart from the one-minute wait")
    void dailyLimit_appliesToSignUpCodes() {
        when(authService.isEmailWhitelisted(email)).thenReturn(true);
        codesIssuedToday(10);

        ResponseEntity<?> response = authController.sendOtp(Map.of("email", email));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertThat(body.get("reason")).isEqualTo("daily-limit");
        assertThat(body.get("message").toString()).contains("tomorrow");
        nothingWasIssued();
    }

    @Test
    @DisplayName("A code is stored and counted under the lower-case address, however it was typed")
    void capitalsAndSpacesDoNotStartASecondCount() {
        when(authService.isEmailWhitelisted("Test@OryFolks.com")).thenReturn(true);
        codesIssuedToday(0);

        authController.sendOtp(Map.of("email", "  Test@OryFolks.com "));

        org.mockito.ArgumentCaptor<OtpToken> saved = org.mockito.ArgumentCaptor.forClass(OtpToken.class);
        verify(otpTokenRepository).save(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo(email);
        verify(otpTokenRepository).countByEmailAndCreatedAtAfter(eq(email), any());
        verify(emailService).sendOtpEmail(eq("Test@OryFolks.com"), anyString());
    }
}
