package com.ofps.security;

import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bug found 2026-08-21 during Manager Profile testing: PUT /api/employees/{id} (the
 * save endpoint the shared ProfilePage.jsx component calls for the Personal/Employment
 * tabs) had NO method-level @PreAuthorize override — it inherited the class-level
 * HR/ADMIN-only gate, so a real MANAGER trying to save their own profile got a 403,
 * surfaced to them as a generic "Update failed. Please try again." toast with no
 * indication it was a permanent authorization gap, not a transient failure.
 *
 * Fixed by scoping MANAGER to self-only via this new isSelfById() (the PUT is keyed by
 * the numeric Employee.id, unlike isSelf()/isSelfEmployeeId's business employeeId string)
 * — deliberately NOT opened to MANAGER unrestricted, since that would let any manager
 * edit ANY employee's record by id, a worse hole than the 403 it replaces.
 */
class AuthorizationServiceIsSelfByIdTest {

    private AuthorizationService authz;
    private EmployeeRepository employeeRepository;
    private UserRepository userRepository;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        userRepository = mock(UserRepository.class);
        authz = new AuthorizationService(userRepository, employeeRepository,
                mock(PayslipRepository.class), mock(AttendanceRecordRepository.class));
    }

    private Authentication managerAuth(String username) {
        return new UsernamePasswordAuthenticationToken(username, "pw",
                List.of(new SimpleGrantedAuthority("ROLE_MANAGER")));
    }

    @Test
    void trueWhenTheIdMatchesThePrincipalsOwnEmployeeRecord() {
        User user = new User();
        user.setUsername("manager1");
        user.setEmail("manager1@oryfolks.com");
        when(userRepository.findByUsername("manager1")).thenReturn(Optional.of(user));

        Employee self = new Employee();
        self.setId(42L);
        when(employeeRepository.findByEmail("manager1@oryfolks.com")).thenReturn(Optional.of(self));

        assertThat(authz.isSelfById(managerAuth("manager1"), 42L)).isTrue();
    }

    @Test
    void falseWhenTheIdBelongsToSomeoneElse() {
        User user = new User();
        user.setUsername("manager1");
        user.setEmail("manager1@oryfolks.com");
        when(userRepository.findByUsername("manager1")).thenReturn(Optional.of(user));

        Employee self = new Employee();
        self.setId(42L);
        when(employeeRepository.findByEmail("manager1@oryfolks.com")).thenReturn(Optional.of(self));

        assertThat(authz.isSelfById(managerAuth("manager1"), 999L)).isFalse();
    }

    @Test
    void falseWhenThePrincipalHasNoLinkedEmployeeRecord() {
        User user = new User();
        user.setUsername("manager1");
        user.setEmail("manager1@oryfolks.com");
        when(userRepository.findByUsername("manager1")).thenReturn(Optional.of(user));
        when(employeeRepository.findByEmail("manager1@oryfolks.com")).thenReturn(Optional.empty());

        assertThat(authz.isSelfById(managerAuth("manager1"), 42L)).isFalse();
    }

    @Test
    void falseForNullAuthOrNullId() {
        assertThat(authz.isSelfById(null, 42L)).isFalse();
        assertThat(authz.isSelfById(managerAuth("manager1"), null)).isFalse();
    }
}
