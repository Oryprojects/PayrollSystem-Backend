package com.ofps.service;

import com.ofps.dto.RegisterRequest;
import com.ofps.model.AllowedEmail;
import com.ofps.model.OtpToken;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.AllowedEmailRepository;
import com.ofps.repository.OtpTokenRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * POST /api/auth/signup used to check only "length >= 6", so a direct API call could create an
 * account with a password that reset-password and change-password would both refuse (the
 * signup form's own checklist was the only thing in the way). It now applies the same policy.
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceRegisterPasswordPolicyTest {

    @Mock private AllowedEmailRepository allowedEmailRepository;
    @Mock private OtpTokenRepository otpTokenRepository;
    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;

    @InjectMocks private AuthService authService;

    private RegisterRequest request(String username, String email, String password) {
        RegisterRequest r = new RegisterRequest();
        r.setUsername(username);
        r.setEmail(email);
        r.setPassword(password);
        return r;
    }

    @ParameterizedTest(name = "\"{0}\" is refused: {1}")
    @CsvSource({
            "abcdef,     at least 8 characters",      // the old minimum let this through
            "Abc1!,      at least 8 characters",
            "Password1,  special character",
            "password1!, uppercase letter",
            "PASSWORD1!, lowercase letter",
            "Password!!, digit",
    })
    void weakPasswordsAreRefusedBeforeAnythingIsLookedUp(String password, String expectedFragment) {
        assertThatThrownBy(() -> authService.registerUser(request("asha", "asha@oryfolks.com", password)))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining(expectedFragment);

        verifyNoInteractions(allowedEmailRepository, otpTokenRepository, userRepository);
    }

    @Test
    @DisplayName("a missing password is refused too")
    void nullPasswordIsRefused() {
        assertThatThrownBy(() -> authService.registerUser(request("asha", "asha@oryfolks.com", null)))
                .hasMessageContaining("at least 8 characters");
    }

    @Test
    @DisplayName("username and email are still validated first")
    void usernameAndEmailAreStillCheckedFirst() {
        assertThatThrownBy(() -> authService.registerUser(request(" ", "asha@oryfolks.com", "Str0ng!Pass")))
                .hasMessageContaining("Username is required");
        assertThatThrownBy(() -> authService.registerUser(request("asha", "not-an-email", "Str0ng!Pass")))
                .hasMessageContaining("valid email");
    }

    @Test
    @DisplayName("a strong password goes through the rest of the checks and creates an EMPLOYEE account")
    void strongPasswordCreatesTheAccount() {
        when(allowedEmailRepository.findByEmailIgnoreCase("asha@oryfolks.com")).thenReturn(Optional.of(allowed("asha@oryfolks.com")));
        OtpToken verified = new OtpToken();
        verified.setUsed(true);
        verified.setCreatedAt(LocalDateTime.now().minusMinutes(2));
        when(otpTokenRepository.findTopByEmailOrderByCreatedAtDesc("asha@oryfolks.com")).thenReturn(Optional.of(verified));
        when(userRepository.findByEmailIgnoreCase("asha@oryfolks.com")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase("asha")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("Str0ng!Pass")).thenReturn("$hashed");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        User saved = authService.registerUser(request("asha", "Asha@OryFolks.com", "Str0ng!Pass"));

        assertThat(saved.getRole()).isEqualTo(Role.EMPLOYEE);
        assertThat(saved.getEmail()).isEqualTo("asha@oryfolks.com");
        assertThat(saved.getPassword()).isEqualTo("$hashed");
    }

    @Test
    @DisplayName("email verification is still required")
    void unverifiedEmailIsStillRefused() {
        when(allowedEmailRepository.findByEmailIgnoreCase("asha@oryfolks.com")).thenReturn(Optional.of(allowed("asha@oryfolks.com")));
        when(otpTokenRepository.findTopByEmailOrderByCreatedAtDesc("asha@oryfolks.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.registerUser(request("asha", "asha@oryfolks.com", "Str0ng!Pass")))
                .hasMessageContaining("Email not verified");
        verify(userRepository, never()).save(any());
    }

    private static AllowedEmail allowed(String email) {
        AllowedEmail entry = new AllowedEmail();
        entry.setEmail(email);
        return entry;
    }
}
