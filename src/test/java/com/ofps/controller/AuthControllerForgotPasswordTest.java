package com.ofps.controller;

import com.ofps.model.OtpToken;
import com.ofps.repository.OtpTokenRepository;
import com.ofps.security.LoginRateLimiter;
import com.ofps.service.AuthService;
import com.ofps.service.EmailService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.MailSendException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Forgot password: request a code -> verify it -> set a new password.
 *
 * <p>The endpoints promise that a stranger cannot tell which emails have accounts. These tests pin
 * every place that promise used to break: asking twice answered 429 only for REAL accounts; a missing
 * code said "No OTP generated" where a wrong one said "Invalid OTP"; the 429 lockout after five wrong
 * codes only ever happened for real accounts (it was a counter on the stored code); and a reset call
 * could consume the signup code of an email that has no account.
 */
class AuthControllerForgotPasswordTest {

    private static final String KNOWN = "asha@oryfolks.com";
    private static final String UNKNOWN = "ghost@oryfolks.com";
    private static final String INVALID = "Invalid or expired code. Check it, or request a new one.";

    private AuthController ctrl;
    private AuthService authService;
    private OtpTokenRepository otpTokens;
    private EmailService emailService;
    private LoginRateLimiter limiter;
    private HttpServletRequest fromIp1;
    private HttpServletRequest fromIp2;

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        otpTokens = mock(OtpTokenRepository.class);
        emailService = mock(EmailService.class);
        limiter = new LoginRateLimiter();          // the real one: the lockout is what is under test
        fromIp1 = mock(HttpServletRequest.class);
        fromIp2 = mock(HttpServletRequest.class);
        when(fromIp1.getRemoteAddr()).thenReturn("10.0.0.1");
        when(fromIp2.getRemoteAddr()).thenReturn("10.0.0.2");

        ctrl = new AuthController();
        ReflectionTestUtils.setField(ctrl, "authService", authService);
        ReflectionTestUtils.setField(ctrl, "otpTokenRepository", otpTokens);
        ReflectionTestUtils.setField(ctrl, "emailService", emailService);
        ReflectionTestUtils.setField(ctrl, "loginRateLimiter", limiter);
        when(authService.userExistsByEmail(KNOWN)).thenReturn(true);
        when(authService.userExistsByEmail(UNKNOWN)).thenReturn(false);
        when(authService.codeAddressFor(org.mockito.ArgumentMatchers.anyString())).thenAnswer(i -> i.getArgument(0));
    }

    private OtpToken otp(String code, LocalDateTime createdAt) {
        OtpToken t = new OtpToken();
        t.setEmail(KNOWN);
        t.setOtp(code);
        t.setCreatedAt(createdAt);
        t.setExpiresAt(createdAt.plusMinutes(10));
        return t;
    }

    private void hasOtp(OtpToken token) {
        when(otpTokens.findTopByEmailOrderByCreatedAtDesc(KNOWN)).thenReturn(Optional.of(token));
        OtpTries.on(otpTokens, token);
    }

    private String message(ResponseEntity<?> resp) { return ((Map<?, ?>) resp.getBody()).get("message").toString(); }

    private ResponseEntity<?> verifyCode(HttpServletRequest from, String email, String code) {
        return ctrl.verifyResetCode(Map.of("email", email, "otp", code), from);
    }

    private ResponseEntity<?> reset(HttpServletRequest from, String email, String code) {
        return ctrl.resetPassword(Map.of("email", email, "otp", code, "newPassword", "N3w!Passw0rd"), from);
    }

    // ── POST /forgot-password ────────────────────────────────────────────────

    @Test
    void aRegisteredEmailGetsACodeAndTheGenericAnswer() {
        ResponseEntity<?> resp = ctrl.forgotPassword(Map.of("email", KNOWN), fromIp1);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(otpTokens).save(any(OtpToken.class));
        verify(emailService).sendOtpEmail(eq(KNOWN), anyString());
    }

    @Test
    void anUnknownEmailGetsTheSameAnswerAndNothingIsSent() {
        ResponseEntity<?> resp = ctrl.forgotPassword(Map.of("email", UNKNOWN), fromIp1);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verifyNoInteractions(otpTokens, emailService);
    }

    @Test
    void askingAgainWithinAMinuteIsAnsweredLikeEveryOtherRequest_notWith429() {
        hasOtp(otp("111111", LocalDateTime.now().minusSeconds(10)));

        ResponseEntity<?> again = ctrl.forgotPassword(Map.of("email", KNOWN), fromIp1);
        ResponseEntity<?> unknown = ctrl.forgotPassword(Map.of("email", UNKNOWN), fromIp1);

        assertThat(again.getStatusCode().value()).isEqualTo(200);
        assertThat(again.getStatusCode()).isEqualTo(unknown.getStatusCode());
        assertThat(again.getBody()).isEqualTo(unknown.getBody());
        verify(emailService, never()).sendOtpEmail(anyString(), anyString());
        verify(otpTokens, never()).save(any(OtpToken.class));
    }

    @Test
    void allThreeOutcomesLookIdentical() {
        ResponseEntity<?> sent = ctrl.forgotPassword(Map.of("email", KNOWN), fromIp1);
        ResponseEntity<?> unknown = ctrl.forgotPassword(Map.of("email", UNKNOWN), fromIp1);
        doThrow(new MailSendException("smtp down")).when(emailService).sendOtpEmail(anyString(), anyString());
        ResponseEntity<?> mailFailed = ctrl.forgotPassword(Map.of("email", KNOWN), fromIp1);

        assertThat(sent.getBody()).isEqualTo(unknown.getBody());
        assertThat(mailFailed.getBody()).isEqualTo(unknown.getBody());
        assertThat(mailFailed.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void anUnexpectedFailureNeverLeaksTheExceptionText() {
        when(authService.userExistsByEmail(KNOWN)).thenThrow(new RuntimeException("jdbc:postgresql://10.0.0.5:5432 connection refused"));

        ResponseEntity<?> resp = ctrl.forgotPassword(Map.of("email", KNOWN), fromIp1);

        assertThat(resp.getStatusCode().value()).isEqualTo(500);
        assertThat(message(resp)).doesNotContain("jdbc").doesNotContain("10.0.0.5");
    }

    @Test
    void aBlankEmailIsABadRequest() {
        assertThat(ctrl.forgotPassword(Map.of("email", "  "), fromIp1).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(otpTokens, emailService);
    }

    // ── POST /verify-reset-code ──────────────────────────────────────────────

    @Test
    void theRightCodeIsAcceptedWithoutConsumingIt() {
        OtpToken token = otp("123456", LocalDateTime.now());
        hasOtp(token);

        ResponseEntity<?> resp = verifyCode(fromIp1, KNOWN, "123456");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(token.isUsed()).isFalse();            // consumed only when the password is actually set
    }

    @Test
    void aWrongCodeIsRefusedWithTheOneMessageAndCounted() {
        OtpToken token = otp("123456", LocalDateTime.now());
        hasOtp(token);

        ResponseEntity<?> resp = verifyCode(fromIp1, KNOWN, "000000");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(message(resp)).isEqualTo(INVALID);
        assertThat(token.getFailedAttempts()).isEqualTo(1);
    }

    @Test
    void anEmailWithNoAccountIsAnsweredLikeAWrongCodeAndNoOtpRowIsTouched() {
        ResponseEntity<?> resp = verifyCode(fromIp1, UNKNOWN, "123456");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(message(resp)).isEqualTo(INVALID);
        verifyNoInteractions(otpTokens);
    }

    @Test
    void aRegisteredEmailThatNeverAskedForACodeSaysTheSameThing() {
        when(otpTokens.findTopByEmailOrderByCreatedAtDesc(KNOWN)).thenReturn(Optional.empty());

        ResponseEntity<?> resp = verifyCode(fromIp1, KNOWN, "123456");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(message(resp)).isEqualTo(INVALID);
    }

    @Test
    void anExpiredCodeAndAUsedCodeSayTheSameThingAsAWrongOne() {
        hasOtp(otp("123456", LocalDateTime.now().minusMinutes(11)));
        ResponseEntity<?> expired = verifyCode(fromIp1, KNOWN, "123456");

        OtpToken used = otp("123456", LocalDateTime.now());
        used.setUsed(true);
        hasOtp(used);
        ResponseEntity<?> alreadyUsed = verifyCode(fromIp2, KNOWN, "123456");

        assertThat(expired.getStatusCode().value()).isEqualTo(400);
        assertThat(message(expired)).isEqualTo(INVALID);          // used to say "OTP has expired"
        assertThat(message(alreadyUsed)).isEqualTo(INVALID);      // used to say "OTP has already been used"
    }

    // ── The lockout: identical for real and invented emails ──────────────────

    /** Five wrong codes: the first four are ordinary refusals, the fifth announces the lock (API-BUG-04). */
    private void failFiveTimes(HttpServletRequest from, String email) {
        for (int i = 1; i <= 5; i++) {
            ResponseEntity<?> resp = verifyCode(from, email, "00000" + i);
            assertThat(resp.getStatusCode().value()).as("attempt " + i + " for " + email).isEqualTo(i < 5 ? 400 : 429);
        }
    }

    @Test
    void theFifthWrongCodeLocks_andTheRightCodeIsRefusedAfterIt_forARealAccount() {
        hasOtp(otp("123456", LocalDateTime.now()));
        failFiveTimes(fromIp1, KNOWN);

        ResponseEntity<?> sixth = verifyCode(fromIp1, KNOWN, "123456");     // even the RIGHT code is refused now

        assertThat(sixth.getStatusCode().value()).isEqualTo(429);
    }

    @Test
    void theFifthWrongCodeLocks_forAnInventedEmailToo() {
        failFiveTimes(fromIp1, UNKNOWN);

        ResponseEntity<?> sixth = verifyCode(fromIp1, UNKNOWN, "123456");

        assertThat(sixth.getStatusCode().value()).isEqualTo(429);
    }

    @Test
    void aRealAndAnInventedEmailAreIndistinguishableThroughTheWholeSequence() {
        hasOtp(otp("123456", LocalDateTime.now()));

        for (int i = 1; i <= 7; i++) {
            ResponseEntity<?> real = verifyCode(fromIp1, KNOWN, "00000" + i);
            ResponseEntity<?> invented = verifyCode(fromIp1, UNKNOWN, "00000" + i);
            assertThat(real.getStatusCode()).as("status on attempt " + i).isEqualTo(invented.getStatusCode());
            assertThat(real.getBody()).as("body on attempt " + i).isEqualTo(invented.getBody());
        }
    }

    @Test
    void aSecondAddressSeesTheSameThingForRealAndInventedEmails_evenAfterTheCodeHitsItsOwnLimit() {
        // Five wrong guesses from address 1 exhaust the stored code's own counter. That must not show
        // up as a different answer to address 2 (it used to be a 429 for real accounts only).
        hasOtp(otp("123456", LocalDateTime.now()));
        failFiveTimes(fromIp1, KNOWN);

        ResponseEntity<?> real = verifyCode(fromIp2, KNOWN, "000009");
        ResponseEntity<?> invented = verifyCode(fromIp2, UNKNOWN, "000009");

        assertThat(real.getStatusCode().value()).isEqualTo(400);
        assertThat(real.getStatusCode()).isEqualTo(invented.getStatusCode());
        assertThat(real.getBody()).isEqualTo(invented.getBody());
    }

    @Test
    void aCodeThatHitsItsOwnLimitRefusesEvenTheRightCodeFromAnotherAddress_silently() {
        hasOtp(otp("123456", LocalDateTime.now()));
        failFiveTimes(fromIp1, KNOWN);

        ResponseEntity<?> resp = verifyCode(fromIp2, KNOWN, "123456");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(message(resp)).isEqualTo(INVALID);
    }

    @Test
    void theLockoutIsPerAddressAndPerEmail() {
        failFiveTimes(fromIp1, UNKNOWN);

        assertThat(verifyCode(fromIp1, UNKNOWN, "1").getStatusCode().value()).isEqualTo(429);
        assertThat(verifyCode(fromIp2, UNKNOWN, "1").getStatusCode().value()).as("another address").isEqualTo(400);
        assertThat(verifyCode(fromIp1, "other@oryfolks.com", "1").getStatusCode().value()).as("another email").isEqualTo(400);
    }

    @Test
    void askingForANewCodeGivesTheCallerAFreshCount_forRealAndInventedEmailsAlike() {
        hasOtp(otp("123456", LocalDateTime.now()));
        failFiveTimes(fromIp1, KNOWN);
        failFiveTimes(fromIp1, UNKNOWN);
        assertThat(verifyCode(fromIp1, KNOWN, "1").getStatusCode().value()).isEqualTo(429);
        assertThat(verifyCode(fromIp1, UNKNOWN, "1").getStatusCode().value()).isEqualTo(429);

        ctrl.forgotPassword(Map.of("email", KNOWN), fromIp1);
        ctrl.forgotPassword(Map.of("email", UNKNOWN), fromIp1);

        assertThat(verifyCode(fromIp1, KNOWN, "2").getStatusCode().value()).isEqualTo(400);
        assertThat(verifyCode(fromIp1, UNKNOWN, "2").getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void theLockoutMessageIsTheSameForRealAndInventedEmails() {
        hasOtp(otp("123456", LocalDateTime.now()));
        failFiveTimes(fromIp1, KNOWN);
        failFiveTimes(fromIp1, UNKNOWN);

        assertThat(verifyCode(fromIp1, KNOWN, "1").getBody()).isEqualTo(verifyCode(fromIp1, UNKNOWN, "1").getBody());
        assertThat(message(verifyCode(fromIp1, KNOWN, "1"))).contains("Too many attempts");
    }

    @Test
    void resetPasswordAttemptsAreCountedTowardsTheSameLockout() {
        for (int i = 1; i <= 5; i++) {
            assertThat(reset(fromIp1, UNKNOWN, "00000" + i).getStatusCode().value()).isEqualTo(i < 5 ? 400 : 429);
        }
        assertThat(reset(fromIp1, UNKNOWN, "123456").getStatusCode().value()).isEqualTo(429);
        assertThat(verifyCode(fromIp1, UNKNOWN, "123456").getStatusCode().value()).as("shared with verify-reset-code").isEqualTo(429);
    }

    @Test
    void aRefusedAttemptOnTheLimitIsRefusedBeforeAnyCodeIsLookedAt() {
        failFiveTimes(fromIp1, UNKNOWN);
        org.mockito.Mockito.clearInvocations(otpTokens, authService);

        verifyCode(fromIp1, UNKNOWN, "123456");

        verifyNoInteractions(otpTokens, authService);
    }

    // ── POST /reset-password ─────────────────────────────────────────────────

    @Test
    void theRightCodeAndAStrongPasswordResetsAndConsumesTheCode() {
        OtpToken token = otp("123456", LocalDateTime.now());
        hasOtp(token);

        ResponseEntity<?> resp = ctrl.resetPassword(
                Map.of("email", " " + KNOWN + " ", "otp", "123456", "newPassword", "N3w!Passw0rd"), fromIp1);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(token.isUsed()).isTrue();
        verify(authService).resetPassword(KNOWN, "N3w!Passw0rd");
    }

    @Test
    void aSuccessfulResetClearsTheCallersCount() {
        OtpToken token = otp("123456", LocalDateTime.now());
        hasOtp(token);
        for (int i = 1; i <= 4; i++) verifyCode(fromIp1, KNOWN, "00000" + i);       // four typos along the way

        assertThat(reset(fromIp1, KNOWN, "123456").getStatusCode().value()).isEqualTo(200);

        // The count is gone: five fresh failures are needed to lock again.
        failFiveTimes(fromIp1, KNOWN);
    }

    @Test
    void aCodeCanOnlyBeUsedOnce() {
        OtpToken token = otp("123456", LocalDateTime.now());
        hasOtp(token);
        reset(fromIp1, KNOWN, "123456");

        ResponseEntity<?> second = reset(fromIp1, KNOWN, "123456");

        assertThat(second.getStatusCode().value()).isEqualTo(400);
        verify(authService).resetPassword(anyString(), anyString());      // exactly once
    }

    @Test
    void aWrongCodeNeverChangesThePassword() {
        hasOtp(otp("123456", LocalDateTime.now()));

        ResponseEntity<?> resp = reset(fromIp1, KNOWN, "000000");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        verify(authService, never()).resetPassword(anyString(), anyString());
    }

    @Test
    void aResetForAnEmailWithNoAccountNeverTouchesOrConsumesASignupCode() {
        ResponseEntity<?> resp = reset(fromIp1, UNKNOWN, "123456");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(message(resp)).isEqualTo(INVALID);
        verifyNoInteractions(otpTokens);
        verify(authService, never()).resetPassword(anyString(), anyString());
    }

    @Test
    void aWeakPasswordIsRefusedBeforeTheCodeIsLookedAtAndDoesNotCountAsAFailedGuess() {
        for (int i = 0; i < 8; i++) {
            ResponseEntity<?> resp = ctrl.resetPassword(
                    Map.of("email", KNOWN, "otp", "123456", "newPassword", "weak"), fromIp1);
            assertThat(resp.getStatusCode().value()).isEqualTo(400);
        }
        verifyNoInteractions(otpTokens);          // so a typo in the password does not burn the code
        assertThat(verifyCode(fromIp1, UNKNOWN, "1").getStatusCode().value()).isEqualTo(400);   // and nothing is locked
    }
}
