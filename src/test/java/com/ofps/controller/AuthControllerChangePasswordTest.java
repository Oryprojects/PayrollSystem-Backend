package com.ofps.controller;

import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.security.JwtTokenProvider;
import com.ofps.service.AuthService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA gap found 2026-08-21 during Admin Profile testing: AuthController.changePassword
 * derives identity from the authenticated principal (auth.getName()), not any
 * client-supplied field — a code comment documents this was fixed because a
 * client-supplied email previously let one account probe another's password check.
 * That property had no controller-level test (only the underlying AuthService logic
 * was covered by PasswordChangeNotificationTest) — this pins it directly.
 */
class AuthControllerChangePasswordTest {

    private AuthController ctrl;
    private AuthService authService;
    private UserRepository userRepository;
    private JwtTokenProvider tokenProvider;
    private final MockHttpServletResponse http = new MockHttpServletResponse();

    private AuthController wire() {
        authService = mock(AuthService.class);
        userRepository = mock(UserRepository.class);
        tokenProvider = mock(JwtTokenProvider.class);
        User account = new User();
        account.setId(7L);
        account.setUsername("real.user");
        account.setEmail("real.user@oryfolks.com");
        account.setRole(Role.HR);
        when(userRepository.findByUsernameIgnoreCase("real.user")).thenReturn(Optional.of(account));
        when(tokenProvider.generateToken("real.user", "hr", "real.user@oryfolks.com", 7L)).thenReturn("fresh-token");
        AuthController c = new AuthController();
        ReflectionTestUtils.setField(c, "authService", authService);
        ReflectionTestUtils.setField(c, "userRepository", userRepository);
        ReflectionTestUtils.setField(c, "tokenProvider", tokenProvider);
        return c;
    }

    private Authentication authAs(String principalName) {
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn(principalName);
        return auth;
    }

    @Test
    void usesServerSideIdentity_ignoringAnyClientSuppliedEmail() {
        ctrl = wire();
        doNothing().when(authService).changePasswordForPrincipal(eq("real.user"), eq("OldPass1!"), eq("NewPass1!"));

        // The body carries a DIFFERENT identity — this must never reach AuthService.
        Map<String, String> body = Map.of(
                "email", "someone.else@oryfolks.com",
                "currentPassword", "OldPass1!",
                "newPassword", "NewPass1!");

        ResponseEntity<?> resp = ctrl.changePassword(body, authAs("real.user"), http);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        verify(authService).changePasswordForPrincipal("real.user", "OldPass1!", "NewPass1!");
        verify(authService, never()).changePasswordForPrincipal(eq("someone.else@oryfolks.com"), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void missingCurrentPassword_isRejectedWithout400CallingTheService() {
        ctrl = wire();

        ResponseEntity<?> resp = ctrl.changePassword(Map.of("newPassword", "NewPass1!"), authAs("real.user"), http);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        verify(authService, never()).changePasswordForPrincipal(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void newPasswordUnderEightChars_rejectedByFastPreFilter() {
        ctrl = wire();

        ResponseEntity<?> resp = ctrl.changePassword(
                Map.of("currentPassword", "OldPass1!", "newPassword", "short"), authAs("real.user"), http);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        verify(authService, never()).changePasswordForPrincipal(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void wrongCurrentPassword_surfacesTheServiceMessageAs400() {
        ctrl = wire();
        doThrow(new RuntimeException("Current password is incorrect"))
                .when(authService).changePasswordForPrincipal(eq("real.user"), eq("WrongPass1!"), eq("NewPass1!"));

        ResponseEntity<?> resp = ctrl.changePassword(
                Map.of("currentPassword", "WrongPass1!", "newPassword", "NewPass1!"), authAs("real.user"), http);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(((Map<?, ?>) resp.getBody()).get("message")).isEqualTo("Current password is incorrect");
        assertThat(((Map<?, ?>) resp.getBody()).containsKey("accessToken")).isFalse();
        assertThat(http.getHeader("Set-Cookie")).as("a refused change touches no sign-in").isNull();
    }

    @Test
    void theCallerStaysSignedIn_onANewTokenSentAsCookieAndInTheBody() {
        ctrl = wire();

        ResponseEntity<?> resp = ctrl.changePassword(
                Map.of("currentPassword", "OldPass1!", "newPassword", "NewPass1!"), authAs("real.user"), http);

        assertThat(((Map<?, ?>) resp.getBody()).get("accessToken")).isEqualTo("fresh-token");
        assertThat(http.getHeader("Set-Cookie")).contains("fresh-token").contains("HttpOnly");
    }

    @Test
    void ifNoNewTokenCanBeIssued_theChangeIsStillReportedAsMade() {
        ctrl = wire();
        when(userRepository.findByUsernameIgnoreCase("real.user")).thenThrow(new IllegalStateException("database away"));

        ResponseEntity<?> resp = ctrl.changePassword(
                Map.of("currentPassword", "OldPass1!", "newPassword", "NewPass1!"), authAs("real.user"), http);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(((Map<?, ?>) resp.getBody()).get("message")).isEqualTo("Password changed successfully");
        assertThat(((Map<?, ?>) resp.getBody()).containsKey("accessToken")).isFalse();
    }
}
