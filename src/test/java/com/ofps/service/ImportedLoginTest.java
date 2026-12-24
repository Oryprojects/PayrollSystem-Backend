package com.ofps.service;

import com.ofps.model.AllowedEmail;
import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.AllowedEmailRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The bulk upload gives a new employee the login Add Employee gives: same account, same welcome email, no password shown. */
@ExtendWith(MockitoExtension.class)
class ImportedLoginTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private EmailService emailService;
    @Mock private AllowedEmailRepository allowedEmailRepository;

    @InjectMocks private EmployeeService employeeService;

    private Employee emp;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(employeeService, "systemRoleResolver", new SystemRoleResolver());
        emp = new Employee();
        emp.setEmployeeId("EMP-BULK-001");
        emp.setName("Bulk Person");
        emp.setEmail("bulk.person@oryfolks.com");
        emp.setDepartment("Finance");
        emp.setDesignation("Accountant");
        lenient().when(passwordEncoder.encode(anyString())).thenReturn("$hash");
    }

    @Test
    void aNewEmployeeGetsAnAccountThatMustChangeItsPasswordAndTheWelcomeEmail() {
        when(userRepository.findByEmailIgnoreCase("bulk.person@oryfolks.com")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());

        EmployeeService.ImportedLogin login = employeeService.createLoginForImported(emp);

        assertThat(login.status()).isEqualTo(EmployeeService.ProvisionStatus.CREATED);
        assertThat(login.username()).isEqualTo("bulk.person");
        assertThat(login.mailSent()).isTrue();
        ArgumentCaptor<User> account = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(account.capture());
        assertThat(account.getValue().isMustChangePassword()).isTrue();
        assertThat(account.getValue().getRole()).isEqualTo(Role.EMPLOYEE);
        assertThat(account.getValue().getPassword()).isEqualTo("$hash");
        verify(emailService).sendWelcomeCredentials(eq("bulk.person@oryfolks.com"), eq("Bulk Person"), eq("bulk.person"), anyString());
        verify(allowedEmailRepository).save(any(AllowedEmail.class));   // whitelisted, as Add Employee does
    }

    @Test
    void aFailedWelcomeEmailIsReportedAndTheAccountIsKept() {
        when(userRepository.findByEmailIgnoreCase("bulk.person@oryfolks.com")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        doThrow(new RuntimeException("SMTP down")).when(emailService)
                .sendWelcomeCredentials(anyString(), anyString(), anyString(), anyString());

        EmployeeService.ImportedLogin login = employeeService.createLoginForImported(emp);

        assertThat(login.status()).isEqualTo(EmployeeService.ProvisionStatus.CREATED);
        assertThat(login.mailSent()).isFalse();
        assertThat(login.message()).contains("could not be delivered").contains("SMTP down");
        verify(userRepository).save(any(User.class));
    }

    @Test
    void anEmailThatAlreadySignsInIsLinkedAndNoPasswordIsSent() {
        User existing = new User();
        existing.setUsername("bulk.person");
        existing.setEmail("bulk.person@oryfolks.com");
        existing.setRole(Role.EMPLOYEE);
        when(userRepository.findByEmailIgnoreCase("bulk.person@oryfolks.com")).thenReturn(Optional.of(existing));

        EmployeeService.ImportedLogin login = employeeService.createLoginForImported(emp);

        assertThat(login.status()).isEqualTo(EmployeeService.ProvisionStatus.LINKED_EXISTING);
        assertThat(login.mailSent()).isFalse();
        verify(emailService, never()).sendWelcomeCredentials(anyString(), anyString(), anyString(), anyString());
        verify(passwordEncoder, never()).encode(anyString());
    }

    @Test
    void noEmailNoLogin() {
        emp.setEmail(null);

        EmployeeService.ImportedLogin login = employeeService.createLoginForImported(emp);

        assertThat(login.status()).isEqualTo(EmployeeService.ProvisionStatus.NO_EMAIL);
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void theFormsEmailRule() {
        assertThat(EmployeeService.isValidEmail("a.person@oryfolks.com")).isTrue();
        assertThat(EmployeeService.isValidEmail("A.Person@oryfolks.com")).isFalse();
        assertThat(EmployeeService.isValidEmail("a.person@gmail.com")).isFalse();
        assertThat(EmployeeService.isValidEmail("not an email")).isFalse();
        assertThat(EmployeeService.isValidEmail(null)).isFalse();
    }
}
