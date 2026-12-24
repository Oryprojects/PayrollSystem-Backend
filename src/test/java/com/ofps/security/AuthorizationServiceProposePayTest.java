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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who may PROPOSE a change to someone's pay (2026-12-08, the user's rule, reviewed as a payroll specialist would):
 * a manager proposes for the people who report to them, but not for HR staff or other managers; the Admin proposes for every HR
 * person and every manager, wherever they report, and for the Admin's own reports; nobody for themselves; HR and employees never.
 * Deciding is HR's alone (RbacMatrixTest).
 */
class AuthorizationServiceProposePayTest {

    private AuthorizationService authz;
    private EmployeeRepository employees;
    private UserRepository users;

    private final Employee managerRow = person("EMP-MGR", "Demo Manager", "manager@oryfolks.com", "admin@oryfolks.com");
    private final Employee adminRow = person("EMP-ADM", "Demo Admin", "admin@oryfolks.com", "manager@oryfolks.com");
    private final Employee employee = person("EMP-1", "Priya", "priya@oryfolks.com", "manager@oryfolks.com");
    private final Employee noLogin = person("EMP-2", "Arjun", "arjun@oryfolks.com", "MANAGER@ORYFOLKS.COM");
    private final Employee hr = person("EMP-HR", "Demo HR", "hr@oryfolks.com", "manager@oryfolks.com");
    private final Employee hrElsewhere = person("EMP-HR2", "Demo HR Two", "hr2@oryfolks.com", "someone@oryfolks.com");
    private final Employee otherManager = person("EMP-MGR2", "Demo Manager Two", "manager2@oryfolks.com", "manager@oryfolks.com");
    private final Employee strangersReport = person("EMP-3", "Somu", "somu@oryfolks.com", "manager2@oryfolks.com");
    private final Employee adminsReport = person("EMP-4", "Lokesh", "lokesh@oryfolks.com", "admin@oryfolks.com");
    private final Employee hrsReport = person("EMP003", "Arjun Reddy", "arjun.reddy@oryfolks.com", "hr2@oryfolks.com");
    private final Employee nobodysReport = person("EMP004", "Meena", "meena@oryfolks.com", "left.long.ago@oryfolks.com");

    private static Employee person(String id, String name, String email, String reportsTo) {
        Employee e = new Employee();
        e.setId((long) Math.abs(id.hashCode()));
        e.setEmployeeId(id);
        e.setName(name);
        e.setEmail(email);
        e.setReportingManager(reportsTo);
        return e;
    }

    private static User login(String username, String email, Role role) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setRole(role);
        return u;
    }

    private static Authentication as(String username, String role) {
        return new UsernamePasswordAuthenticationToken(username, "pw", List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    @BeforeEach
    void setUp() {
        employees = mock(EmployeeRepository.class);
        users = mock(UserRepository.class);
        authz = new AuthorizationService(users, employees, mock(PayslipRepository.class), mock(AttendanceRecordRepository.class));

        List<User> logins = List.of(
                login("admin", "admin@oryfolks.com", Role.ADMIN),
                login("manager", "manager@oryfolks.com", Role.MANAGER),
                login("manager2", "manager2@oryfolks.com", Role.MANAGER),
                login("hr", "hr@oryfolks.com", Role.HR),
                login("hr2", "hr2@oryfolks.com", Role.HR),
                login("priya", "priya@oryfolks.com", Role.EMPLOYEE),
                login("somu", "somu@oryfolks.com", Role.EMPLOYEE),
                login("lokesh", "lokesh@oryfolks.com", Role.EMPLOYEE));
        when(users.findAll()).thenReturn(logins);
        when(users.findByRole(org.mockito.ArgumentMatchers.any())).thenAnswer(i -> logins.stream().filter(u -> u.getRole() == i.getArgument(0)).toList());
        when(users.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.findByUsername(anyString())).thenReturn(Optional.empty());
        when(users.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.findByEmail(anyString())).thenReturn(Optional.empty());
        for (User u : logins) {
            when(users.findByUsernameIgnoreCase(u.getUsername())).thenReturn(Optional.of(u));
            when(users.findByEmailIgnoreCase(u.getEmail())).thenReturn(Optional.of(u));
        }
        when(employees.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(employees.findByEmail(anyString())).thenReturn(Optional.empty());
        when(employees.findByEmployeeId(anyString())).thenReturn(Optional.empty());
        for (Employee e : List.of(managerRow, adminRow, employee, noLogin, hr, hrElsewhere, otherManager, strangersReport, adminsReport, hrsReport, nobodysReport)) {
            when(employees.findByEmailIgnoreCase(e.getEmail())).thenReturn(Optional.of(e));
            when(employees.findByEmployeeId(e.getEmployeeId())).thenReturn(Optional.of(e));
        }
    }

    @Test
    @DisplayName("a manager proposes for their employees (an Admin who reports to them included), not for HR staff or other managers")
    void aManagersList() {
        Predicate<Employee> may = authz.proposablePeople(as("manager", "MANAGER"));

        assertThat(may.test(employee)).isTrue();
        assertThat(may.test(noLogin)).as("someone with no login counts as an employee; the e-mail matches ignoring case").isTrue();
        assertThat(may.test(adminRow)).as("the Admin's own raise comes from the Admin's manager").isTrue();
        assertThat(may.test(hr)).as("HR decides this manager's requests, so this manager does not propose HR's pay").isFalse();
        assertThat(may.test(otherManager)).as("a manager's pay is proposed by the Admin").isFalse();
        assertThat(may.test(strangersReport)).isFalse();
        assertThat(may.test(managerRow)).as("never for yourself").isFalse();
    }

    @Test
    @DisplayName("the Admin proposes for every HR person and every manager, wherever they report, and for the Admin's own reports")
    void theAdminsList() {
        Predicate<Employee> may = authz.proposablePeople(as("admin", "ADMIN"));

        assertThat(may.test(hr)).isTrue();
        assertThat(may.test(hrElsewhere)).isTrue();
        assertThat(may.test(otherManager)).isTrue();
        assertThat(may.test(managerRow)).isTrue();
        assertThat(may.test(adminsReport)).as("an employee who reports to the Admin has the Admin as manager").isTrue();
        assertThat(may.test(employee)).as("a manager's employee is the manager's to propose").isFalse();
        assertThat(may.test(strangersReport)).isFalse();
        assertThat(may.test(adminRow)).as("never for yourself").isFalse();
    }

    @Test
    @DisplayName("someone whose Reporting Manager is no manager login (an HR person, or nobody who signs in) is the Admin's to propose for, "
            + "as the Admin approves their pay; no manager proposes for them")
    void noManagerLogin_theAdminProposes() {
        Predicate<Employee> admin = authz.proposablePeople(as("admin", "ADMIN"));
        Predicate<Employee> manager = authz.proposablePeople(as("manager", "MANAGER"));

        assertThat(admin.test(hrsReport)).as("Arjun reports to an HR login").isTrue();
        assertThat(admin.test(nobodysReport)).as("Meena reports to an address nobody signs in with").isTrue();
        assertThat(manager.test(hrsReport)).isFalse();
        assertThat(manager.test(nobodysReport)).isFalse();
        assertThat(authz.proposablePeople(as("hr2", "HR")).test(hrsReport)).as("HR decides, it does not propose").isFalse();
    }

    @Test
    @DisplayName("HR and employees propose for nobody: HR decides, and an employee does neither")
    void hrAndEmployeesProposeNothing() {
        Predicate<Employee> hrMay = authz.proposablePeople(as("hr", "HR"));
        Predicate<Employee> empMay = authz.proposablePeople(as("priya", "EMPLOYEE"));
        for (Employee e : List.of(employee, noLogin, hr, otherManager, managerRow, adminRow)) {
            assertThat(hrMay.test(e)).isFalse();
            assertThat(empMay.test(e)).isFalse();
        }
    }

    @Test
    @DisplayName("the single check by employee ID says the same, and an unknown ID is refused")
    void byEmployeeId() {
        assertThat(authz.canProposePayFor(as("manager", "MANAGER"), "EMP-1")).isTrue();
        assertThat(authz.canProposePayFor(as("manager", "MANAGER"), "EMP-HR")).isFalse();
        assertThat(authz.canProposePayFor(as("admin", "ADMIN"), "EMP-HR")).isTrue();
        assertThat(authz.canProposePayFor(as("admin", "ADMIN"), "EMP-1")).isFalse();
        assertThat(authz.canProposePayFor(as("admin", "ADMIN"), "EMP-NOBODY")).isFalse();
        assertThat(authz.canProposePayFor(as("admin", "ADMIN"), null)).isFalse();
    }

    @Test
    @DisplayName("the login role of a person: their account's role, EMPLOYEE when they have none")
    void loginRoles() {
        assertThat(authz.loginRoleOf(hr)).isEqualTo("HR");
        assertThat(authz.loginRoleOf(otherManager)).isEqualTo("MANAGER");
        assertThat(authz.loginRoleOf(adminRow)).isEqualTo("ADMIN");
        assertThat(authz.loginRoleOf(noLogin)).isEqualTo("EMPLOYEE");
        assertThat(authz.loginRoleOf(null)).isEqualTo("EMPLOYEE");
    }
}
