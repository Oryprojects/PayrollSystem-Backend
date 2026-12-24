package com.ofps.controller;

import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.security.LoginRateLimiter;
import com.ofps.service.TwoFactorService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Turning two-factor sign-in off and replacing backup codes both ask for the password again, so
 * both are guessable and both count tries. Wired to the real limiter.
 */
class TwoFactorControllerRateLimitTest {

    private final Principal principal = () -> "jdoe";
    private TwoFactorController controller;
    private TwoFactorService twoFactor;
    private HttpServletRequest http;
    private User user;

    @BeforeEach
    void setUp() {
        UserRepository users = mock(UserRepository.class);
        twoFactor = mock(TwoFactorService.class);
        http = mock(HttpServletRequest.class);
        when(http.getRemoteAddr()).thenReturn("10.0.0.7");
        user = new User();
        user.setId(42L);
        user.setUsername("jdoe");
        user.setRole(Role.EMPLOYEE);
        when(users.findByUsernameIgnoreCase("jdoe")).thenReturn(Optional.of(user));

        controller = new TwoFactorController();
        ReflectionTestUtils.setField(controller, "userRepository", users);
        ReflectionTestUtils.setField(controller, "twoFactorService", twoFactor);
        ReflectionTestUtils.setField(controller, "loginRateLimiter", new LoginRateLimiter());
    }

    private int disable(String password) {
        return controller.disable(Map.of("password", password), principal, http).getStatusCode().value();
    }

    private int regenerate(String password) {
        return controller.regenerateBackupCodes(Map.of("password", password), principal, http).getStatusCode().value();
    }

    @Test
    @DisplayName("five wrong passwords across both actions, then even the right one is refused")
    void wrongPasswordsLockBothActions() {
        doThrow(new IllegalArgumentException("Incorrect password")).when(twoFactor).disable(user, "wrong");
        when(twoFactor.regenerateBackupCodes(user, "wrong")).thenThrow(new IllegalArgumentException("Incorrect password"));

        for (int i = 0; i < 3; i++) assertThat(disable("wrong")).isEqualTo(400);
        for (int i = 0; i < 2; i++) assertThat(regenerate("wrong")).isEqualTo(400);

        assertThat(disable("right")).isEqualTo(429);
        assertThat(regenerate("right")).isEqualTo(429);
        verify(twoFactor, times(3)).disable(any(), any());
    }

    @Test
    @DisplayName("the right password clears the count")
    void successClearsTheCount() {
        doThrow(new IllegalArgumentException("Incorrect password")).when(twoFactor).disable(user, "wrong");
        when(twoFactor.regenerateBackupCodes(user, "right")).thenReturn(List.of("aaaa-bbbb"));

        for (int i = 0; i < 4; i++) disable("wrong");
        assertThat(regenerate("right")).isEqualTo(200);

        for (int i = 0; i < 5; i++) assertThat(disable("wrong")).as("fresh count").isEqualTo(400);
    }

    @Test
    @DisplayName("a server fault is not counted as a wrong password")
    void serverFaultsAreNotCounted() {
        doThrow(new UnsupportedOperationException("database away")).when(twoFactor).disable(user, "right");

        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> disable("right")).isInstanceOf(UnsupportedOperationException.class);
        }
    }
}
