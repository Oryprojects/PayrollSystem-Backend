package com.ofps.service;

import com.ofps.dto.AuthResponse;
import com.ofps.dto.LoginRequest;
import com.ofps.model.Role;
import com.ofps.model.TwoFactorChallenge;
import com.ofps.model.User;
import com.ofps.repository.TwoFactorChallengeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The 2FA gate in AuthService.authenticateUser: an account without 2FA must
 * behave EXACTLY as before (full backward compatibility — most accounts never
 * opt in), and an account with 2FA must never receive a real access token from
 * /login directly — only a short-lived, single-use challenge. See CLAUDE.md §12
 * and AuthController.verifyTwoFactorLogin, which is the only other place a real
 * token gets minted for such an account (via AuthService.issueSession).
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTwoFactorTest {

    @Mock private AuthenticationManager authenticationManager;
    @Mock private UserRepository userRepository;
    @Mock private JwtTokenProvider tokenProvider;
    @Mock private com.ofps.repository.EmployeeRepository employeeRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private TwoFactorChallengeRepository twoFactorChallengeRepository;

    @InjectMocks private AuthService authService;

    private User user;
    private LoginRequest loginRequest;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setId(42L);
        user.setUsername("jdoe");
        user.setEmail("jdoe@oryfolks.com");
        user.setPassword("$argon2id$...");
        user.setRole(Role.EMPLOYEE);

        loginRequest = new LoginRequest();
        loginRequest.setUsernameOrEmail("jdoe");
        loginRequest.setPassword("correct-horse-battery-staple");

    }

    /** Stubs shared only by tests that go through the full authenticateUser(...) path
     *  (issueSession() alone doesn't call these) — kept out of setUp() so Mockito's
     *  strict stubbing doesn't flag them as unused on the issueSession-only test. */
    private void stubSuccessfulPasswordCheck() {
        when(authenticationManager.authenticate(any())).thenReturn(mock(Authentication.class));
        when(userRepository.findByUsernameIgnoreCase("jdoe")).thenReturn(Optional.of(user));
    }

    @Test
    @DisplayName("2FA enforcement switched off: password alone issues a session, no challenge")
    void twoFactorEnforcementOffSkipsChallenge() {
        stubSuccessfulPasswordCheck();
        user.setTwoFactorEnabled(true);
        org.springframework.test.util.ReflectionTestUtils.setField(authService, "twoFactorEnforced", false);

        AuthResponse result = authService.authenticateUser(loginRequest);

        assertThat(result.isTwoFactorRequired()).isFalse();
        verify(twoFactorChallengeRepository, never()).save(any());
    }

    @Test
    @DisplayName("2FA switched off on the server (TWO_FACTOR_ENABLED): an enrolled account signs in with its password alone")
    void twoFactorSwitchedOffSkipsChallengeForEnrolledAccount() {
        stubSuccessfulPasswordCheck();
        user.setTwoFactorEnabled(true);
        org.springframework.test.util.ReflectionTestUtils.setField(authService, "twoFactorAvailable", false);

        AuthResponse result = authService.authenticateUser(loginRequest);

        assertThat(result.isTwoFactorRequired()).isFalse();
        verify(twoFactorChallengeRepository, never()).save(any());
    }

    @Test
    @DisplayName("2FA enabled: /login issues a challenge, NOT a real access token")
    void twoFactorEnabledIssuesChallengeNotToken() {
        stubSuccessfulPasswordCheck();
        user.setTwoFactorEnabled(true);

        AuthResponse result = authService.authenticateUser(loginRequest);

        assertThat(result.isTwoFactorRequired()).isTrue();
        assertThat(result.getAccessToken()).isNull();
        assertThat(result.getChallengeToken()).isNotBlank();
        assertThat(result.getUsername()).isEqualTo("jdoe");
        // Deliberately withheld until the second factor is proven.
        assertThat(result.getRole()).isNull();
        assertThat(result.getEmail()).isNull();

        verify(tokenProvider, never()).generateToken(anyString(), anyString(), anyString(), any());

        ArgumentCaptor<TwoFactorChallenge> captor = ArgumentCaptor.forClass(TwoFactorChallenge.class);
        verify(twoFactorChallengeRepository).save(captor.capture());
        TwoFactorChallenge saved = captor.getValue();
        assertThat(saved.getUser()).isEqualTo(user);
        assertThat(saved.getToken()).isEqualTo(result.getChallengeToken());
        assertThat(saved.isUsed()).isFalse();
        assertThat(saved.getExpiresAt())
                .isAfter(LocalDateTime.now().plusMinutes(4))
                .isBefore(LocalDateTime.now().plusMinutes(6));
    }

    @Test
    @DisplayName("2FA disabled: /login mints a real token exactly as before (backward compatible)")
    void twoFactorDisabledIssuesRealTokenUnchanged() {
        stubSuccessfulPasswordCheck();
        user.setTwoFactorEnabled(false);
        when(tokenProvider.generateToken("jdoe", "employee", "jdoe@oryfolks.com", 42L))
                .thenReturn("fake.jwt.token");

        AuthResponse result = authService.authenticateUser(loginRequest);

        assertThat(result.isTwoFactorRequired()).isFalse();
        assertThat(result.getChallengeToken()).isNull();
        assertThat(result.getAccessToken()).isEqualTo("fake.jwt.token");
        assertThat(result.getUsername()).isEqualTo("jdoe");
        assertThat(result.getRole()).isEqualTo("employee");

        verify(twoFactorChallengeRepository, never()).save(any());
    }

    @Test
    @DisplayName("issueSession (used by /2fa/verify-login) mints a real token and propagates mustChangePassword")
    void issueSessionPropagatesMustChangePassword() {
        user.setMustChangePassword(true);
        when(tokenProvider.generateToken("jdoe", "employee", "jdoe@oryfolks.com", 42L))
                .thenReturn("fake.jwt.token");

        AuthResponse result = authService.issueSession(user);

        assertThat(result.getAccessToken()).isEqualTo("fake.jwt.token");
        assertThat(result.isMustChangePassword()).isTrue();
    }
}
