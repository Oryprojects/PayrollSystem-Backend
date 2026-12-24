package com.ofps.security;

import com.ofps.model.Employee;
import com.ofps.model.Role;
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
 * Found 2026-10-18 while planning salary increments: {@code canManageEmployee} lets a MANAGER act on any employee whose
 * {@code reportingManager} is their email, and the manager's OWN employee row reports to that same email (DataSeeder and
 * DatabaseMigrator point every employee at manager@oryfolks.com, the manager included). So a manager could add a bonus to
 * themselves while approving their department's payroll. {@code canAdjustPayOf} is {@code canManageEmployee} minus the
 * caller's own record, for every role: nobody grants themselves pay. Since 2026-12-08 (owner rule) it is the Reporting Manager only:
 * HR and the Admin no longer pass for people who do not report to them.
 */
class AuthorizationServiceCanAdjustPayOfTest {

    private AuthorizationService authz;
    private EmployeeRepository employeeRepository;
    private UserRepository userRepository;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        userRepository = mock(UserRepository.class);
        authz = new AuthorizationService(userRepository, employeeRepository,
                mock(PayslipRepository.class), mock(AttendanceRecordRepository.class));
        // the logins that may be a Reporting Manager: only these approve, and so edit, anyone's pay
        when(userRepository.findByRole(Role.MANAGER)).thenReturn(List.of(login("manager", "manager@oryfolks.com", Role.MANAGER)));
        when(userRepository.findByRole(Role.ADMIN)).thenReturn(List.of(login("admin", "admin@oryfolks.com", Role.ADMIN)));
    }

    private static User login(String username, String email, Role role) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setRole(role);
        return u;
    }

    private Authentication auth(String username, String role) {
        return new UsernamePasswordAuthenticationToken(username, "pw", List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    /** A signed-in user and the employee row that goes with their email. */
    private void account(String username, String email, String employeeId, String reportingManager) {
        User user = new User();
        user.setUsername(username);
        user.setEmail(email);
        when(userRepository.findByUsername(username)).thenReturn(Optional.of(user));
        Employee e = employee(employeeId, email, reportingManager);
        when(employeeRepository.findByEmail(email)).thenReturn(Optional.of(e));
        when(employeeRepository.findByEmployeeId(employeeId)).thenReturn(Optional.of(e));
    }

    private Employee employee(String employeeId, String email, String reportingManager) {
        Employee e = new Employee();
        e.setEmployeeId(employeeId);
        e.setEmail(email);
        e.setReportingManager(reportingManager);
        return e;
    }

    private void report(String employeeId, String reportingManager) {
        when(employeeRepository.findByEmployeeId(employeeId))
                .thenReturn(Optional.of(employee(employeeId, employeeId.toLowerCase() + "@oryfolks.com", reportingManager)));
    }

    @Test
    void aManagerCanAdjustADirectReport() {
        account("manager", "manager@oryfolks.com", "EMP-DEMO-MGR", "manager@oryfolks.com");
        report("EMP-1", "manager@oryfolks.com");

        assertThat(authz.canAdjustPayOf(auth("manager", "MANAGER"), "EMP-1")).isTrue();
    }

    @Test
    void aManagerWithAManagerAboveThemCannotAdjustTheirOwnPay() {
        when(userRepository.findByRole(Role.MANAGER)).thenReturn(List.of(
                login("manager", "manager@oryfolks.com", Role.MANAGER), login("manager2", "manager2@oryfolks.com", Role.MANAGER)));
        account("manager", "manager@oryfolks.com", "EMP-DEMO-MGR", "manager2@oryfolks.com");

        assertThat(authz.canAdjustPayOf(auth("manager", "MANAGER"), "EMP-DEMO-MGR")).isFalse();
    }

    @Test
    void aManagerCannotAdjustSomeoneElsesReport() {
        account("manager", "manager@oryfolks.com", "EMP-DEMO-MGR", "ceo@oryfolks.com");
        report("EMP-9", "other.manager@oryfolks.com");

        assertThat(authz.canAdjustPayOf(auth("manager", "MANAGER"), "EMP-9")).isFalse();
    }

    /** Owner rule 2026-12-08: only the Reporting Manager edits or deletes anything in someone's salary calculation. */
    @Test
    void hrAndAdminCannotAdjustSomeoneWhoDoesNotReportToThem() {
        for (String role : new String[]{"HR", "ADMIN"}) {
            String user = role.toLowerCase();
            account(user, user + "@oryfolks.com", "EMP-" + role, "manager@oryfolks.com");
            report("EMP-1", "manager@oryfolks.com");

            assertThat(authz.canAdjustPayOf(auth(user, role), "EMP-1")).as(role + " on manager@'s report").isFalse();
            assertThat(authz.canAdjustPayOf(auth(user, role), "EMP-" + role)).as(role + " on themselves").isFalse();
        }
    }

    @Test
    void theAdminAdjustsHisOwnReports_likeAnyReportingManager() {
        account("admin", "admin@oryfolks.com", "EMP-DEMO-ADMIN", "manager@oryfolks.com");
        report("EMP-DEMO-MGR", "admin@oryfolks.com");   // Demo Manager reports to admin@

        assertThat(authz.canAdjustPayOf(auth("admin", "ADMIN"), "EMP-DEMO-MGR")).isTrue();
    }

    /**
     * Arjun reports to r.rahul@, an HR Executive who does not handle payroll (an employee login): no manager login answers for
     * him, so an Admin approves his pay and, the same, removes a line from it. His named manager, having no payroll access, does
     * not; nor does another manager.
     */
    @Test
    void whoseReportingManagerIsNoManagerLogin_theAdminAdjusts_asTheAdminApproves() {
        account("admin", "admin@oryfolks.com", "EMP-DEMO-ADMIN", "manager@oryfolks.com");
        account("r.rahul", "r.rahul@oryfolks.com", "EMP-2024-002", "manager@oryfolks.com");
        account("manager", "manager@oryfolks.com", "EMP-DEMO-MGR", "admin@oryfolks.com");
        report("EMP003", "r.rahul@oryfolks.com");

        assertThat(authz.canAdjustPayOf(auth("admin", "ADMIN"), "EMP003")).isTrue();
        assertThat(authz.canAdjustPayOf(auth("r.rahul", "EMPLOYEE"), "EMP003")).isFalse();
        assertThat(authz.canAdjustPayOf(auth("manager", "MANAGER"), "EMP003")).isFalse();
    }

    /** A manager with nobody above them approves their own pay, so may take a payment out of it; the Admin still may too. */
    @Test
    void aManagerWhoApprovesTheirOwnPayMayTakeAPaymentOutOfIt() {
        account("manager", "manager@oryfolks.com", "EMP-DEMO-MGR", null);
        account("admin", "admin@oryfolks.com", "EMP-DEMO-ADMIN", null);
        Optional<Employee> own = employeeRepository.findByEmail("manager@oryfolks.com");
        when(employeeRepository.findByEmailIgnoreCase("manager@oryfolks.com")).thenReturn(own);

        assertThat(authz.canAdjustPayOf(auth("manager", "MANAGER"), "EMP-DEMO-MGR")).isTrue();
        assertThat(authz.canAdjustPayOf(auth("admin", "ADMIN"), "EMP-DEMO-MGR")).isTrue();
    }

    @Test
    void theAdminNeverAdjustsHisOwnPay_evenWhenNoManagerLoginAnswersForIt() {
        account("admin", "admin@oryfolks.com", "EMP-DEMO-ADMIN", "nobody@oryfolks.com");

        assertThat(authz.canAdjustPayOf(auth("admin", "ADMIN"), "EMP-DEMO-ADMIN")).isFalse();
    }

    @Test
    void hrIsNeverTheReportingManagerHere_evenIfNamedAsOne() {
        account("hr", "hr@oryfolks.com", "EMP-DEMO-HR", "manager@oryfolks.com");
        report("EMP-1", "hr@oryfolks.com");

        assertThat(authz.canAdjustPayOf(auth("hr", "HR"), "EMP-1")).isFalse();
    }

    @Test
    void anEmployeeCanNeverAdjustPay() {
        account("employee", "employee@oryfolks.com", "EMP-DEMO-LOGIN", "manager@oryfolks.com");
        report("EMP-1", "employee@oryfolks.com");

        assertThat(authz.canAdjustPayOf(auth("employee", "EMPLOYEE"), "EMP-1")).isFalse();
    }

    @Test
    void nullsAreRefused() {
        assertThat(authz.canAdjustPayOf(null, "EMP-1")).isFalse();
        assertThat(authz.canAdjustPayOf(auth("manager", "MANAGER"), null)).isFalse();
    }
}
