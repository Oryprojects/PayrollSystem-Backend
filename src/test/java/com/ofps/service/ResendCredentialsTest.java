package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reset &amp; Resend Credentials — the recovery path for a lost/failed welcome mail.
 * The rules under test: it is a genuine reset (new hash, must_change_password
 * re-armed), and the temp password is disclosed to the admin ONLY when the mail
 * could not be delivered — the same policy the create path uses.
 */
@ExtendWith(MockitoExtension.class)
class ResendCredentialsTest {

    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private EmailService emailService;
    @Mock private com.ofps.security.TokenRevocationService tokenRevocationService;

    @InjectMocks private EmployeeService employeeService;

    private Employee emp;
    private User account;

    @BeforeEach
    void setUp() {
        emp = new Employee();
        emp.setName("Jane Doe");
        emp.setEmail("jane@oryfolks.com");

        account = new User();
        account.setUsername("jane");
        account.setEmail("jane@oryfolks.com");
        account.setPassword("$old-hash");
        account.setMustChangePassword(false);
    }

    @Test
    @DisplayName("happy path: new hash, must_change_password re-armed, mail sent, no password in response")
    void resetAndMailSucceeds() {
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));
        when(userRepository.findByEmailIgnoreCase("jane@oryfolks.com")).thenReturn(Optional.of(account));
        when(passwordEncoder.encode(anyString())).thenReturn("$new-hash");

        Map<String, Object> out = employeeService.resetAndResendCredentials(1L);

        assertThat(account.getPassword()).isEqualTo("$new-hash");
        assertThat(account.isMustChangePassword()).isTrue();
        verify(userRepository).save(account);
        verify(tokenRevocationService).revokeAllForUser("jane");   // sign-ins made with the old password end
        verify(emailService).sendWelcomeCredentials(
                eq("jane@oryfolks.com"), eq("Jane Doe"), eq("jane"), anyString());

        assertThat(out.get("mailSent")).isEqualTo(true);
        assertThat(out.get("username")).isEqualTo("jane");
        assertThat(out).as("mail delivered → the password lives only in the inbox")
                .doesNotContainKey("tempPassword");
    }

    @Test
    @DisplayName("mail failure: password is still reset, and the temp password is surfaced once for manual handover")
    void mailFailureSurfacesTempPassword() {
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));
        when(userRepository.findByEmailIgnoreCase("jane@oryfolks.com")).thenReturn(Optional.of(account));
        when(passwordEncoder.encode(anyString())).thenReturn("$new-hash");
        doThrow(new RuntimeException("SMTP down")).when(emailService)
                .sendWelcomeCredentials(anyString(), anyString(), anyString(), anyString());

        Map<String, Object> out = employeeService.resetAndResendCredentials(1L);

        assertThat(account.getPassword()).isEqualTo("$new-hash");
        assertThat(out.get("mailSent")).isEqualTo(false);
        assertThat(out.get("tempPassword")).asString()
                .as("12-char generated temp password for manual handover")
                .hasSize(12);
        assertThat(out.get("message")).asString().contains("could not be delivered");
    }

    @Test
    @DisplayName("no email on file → 400 with a fix-it message")
    void noEmailRejected() {
        emp.setEmail(null);
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));

        assertThatThrownBy(() -> employeeService.resetAndResendCredentials(1L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("no email address");
    }

    @Test
    @DisplayName("unknown employee → 404")
    void unknownEmployeeRejected() {
        when(employeeRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> employeeService.resetAndResendCredentials(99L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Employee not found");
    }
}
