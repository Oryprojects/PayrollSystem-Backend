package com.ofps.service;

import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A password change must always be followed by a "your password was changed"
 * notice to the account's email — and only ever AFTER the change succeeded.
 *
 * <p>Why: the notice is the one signal an account owner gets when someone else
 * changes their password. It must fire on both write paths (signed-in change and
 * OTP reset), must NOT fire when the change is refused, and a mail outage must
 * never turn a successful password change into an error.
 */
@ExtendWith(MockitoExtension.class)
class PasswordChangeNotificationTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private EmailService emailService;

    @InjectMocks private AuthService authService;

    private User user;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setUsername("jdoe");
        user.setEmail("jdoe@oryfolks.com");
        user.setPassword("$old-hash");
    }

    // ── Reset path (forgot password) ─────────────────────────────────────────

    @Test
    @DisplayName("OTP reset sends the notice to the account email")
    void resetPasswordSendsNotice() {
        when(userRepository.findByEmailIgnoreCase("jdoe@oryfolks.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.encode("N3w@Password")).thenReturn("$new-hash");

        authService.resetPassword("jdoe@oryfolks.com", "N3w@Password");

        verify(userRepository).save(user);
        verify(emailService).sendPasswordChangedNotice(eq("jdoe@oryfolks.com"), contains("Forgot Password"));
    }

    @Test
    @DisplayName("unknown email: no save, no notice")
    void resetPasswordUnknownEmailSendsNothing() {
        when(userRepository.findByEmailIgnoreCase("ghost@oryfolks.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.resetPassword("ghost@oryfolks.com", "N3w@Password"))
                .hasMessageContaining("User not found");

        verify(emailService, never()).sendPasswordChangedNotice(anyString(), anyString());
    }

    // ── Signed-in change path ────────────────────────────────────────────────

    @Test
    @DisplayName("signed-in change sends the notice after the save")
    void changePasswordSendsNotice() {
        when(userRepository.findByUsernameIgnoreCase("jdoe")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("old-pass", "$old-hash")).thenReturn(true);
        when(passwordEncoder.matches("N3w@Password", "$old-hash")).thenReturn(false);
        when(passwordEncoder.encode("N3w@Password")).thenReturn("$new-hash");

        authService.changePasswordForPrincipal("jdoe", "old-pass", "N3w@Password");

        verify(userRepository).save(user);
        verify(emailService).sendPasswordChangedNotice(eq("jdoe@oryfolks.com"), contains("Change Password"));
    }

    @Test
    @DisplayName("wrong current password: change refused, no notice")
    void wrongCurrentPasswordSendsNothing() {
        when(userRepository.findByUsernameIgnoreCase("jdoe")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("wrong-pass", "$old-hash")).thenReturn(false);

        assertThatThrownBy(() -> authService.changePasswordForPrincipal("jdoe", "wrong-pass", "N3w@Password"))
                .hasMessageContaining("Current password is incorrect");

        verify(userRepository, never()).save(user);
        verify(emailService, never()).sendPasswordChangedNotice(anyString(), anyString());
    }

    @Test
    @DisplayName("weak new password: change refused, no notice")
    void weakNewPasswordSendsNothing() {
        when(userRepository.findByUsernameIgnoreCase("jdoe")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("old-pass", "$old-hash")).thenReturn(true);

        assertThatThrownBy(() -> authService.changePasswordForPrincipal("jdoe", "old-pass", "weak"))
                .hasMessageContaining("at least 8 characters");

        verify(userRepository, never()).save(user);
        verify(emailService, never()).sendPasswordChangedNotice(anyString(), anyString());
    }

    // ── Mail outage must never fail the operation ────────────────────────────

    @Test
    @DisplayName("SMTP outage: password still changes, no exception escapes")
    void mailFailureDoesNotFailTheChange() {
        when(userRepository.findByEmailIgnoreCase("jdoe@oryfolks.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.encode("N3w@Password")).thenReturn("$new-hash");
        doThrow(new RuntimeException("SMTP down"))
                .when(emailService).sendPasswordChangedNotice(anyString(), anyString());

        assertThatCode(() -> authService.resetPassword("jdoe@oryfolks.com", "N3w@Password"))
                .doesNotThrowAnyException();

        verify(userRepository).save(user);
        assertThat(user.getPassword()).isEqualTo("$new-hash");
    }
}
