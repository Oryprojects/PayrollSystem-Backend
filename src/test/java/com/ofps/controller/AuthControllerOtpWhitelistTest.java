package com.ofps.controller;

import com.ofps.model.OtpToken;
import com.ofps.repository.OtpTokenRepository;
import com.ofps.service.AuthService;
import com.ofps.service.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * /send-otp and /verify-otp are public. Only the browser checked the whitelist, so anyone
 * calling the API directly could make this system email a verification code to ANY address.
 * Both endpoints now check it server-side, before sending or consuming anything.
 *
 * Also pins that reset-password uses the SAME password policy as signup/change-password
 * (its own copy had no lowercase rule).
 */
class AuthControllerOtpWhitelistTest {

    private AuthController ctrl;
    private AuthService authService;
    private OtpTokenRepository otpTokens;
    private EmailService emailService;

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        otpTokens = mock(OtpTokenRepository.class);
        emailService = mock(EmailService.class);
        ctrl = new AuthController();
        ReflectionTestUtils.setField(ctrl, "authService", authService);
        ReflectionTestUtils.setField(ctrl, "otpTokenRepository", otpTokens);
        ReflectionTestUtils.setField(ctrl, "emailService", emailService);
    }

    // ── /send-otp ────────────────────────────────────────────────────────────

    @Test
    void sendOtpToANonWhitelistedAddressIsRefusedAndNothingIsSent() {
        when(authService.isEmailWhitelisted("stranger@example.com")).thenReturn(false);

        ResponseEntity<?> resp = ctrl.sendOtp(Map.of("email", "stranger@example.com"));

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(((Map<?, ?>) resp.getBody()).get("message").toString()).contains("not authorized to register");
        verifyNoInteractions(otpTokens, emailService);
    }

    @Test
    void sendOtpToAWhitelistedAddressStillWorks() {
        when(authService.isEmailWhitelisted("asha@oryfolks.com")).thenReturn(true);

        ResponseEntity<?> resp = ctrl.sendOtp(Map.of("email", "asha@oryfolks.com"));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(otpTokens).save(any(OtpToken.class));
        verify(emailService).sendOtpEmail(org.mockito.ArgumentMatchers.eq("asha@oryfolks.com"), anyString());
    }

    @Test
    void sendOtpChecksTheTrimmedAddress() {
        when(authService.isEmailWhitelisted("asha@oryfolks.com")).thenReturn(true);

        ResponseEntity<?> resp = ctrl.sendOtp(Map.of("email", "  asha@oryfolks.com  "));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void sendOtpWithNoEmailIsStillABadRequest() {
        ResponseEntity<?> resp = ctrl.sendOtp(Map.of("email", "   "));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(otpTokens, emailService);
    }

    // ── /verify-otp ──────────────────────────────────────────────────────────

    private OtpToken validOtp(String code) {
        OtpToken t = new OtpToken();
        t.setEmail("asha@oryfolks.com");
        t.setOtp(code);
        t.setCreatedAt(LocalDateTime.now());
        t.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        return t;
    }

    @Test
    void verifyOtpForANonWhitelistedAddressIsRefusedBeforeTouchingAnyCode() {
        when(authService.isEmailWhitelisted("stranger@example.com")).thenReturn(false);

        ResponseEntity<?> resp = ctrl.verifyOtp(Map.of("email", "stranger@example.com", "otp", "123456"));

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(otpTokens);
    }

    @Test
    void verifyOtpForAWhitelistedAddressStillConsumesTheCode() {
        when(authService.isEmailWhitelisted("asha@oryfolks.com")).thenReturn(true);
        OtpToken token = validOtp("123456");
        when(otpTokens.findTopByEmailOrderByCreatedAtDesc("asha@oryfolks.com")).thenReturn(Optional.of(token));
        OtpTries.on(otpTokens, token);

        ResponseEntity<?> resp = ctrl.verifyOtp(Map.of("email", "asha@oryfolks.com", "otp", "123456"));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(token.isUsed()).isTrue();
    }

    @Test
    void aWrongCodeIsStillRejected() {
        when(authService.isEmailWhitelisted("asha@oryfolks.com")).thenReturn(true);
        OtpToken token = validOtp("123456");
        when(otpTokens.findTopByEmailOrderByCreatedAtDesc("asha@oryfolks.com")).thenReturn(Optional.of(token));
        OtpTries.on(otpTokens, token);

        ResponseEntity<?> resp = ctrl.verifyOtp(Map.of("email", "asha@oryfolks.com", "otp", "000000"));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(token.isUsed()).isFalse();
    }

    // ── /reset-password uses the one password policy ─────────────────────────

    @Test
    void resetPasswordRefusesAPasswordWithNoLowercaseLetterAndDoesNotBurnTheCode() {
        // "PASSWORD1!" was accepted here before — change-password and the form's checklist refuse it.
        jakarta.servlet.http.HttpServletRequest http = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(http.getRemoteAddr()).thenReturn("10.0.0.1");

        ResponseEntity<?> resp = ctrl.resetPassword(Map.of(
                "email", "asha@oryfolks.com", "otp", "123456", "newPassword", "PASSWORD1!"), http);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(((Map<?, ?>) resp.getBody()).get("message").toString()).contains("lowercase");
        verifyNoInteractions(otpTokens);                       // the code was never even looked at
        verify(authService, never()).resetPassword(anyString(), anyString());
    }
}
