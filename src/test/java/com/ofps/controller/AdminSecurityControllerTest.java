package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.security.LoginRateLimiter;
import com.ofps.security.TokenRevocationService;
import com.ofps.service.AuditLogService;
import com.ofps.service.EmailService;
import com.ofps.service.TwoFactorService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * An admin resetting someone else's two-factor sign-in is the most sensitive recovery action in the app
 * (it removes a protection). These tests pin every fence around it: ADMIN's own password is re-checked and
 * rate-limited, an admin cannot reset themselves, a person with no 2FA is not "reset", and a successful reset
 * erases only that person's 2FA, ends their sessions, is audited and is announced to them by e-mail.
 */
class AdminSecurityControllerTest {

    private AdminSecurityController ctrl;
    private UserRepository users;
    private TwoFactorService twoFactor;
    private PasswordEncoder encoder;
    private EmailService email;
    private AuditLogService audit;
    private LoginRateLimiter limiter;
    private TokenRevocationService revocations;
    private HttpServletRequest http;
    private Authentication auth;

    private User admin;
    private User target;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        twoFactor = mock(TwoFactorService.class);
        encoder = mock(PasswordEncoder.class);
        email = mock(EmailService.class);
        audit = mock(AuditLogService.class);
        limiter = new LoginRateLimiter();
        revocations = new TokenRevocationService();
        http = mock(HttpServletRequest.class);
        when(http.getRemoteAddr()).thenReturn("10.0.0.9");
        auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("boss");

        ctrl = new AdminSecurityController();
        ReflectionTestUtils.setField(ctrl, "userRepository", users);
        ReflectionTestUtils.setField(ctrl, "twoFactorService", twoFactor);
        ReflectionTestUtils.setField(ctrl, "passwordEncoder", encoder);
        ReflectionTestUtils.setField(ctrl, "emailService", email);
        ReflectionTestUtils.setField(ctrl, "auditLogService", audit);
        ReflectionTestUtils.setField(ctrl, "loginRateLimiter", limiter);
        ReflectionTestUtils.setField(ctrl, "tokenRevocationService", revocations);

        admin = new User();
        admin.setId(1L);
        admin.setUsername("boss");
        admin.setEmail("boss@oryfolks.com");
        admin.setPassword("$admin-hash");
        admin.setRole(Role.ADMIN);
        when(users.findByUsernameIgnoreCase("boss")).thenReturn(Optional.of(admin));
        when(encoder.matches("Boss!Pass1", "$admin-hash")).thenReturn(true);

        target = new User();
        target.setId(2L);
        target.setUsername("asha");
        target.setEmail("asha@oryfolks.com");
        target.setPassword("$asha-hash");
        target.setRole(Role.HR);
        target.setTwoFactorEnabled(true);
        target.setTwoFactorSecret("encrypted-secret");
        when(users.findByEmailIgnoreCase("asha@oryfolks.com")).thenReturn(Optional.of(target));
    }

    private ResponseEntity<ApiResponse<?>> reset(String account, String password) {
        Map<String, String> body = new HashMap<>();
        if (account != null) body.put("account", account);
        if (password != null) body.put("adminPassword", password);
        return ctrl.resetTwoFactor(body, auth, http);
    }

    private String message(ResponseEntity<ApiResponse<?>> resp) {
        return resp.getBody().getMessage();
    }

    // ── the happy path ───────────────────────────────────────────────────────

    @Test
    @DisplayName("with the admin's own password, the target's 2FA is reset")
    void resetsTheTargetsTwoFactor() {
        ResponseEntity<ApiResponse<?>> resp = reset("asha@oryfolks.com", "Boss!Pass1");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(twoFactor).resetByAdmin(target);
        assertThat(message(resp)).contains("asha@oryfolks.com");
    }

    @Test
    @DisplayName("the account can be found by email (any case, padded) or by username")
    void findsTheAccountByEmailOrUsername() {
        // The real repository matches ignoring case; the controller's job is to trim and pass the text on.
        when(users.findByEmailIgnoreCase("ASHA@oryfolks.com")).thenReturn(Optional.of(target));
        assertThat(reset("  ASHA@oryfolks.com ", "Boss!Pass1").getStatusCode().value()).isEqualTo(200);
        verify(users).findByEmailIgnoreCase("ASHA@oryfolks.com");           // trimmed, nothing else changed

        when(users.findByEmailIgnoreCase("asha")).thenReturn(Optional.empty());
        when(users.findByUsernameIgnoreCase("asha")).thenReturn(Optional.of(target));
        assertThat(reset("asha", "Boss!Pass1").getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("the person's existing sessions are ended; the admin's own are not")
    void endsTheTargetsSessionsOnly() {
        Date issuedBefore = new Date(System.currentTimeMillis() - 60_000);
        assertThat(revocations.isRevoked("t", "asha", issuedBefore)).isFalse();

        reset("asha@oryfolks.com", "Boss!Pass1");

        assertThat(revocations.isRevoked("t", "asha", issuedBefore)).isTrue();
        assertThat(revocations.isRevoked("t", "boss", issuedBefore)).isFalse();
    }

    @Test
    @DisplayName("it is audit-logged under the ADMIN's name, naming the target and never a password or secret")
    void isAuditLogged() {
        reset("asha@oryfolks.com", "Boss!Pass1");

        org.mockito.ArgumentCaptor<String> details = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(audit).log(eq("boss"), eq("TWO_FACTOR_RESET"), eq("SECURITY"), details.capture());
        assertThat(details.getValue()).contains("asha@oryfolks.com").doesNotContain("Boss!Pass1").doesNotContain("encrypted-secret");
    }

    @Test
    @DisplayName("the affected person is told by e-mail who reset it")
    void notifiesThePerson() {
        reset("asha@oryfolks.com", "Boss!Pass1");

        verify(email).sendTwoFactorResetNotice("asha@oryfolks.com", "boss");
    }

    @Test
    @DisplayName("the admin's password is never echoed back in the response")
    void neverEchoesThePassword() {
        ResponseEntity<ApiResponse<?>> resp = reset("asha@oryfolks.com", "Boss!Pass1");

        assertThat(String.valueOf(resp.getBody().getMessage()) + resp.getBody().getData()).doesNotContain("Boss!Pass1");
    }

    @Test
    @DisplayName("identity comes from the signed-in principal — a username in the body changes nothing")
    void identityIsThePrincipalNotTheBody() {
        Map<String, String> body = new HashMap<>();
        body.put("account", "asha@oryfolks.com");
        body.put("adminPassword", "Boss!Pass1");
        body.put("username", "someone-else");
        body.put("admin", "someone-else");

        ResponseEntity<ApiResponse<?>> resp = ctrl.resetTwoFactor(body, auth, http);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(audit).log(eq("boss"), anyString(), anyString(), anyString());
    }

    // ── the fences ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("a missing account or password is a 400 and touches nothing")
    void requiresBothFields() {
        assertThat(reset(null, "Boss!Pass1").getStatusCode().value()).isEqualTo(400);
        assertThat(reset("   ", "Boss!Pass1").getStatusCode().value()).isEqualTo(400);
        assertThat(reset("asha@oryfolks.com", null).getStatusCode().value()).isEqualTo(400);
        assertThat(reset("asha@oryfolks.com", "  ").getStatusCode().value()).isEqualTo(400);

        verifyNoInteractions(users, twoFactor, email, audit);
    }

    @Test
    @DisplayName("a wrong admin password is refused (400, never 401 — that would sign the admin out) and nothing is reset")
    void wrongPasswordIsRefused() {
        when(encoder.matches("nope", "$admin-hash")).thenReturn(false);

        ResponseEntity<ApiResponse<?>> resp = reset("asha@oryfolks.com", "nope");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(message(resp)).contains("password is incorrect");
        verify(twoFactor, never()).resetByAdmin(org.mockito.ArgumentMatchers.any());
        verify(email, never()).sendTwoFactorResetNotice(anyString(), anyString());
        verify(audit, never()).log(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("five wrong passwords lock further attempts (429) — even the right password is refused until it passes")
    void wrongPasswordsAreRateLimited() {
        when(encoder.matches("nope", "$admin-hash")).thenReturn(false);
        for (int i = 0; i < 5; i++) {
            assertThat(reset("asha@oryfolks.com", "nope").getStatusCode().value()).isEqualTo(400);
        }

        ResponseEntity<ApiResponse<?>> locked = reset("asha@oryfolks.com", "Boss!Pass1");

        assertThat(locked.getStatusCode().value()).isEqualTo(429);
        verify(twoFactor, never()).resetByAdmin(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("a successful reset clears the admin's failed-password count")
    void successClearsTheCount() {
        when(encoder.matches("nope", "$admin-hash")).thenReturn(false);
        for (int i = 0; i < 4; i++) reset("asha@oryfolks.com", "nope");
        assertThat(reset("asha@oryfolks.com", "Boss!Pass1").getStatusCode().value()).isEqualTo(200);

        for (int i = 0; i < 4; i++) {
            assertThat(reset("asha@oryfolks.com", "nope").getStatusCode().value()).as("still allowed").isEqualTo(400);
        }
    }

    @Test
    @DisplayName("an unknown account is a 404 and does not count as a failed password")
    void unknownAccountIsNotFound() {
        when(users.findByEmailIgnoreCase("ghost@oryfolks.com")).thenReturn(Optional.empty());
        when(users.findByUsernameIgnoreCase("ghost@oryfolks.com")).thenReturn(Optional.empty());

        for (int i = 0; i < 8; i++) {
            ResponseEntity<ApiResponse<?>> resp = reset("ghost@oryfolks.com", "Boss!Pass1");
            assertThat(resp.getStatusCode().value()).isEqualTo(404);
        }
        verify(twoFactor, never()).resetByAdmin(org.mockito.ArgumentMatchers.any());
        assertThat(reset("asha@oryfolks.com", "Boss!Pass1").getStatusCode().value()).as("not locked out").isEqualTo(200);
    }

    @Test
    @DisplayName("an admin cannot reset their OWN two-factor sign-in with this (a stolen session could otherwise strip it)")
    void cannotResetYourself() {
        admin.setTwoFactorEnabled(true);
        admin.setTwoFactorSecret("admin-secret");
        when(users.findByEmailIgnoreCase("boss@oryfolks.com")).thenReturn(Optional.of(admin));

        ResponseEntity<ApiResponse<?>> resp = reset("boss@oryfolks.com", "Boss!Pass1");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(message(resp)).contains("cannot reset your own");
        verify(twoFactor, never()).resetByAdmin(org.mockito.ArgumentMatchers.any());
        assertThat(admin.isTwoFactorEnabled()).isTrue();
    }

    @Test
    @DisplayName("someone without 2FA is told there is nothing to reset — no reset, no mail, no audit row")
    void nothingToReset() {
        target.setTwoFactorEnabled(false);
        target.setTwoFactorSecret(null);

        ResponseEntity<ApiResponse<?>> resp = reset("asha@oryfolks.com", "Boss!Pass1");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(message(resp)).contains("not turned on");
        verify(twoFactor, never()).resetByAdmin(org.mockito.ArgumentMatchers.any());
        verify(email, never()).sendTwoFactorResetNotice(anyString(), anyString());
        verify(audit, never()).log(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a half-enrolled account (secret staged, never confirmed) can still be cleaned up")
    void halfEnrolledAccountCanBeReset() {
        target.setTwoFactorEnabled(false);
        target.setTwoFactorSecret("staged-secret");

        assertThat(reset("asha@oryfolks.com", "Boss!Pass1").getStatusCode().value()).isEqualTo(200);
        verify(twoFactor).resetByAdmin(target);
    }

    @Test
    @DisplayName("another ADMIN's 2FA can be reset (that is how a sole-admin lockout is recovered by a second admin)")
    void canResetAnotherAdmin() {
        target.setRole(Role.ADMIN);

        assertThat(reset("asha@oryfolks.com", "Boss!Pass1").getStatusCode().value()).isEqualTo(200);
        verify(twoFactor).resetByAdmin(target);
    }

    @Test
    @DisplayName("no signed-in principal, or a principal with no account, is a 401 and resets nothing")
    void needsASignedInAdmin() {
        Authentication none = mock(Authentication.class);
        when(none.getName()).thenReturn(null);
        Map<String, String> body = Map.of("account", "asha@oryfolks.com", "adminPassword", "Boss!Pass1");

        assertThat(ctrl.resetTwoFactor(body, null, http).getStatusCode().value()).isEqualTo(401);
        assertThat(ctrl.resetTwoFactor(body, none, http).getStatusCode().value()).isEqualTo(401);

        when(auth.getName()).thenReturn("ghost-admin");
        when(users.findByUsernameIgnoreCase("ghost-admin")).thenReturn(Optional.empty());
        when(users.findByEmailIgnoreCase("ghost-admin")).thenReturn(Optional.empty());
        assertThat(ctrl.resetTwoFactor(body, auth, http).getStatusCode().value()).isEqualTo(401);

        verify(twoFactor, never()).resetByAdmin(org.mockito.ArgumentMatchers.any());
    }

    // ── the reset is done: side effects must never undo it ───────────────────

    @Test
    @DisplayName("if the audit write fails, the reset still stands and is reported")
    void auditFailureDoesNotUndoTheReset() {
        doThrow(new RuntimeException("audit table down")).when(audit).log(anyString(), anyString(), anyString(), anyString());

        ResponseEntity<ApiResponse<?>> resp = reset("asha@oryfolks.com", "Boss!Pass1");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(twoFactor).resetByAdmin(target);
        verify(email).sendTwoFactorResetNotice(anyString(), anyString());   // and the person is still told
    }

    @Test
    @DisplayName("if the e-mail cannot be sent, the reset still stands")
    void mailFailureDoesNotUndoTheReset() {
        doThrow(new RuntimeException("smtp down")).when(email).sendTwoFactorResetNotice(anyString(), anyString());

        ResponseEntity<ApiResponse<?>> resp = reset("asha@oryfolks.com", "Boss!Pass1");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(twoFactor).resetByAdmin(target);
        verify(audit).log(eq("boss"), eq("TWO_FACTOR_RESET"), eq("SECURITY"), contains("asha@oryfolks.com"));
    }
}
