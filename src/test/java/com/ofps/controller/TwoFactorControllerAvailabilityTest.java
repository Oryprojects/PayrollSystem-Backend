package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.security.LoginRateLimiter;
import com.ofps.service.TwoFactorService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** With two-factor authentication switched off (TWO_FACTOR_ENABLED not true), nobody can enrol. */
@ExtendWith(MockitoExtension.class)
class TwoFactorControllerAvailabilityTest {

    @Mock private UserRepository userRepository;
    @Mock private TwoFactorService twoFactorService;
    @Mock private LoginRateLimiter loginRateLimiter;

    @InjectMocks private TwoFactorController controller;

    private final Principal principal = () -> "jdoe";
    private User user;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setId(42L);
        user.setUsername("jdoe");
        user.setRole(Role.EMPLOYEE);
    }

    private void switchOff() {
        ReflectionTestUtils.setField(controller, "available", false);
    }

    @Test
    @DisplayName("off: /status says available=false, and still reports an earlier enrolment truthfully")
    void statusReportsUnavailable() {
        switchOff();
        user.setTwoFactorEnabled(true);
        when(userRepository.findByUsernameIgnoreCase("jdoe")).thenReturn(Optional.of(user));

        ResponseEntity<ApiResponse<Map<String, Boolean>>> r = controller.status(principal);

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(r.getBody().getData()).containsEntry("available", false).containsEntry("enabled", true);
    }

    @Test
    @DisplayName("on: /status says available=true")
    void statusReportsAvailableWhenOn() {
        when(userRepository.findByUsernameIgnoreCase("jdoe")).thenReturn(Optional.of(user));

        ResponseEntity<ApiResponse<Map<String, Boolean>>> r = controller.status(principal);

        assertThat(r.getBody().getData()).containsEntry("available", true).containsEntry("enabled", false);
    }

    @Test
    @DisplayName("off: setup is refused and never reaches the service (which needs the key)")
    void setupRefused() {
        switchOff();

        ResponseEntity<ApiResponse<?>> r = controller.setup(principal);

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(r.getBody().getMessage()).contains("switched off");
        verifyNoInteractions(twoFactorService);
    }

    @Test
    @DisplayName("off: confirm is refused")
    void confirmRefused() {
        switchOff();

        ResponseEntity<ApiResponse<?>> r = controller.confirm(Map.of("code", "123456"), principal);

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(twoFactorService, never()).confirmSetup(any(), any());
    }

    @Test
    @DisplayName("off: regenerating backup codes is refused")
    void regenerateRefused() {
        switchOff();

        ResponseEntity<ApiResponse<?>> r = controller.regenerateBackupCodes(
                Map.of("password", "pw"), principal, mock(HttpServletRequest.class));

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(twoFactorService, never()).regenerateBackupCodes(any(), any());
    }
}
