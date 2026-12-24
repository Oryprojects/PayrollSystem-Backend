package com.ofps.security;

import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who may fill in a probation review (owner, 2026-12-15): a Manager login that the person's record names as their Reporting Manager,
 * read the way payroll approval reads it (e-mail, employee ID, name or username), never the person themselves, never HR or Admin.
 */
class AuthorizationServiceReportingManagerTest {

    private AuthorizationService authz;
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Employee managerRecord = employee("EMP-M1", "Maya Manager", "maya@oryfolks.com", "ceo@oryfolks.com");

    @BeforeEach
    void setUp() {
        authz = new AuthorizationService(users, employees, mock(PayslipRepository.class), mock(AttendanceRecordRepository.class));
        User maya = login("maya", "maya@oryfolks.com", Role.MANAGER);
        User mark = login("mark", "mark@oryfolks.com", Role.MANAGER);
        when(users.findByRole(Role.MANAGER)).thenReturn(List.of(maya, mark));
        when(users.findByUsername("maya")).thenReturn(Optional.of(maya));
        when(users.findByUsername("hana")).thenReturn(Optional.of(login("hana", "hana@oryfolks.com", Role.HR)));
        when(employees.findByEmailIgnoreCase("maya@oryfolks.com")).thenReturn(Optional.of(managerRecord));
        when(employees.findByEmail("maya@oryfolks.com")).thenReturn(Optional.of(managerRecord));
        when(employees.findByEmailIgnoreCase("mark@oryfolks.com"))
                .thenReturn(Optional.of(employee("EMP-M2", "Mark Manager", "mark@oryfolks.com", null)));
    }

    private static User login(String username, String email, Role role) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setRole(role);
        return u;
    }

    private static Employee employee(String employeeId, String name, String email, String reportingManager) {
        Employee e = new Employee();
        e.setId((long) employeeId.hashCode());
        e.setEmployeeId(employeeId);
        e.setName(name);
        e.setEmail(email);
        e.setReportingManager(reportingManager);
        return e;
    }

    private static Authentication auth(String username, String role) {
        return new UsernamePasswordAuthenticationToken(username, "pw", List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private static Employee reportOf(String reportingManager) {
        return employee("EMP-R1", "Riya Report", "riya@oryfolks.com", reportingManager);
    }

    @Test
    @DisplayName("a Manager login is the Reporting Manager of whoever's record names their e-mail, employee ID, name or username")
    void namedInAnyOfTheUsualWays() {
        Authentication maya = auth("maya", "MANAGER");

        assertThat(authz.isReportingManagerOf(maya, reportOf("maya@oryfolks.com"))).isTrue();
        assertThat(authz.isReportingManagerOf(maya, reportOf("MAYA@oryfolks.com"))).isTrue();
        assertThat(authz.isReportingManagerOf(maya, reportOf("EMP-M1"))).isTrue();
        assertThat(authz.isReportingManagerOf(maya, reportOf("Maya Manager"))).isTrue();
        assertThat(authz.isReportingManagerOf(maya, reportOf("maya"))).isTrue();
    }

    @Test
    @DisplayName("another manager's report, someone with no manager named, and an unknown name are not theirs")
    void notSomeoneElsesReport() {
        Authentication maya = auth("maya", "MANAGER");

        assertThat(authz.isReportingManagerOf(maya, reportOf("mark@oryfolks.com"))).isFalse();
        assertThat(authz.isReportingManagerOf(maya, reportOf(null))).isFalse();
        assertThat(authz.isReportingManagerOf(maya, reportOf("  "))).isFalse();
        assertThat(authz.isReportingManagerOf(maya, reportOf("nobody@oryfolks.com"))).isFalse();
        assertThat(authz.isReportingManagerOf(maya, null)).isFalse();
    }

    @Test
    @DisplayName("nobody is their own Reporting Manager, even when their own record names them")
    void notTheirOwnRecord() {
        managerRecord.setReportingManager("maya@oryfolks.com");

        assertThat(authz.isReportingManagerOf(auth("maya", "MANAGER"), managerRecord)).isFalse();
    }

    @Test
    @DisplayName("HR, Admin and employee logins never fill in the manager's form, whatever the record says")
    void onlyManagerLogins() {
        Employee report = reportOf("hana@oryfolks.com");

        assertThat(authz.isReportingManagerOf(auth("hana", "HR"), report)).isFalse();
        assertThat(authz.isReportingManagerOf(auth("maya", "ADMIN"), reportOf("maya@oryfolks.com"))).isFalse();
        assertThat(authz.isReportingManagerOf(auth("maya", "EMPLOYEE"), reportOf("maya@oryfolks.com"))).isFalse();
        assertThat(authz.isReportingManagerOf(null, report)).isFalse();
    }

    @Test
    @DisplayName("the predicate for a whole list answers the same, reading the logins once")
    void predicateMatchesTheSingleCheck() {
        Predicate<Employee> test = authz.reportingManagerTest(auth("maya", "MANAGER"));

        assertThat(test.test(reportOf("maya@oryfolks.com"))).isTrue();
        assertThat(test.test(reportOf("mark@oryfolks.com"))).isFalse();
        assertThat(test.test(managerRecord)).isFalse();
        org.mockito.Mockito.verify(users, org.mockito.Mockito.times(1)).findByRole(Role.MANAGER);
    }
}
