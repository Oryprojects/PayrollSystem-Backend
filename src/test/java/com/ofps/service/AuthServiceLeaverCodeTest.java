package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A leaver's reset code goes to their own e-mail; everyone else's to the work one (owner, 2026-12-14). */
class AuthServiceLeaverCodeTest {

    private static final String WORK = "lata.l@oryfolks.com";

    private final UserRepository users = mock(UserRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final AuthService service = new AuthService();

    @BeforeEach
    void wire() {
        ReflectionTestUtils.setField(service, "userRepository", users);
        ReflectionTestUtils.setField(service, "employeeRepository", employees);
    }

    private String codeFor(String status, String personal, Role role) {
        User u = new User();
        u.setEmail(WORK);
        u.setRole(role);
        Employee e = new Employee();
        e.setEmail(WORK);
        e.setStatus(status);
        e.setPersonalEmail(personal);
        e.setIsDeleted(false);
        when(users.findByEmailIgnoreCase(WORK)).thenReturn(Optional.of(u));
        when(employees.findByEmail(WORK)).thenReturn(Optional.of(e));
        return service.codeAddressFor(WORK);
    }

    @Test
    @DisplayName("Terminated or Absconded with a personal e-mail: the code goes there")
    void leavers() {
        assertThat(codeFor("Terminated", "lata.home@example.com", Role.EMPLOYEE)).isEqualTo("lata.home@example.com");
        assertThat(codeFor("Absconded", "lata.home@example.com", Role.EMPLOYEE)).isEqualTo("lata.home@example.com");
        assertThat(codeFor("Terminated", "lata.home@example.com", Role.HR)).isEqualTo("lata.home@example.com");
    }

    @Test
    @DisplayName("still employed, no personal e-mail, or an Admin login: the work address")
    void everyoneElse() {
        assertThat(codeFor("Active", "lata.home@example.com", Role.EMPLOYEE)).isEqualTo(WORK);
        assertThat(codeFor("Notice Period", "lata.home@example.com", Role.EMPLOYEE)).isEqualTo(WORK);
        assertThat(codeFor("Terminated", null, Role.EMPLOYEE)).isEqualTo(WORK);
        assertThat(codeFor("Terminated", "lata.home@example.com", Role.ADMIN)).isEqualTo(WORK);
    }
}
