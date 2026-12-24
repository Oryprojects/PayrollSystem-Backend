package com.ofps.service;

import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.security.TokenRevocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What a completed forgot-password reset must do to the account beyond changing the hash:
 * clear a temporary-password flag (they just chose their own), and sign out every session that
 * existed on the old password. (Notice e-mail behaviour is covered in PasswordChangeNotificationTest.)
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceResetPasswordTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private EmailService emailService;
    @Mock private TokenRevocationService tokenRevocationService;

    @InjectMocks private AuthService authService;

    private User user;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setUsername("jdoe");
        user.setEmail("jdoe@oryfolks.com");
        user.setPassword("$old-hash");
    }

    @Test
    @DisplayName("an admin-issued temporary password no longer applies after the user chose their own")
    void clearsTheTemporaryPasswordFlag() {
        user.setMustChangePassword(true);
        when(userRepository.findByEmailIgnoreCase("jdoe@oryfolks.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.encode("N3w!Passw0rd")).thenReturn("$new-hash");

        authService.resetPassword("jdoe@oryfolks.com", "N3w!Passw0rd");

        assertThat(user.isMustChangePassword()).isFalse();
        assertThat(user.getPassword()).isEqualTo("$new-hash");
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("every session open before the reset is signed out")
    void revokesExistingSessions() {
        when(userRepository.findByEmailIgnoreCase("jdoe@oryfolks.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.encode("N3w!Passw0rd")).thenReturn("$new-hash");

        authService.resetPassword("jdoe@oryfolks.com", "N3w!Passw0rd");

        verify(tokenRevocationService).revokeAllForUser("jdoe");
    }

    @Test
    @DisplayName("an unknown email changes nothing and revokes nothing")
    void unknownEmailRevokesNothing() {
        when(userRepository.findByEmailIgnoreCase("ghost@oryfolks.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.resetPassword("ghost@oryfolks.com", "N3w!Passw0rd"))
                .hasMessageContaining("User not found");

        verify(tokenRevocationService, never()).revokeAllForUser(anyString());
    }

    @Test
    @DisplayName("a mail outage on the notice does not stop the sessions being revoked")
    void mailOutageDoesNotSkipRevocation() {
        when(userRepository.findByEmailIgnoreCase("jdoe@oryfolks.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.encode("N3w!Passw0rd")).thenReturn("$new-hash");
        doThrow(new RuntimeException("SMTP down")).when(emailService).sendPasswordChangedNotice(anyString(), anyString());

        authService.resetPassword("jdoe@oryfolks.com", "N3w!Passw0rd");

        verify(tokenRevocationService).revokeAllForUser("jdoe");
    }

    @Test
    @DisplayName("end to end with the real revocation list: old tokens die, a token issued afterwards lives")
    void realRevocationListEndToEnd() {
        TokenRevocationService real = new TokenRevocationService();
        ReflectionTestUtils.setField(authService, "tokenRevocationService", real);
        when(userRepository.findByEmailIgnoreCase("jdoe@oryfolks.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.encode("N3w!Passw0rd")).thenReturn("$new-hash");

        authService.resetPassword("jdoe@oryfolks.com", "N3w!Passw0rd");

        Date issuedBefore = new Date(System.currentTimeMillis() - 60_000);
        Date issuedAfter = new Date(System.currentTimeMillis() + 2_000);
        assertThat(real.isRevoked("jti-old", "jdoe", issuedBefore)).isTrue();
        assertThat(real.isRevoked("jti-new", "jdoe", issuedAfter)).isFalse();
        assertThat(real.isRevoked("jti-other", "someone-else", issuedBefore)).isFalse();
    }
}
