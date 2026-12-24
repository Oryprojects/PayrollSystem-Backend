package com.ofps.security;

import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.User;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.PayrollApprovalService;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Central authorization helper, exposed to Spring Security SpEL as the bean {@code authz}.
 *
 * <p>Used inside {@code @PreAuthorize} expressions, e.g.
 * {@code @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")}.
 *
 * <p>v1 API (mandatory, per Phase 0.2 decision):
 * <ul>
 *   <li>{@link #hasAnyRole} — case-insensitive role check that tolerates the current
 *       dual-case authority strings (ROLE_HR / ROLE_hr). When Phase 3 normalises role
 *       casing, only this method changes.</li>
 *   <li>{@link #isSelf} — the principal's own employee record matches the given employeeId.</li>
 *   <li>{@link #canManageEmployee} — ADMIN and HR always pass (HR is global per the
 *       rejectRecord policy); a MANAGER passes only when the target employee's
 *       {@code reportingManager} equals the manager's own email.</li>
 * </ul>
 *
 * <p>The {@code ByPayslip} / {@code ByAttendanceRecord} variants resolve the owning
 * employee from a record id before applying {@link #canManageEmployee}.
 */
@Component("authz")
public class AuthorizationService {

    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final PayslipRepository payslipRepository;
    private final AttendanceRecordRepository attendanceRecordRepository;

    public AuthorizationService(UserRepository userRepository,
                                EmployeeRepository employeeRepository,
                                PayslipRepository payslipRepository,
                                AttendanceRecordRepository attendanceRecordRepository) {
        this.userRepository = userRepository;
        this.employeeRepository = employeeRepository;
        this.payslipRepository = payslipRepository;
        this.attendanceRecordRepository = attendanceRecordRepository;
    }

    // ── Role check ────────────────────────────────────────────────────────────

    /**
     * True if the authenticated principal holds any of the given roles, comparing
     * case-insensitively against {@code ROLE_<role>}. Tolerates ROLE_HR and ROLE_hr alike.
     */
    public boolean hasAnyRole(Authentication auth, String... roles) {
        if (auth == null || roles == null) return false;
        Set<String> wanted = Arrays.stream(roles)
                .map(r -> ("ROLE_" + r).toUpperCase())
                .collect(Collectors.toSet());
        return auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a != null)
                .map(String::toUpperCase)
                .anyMatch(wanted::contains);
    }

    public boolean hasRole(Authentication auth, String role) {
        return hasAnyRole(auth, role);
    }

    /**
     * Resolve the principal's primary role for FSM role-gating. Highest privilege
     * wins when multiple authorities are present. Never returns "SYSTEM" — SYSTEM
     * transitions are reachable only via internal service calls.
     */
    public String primaryRole(Authentication auth) {
        if (hasAnyRole(auth, "ADMIN"))   return "ADMIN";
        if (hasAnyRole(auth, "HR"))      return "HR";
        if (hasAnyRole(auth, "MANAGER")) return "MANAGER";
        if (hasAnyRole(auth, "EMPLOYEE", "USER")) return "EMPLOYEE";
        return null;
    }

    // ── Ownership / hierarchy ───────────────────────────────────────────────────

    /** The principal's own employee record has employeeId == the given id. */
    public boolean isSelf(Authentication auth, String employeeId) {
        if (auth == null || employeeId == null) return false;
        Employee self = resolvePrincipalEmployee(auth);
        return self != null && employeeId.equalsIgnoreCase(self.getEmployeeId());
    }

    /** Same as {@link #isSelf} but against the numeric primary key rather than the
     *  business employeeId — needed for endpoints keyed by {@code Employee.id} (e.g.
     *  {@code PUT /api/employees/{id}}), added 2026-08-21 for the Manager self-edit fix. */
    public boolean isSelfById(Authentication auth, Long id) {
        if (auth == null || id == null) return false;
        Employee self = resolvePrincipalEmployee(auth);
        return self != null && id.equals(self.getId());
    }

    /**
     * ADMIN and HR always pass (HR is global). A MANAGER passes only when the target
     * employee's reportingManager equals the manager's own email. Everyone else fails.
     */
    public boolean canManageEmployee(Authentication auth, String employeeId) {
        if (auth == null || employeeId == null) return false;
        if (hasAnyRole(auth, "ADMIN", "HR")) return true;
        if (!hasAnyRole(auth, "MANAGER")) return false;
        return isReportingManagerOf(auth, employeeId);
    }

    /** The target employee's reportingManager names the caller: their e-mail, employee ID, name or username. */
    private boolean isReportingManagerOf(Authentication auth, String employeeId) {
        if (auth == null || employeeId == null) return false;

        String managerEmail = resolvePrincipalEmail(auth);
        if (managerEmail == null) return false;

        Employee target = employeeRepository.findByEmployeeId(employeeId).orElse(null);
        if (target == null || target.getReportingManager() == null || target.getReportingManager().isBlank()) return false;
        String rm = target.getReportingManager().trim();

        if (rm.equalsIgnoreCase(managerEmail)) return true;

        Employee mgr = employeeRepository.findByEmailIgnoreCase(managerEmail).orElse(null);
        if (mgr != null) {
            if (mgr.getEmployeeId() != null && rm.equalsIgnoreCase(mgr.getEmployeeId())) return true;
            if (mgr.getName() != null && rm.equalsIgnoreCase(mgr.getName())) return true;
        }
        if (auth.getName() != null && rm.equalsIgnoreCase(auth.getName())) return true;

        return false;
    }

    /**
     * May the caller change what {@code employeeId} is PAID in a run under review: remove a bonus, performance allowance or arrears
     * line? The target's Reporting Manager (a MANAGER or ADMIN login named on them), for anyone but themselves. The one exception is a
     * manager with no manager above them, who approves their own pay and may take a payment OUT of it (owner, 2026-12-14). Every
     * run line is an addition, so this can only lower it: nobody grants themselves pay ({@link #canProposePayFor}).
     *
     * <p>The second half matters because a manager's own row can report to the manager's own email (DataSeeder gives its demo
     * employees, the manager included, manager@oryfolks.com, and DatabaseMigrator gives it to anyone with no manager), so
     * {@code canManageEmployee} alone
     * passed for the manager's own id and they could add a bonus to themselves while approving their department's payroll.
     */
    public boolean canAdjustPayOf(Authentication auth, String employeeId) {
        // Owner rule 2026-12-08: only an employee's Reporting Manager reviews their salary calculation and edits or deletes anything
        // in it. HR decides proposals and fixes what a Reporting Manager rejected, it does not edit a report's pay here; an Admin is
        // a Reporting Manager like any other, for the people who report to him only.
        if (!hasAnyRole(auth, "MANAGER", "ADMIN")) return false;
        if (isSelf(auth, employeeId)) return hasAnyRole(auth, "MANAGER") && approvesOwnPay(employeeId);
        if (isReportingManagerOf(auth, employeeId)) return true;
        // no manager above them (a manager who approves their own pay, or someone who cannot be sent yet): the Admin may correct
        return hasAnyRole(auth, "ADMIN") && employeeRepository.findByEmployeeId(employeeId)
                .map(e -> PayrollApprovalService.hasNoManagerAbove(e, PayrollApprovalService.approverKeys(userRepository, employeeRepository)))
                .orElse(false);
    }

    /** Is this a manager whose pay waits on their own approval? The rule is {@code PayrollApprovalService.teamKeyOf}. */
    private boolean approvesOwnPay(String employeeId) {
        Map<String, String> keys = PayrollApprovalService.approverKeys(userRepository, employeeRepository);
        return employeeRepository.findByEmployeeId(employeeId)
                .map(e -> e.getEmail() != null && e.getEmail().trim().equalsIgnoreCase(PayrollApprovalService.teamKeyOf(e, keys)))
                .orElse(false);
    }

    // ── Compensation: who may PROPOSE a change to someone's pay ──────────────────

    /** Login roles whose pay the Admin proposes, never a manager. */
    private static final Set<String> PROPOSED_BY_ADMIN = Set.of("HR", "MANAGER");

    /**
     * May the caller PROPOSE a raise, a bonus, a performance allowance, arrears or an intern's move to Full-Time for this person?
     * Deciding is HR's alone ({@code HrCompensationRequestController}). Nobody proposes for themselves, and:
     * <ul>
     *   <li>a MANAGER proposes for the people who report to them, except HR staff and other managers (an Admin who reports to them
     *       included);</li>
     *   <li>an ADMIN proposes for every HR person and every manager, wherever they report, for the people who report to the Admin,
     *       and for the people with no Manager above them.</li>
     * </ul>
     * HR staff are kept away from managers because HR decides those managers' requests, and a manager's pay is set by management.
     * (Adding a line straight into a payroll run is a different thing, see {@link #canAdjustPayOf}.)
     */
    public boolean canProposePayFor(Authentication auth, String employeeId) {
        if (auth == null || employeeId == null) return false;
        Employee target = employeeRepository.findByEmployeeId(employeeId).orElse(null);
        return target != null && proposablePeople(auth).test(target);
    }

    /** {@link #canProposePayFor} for a whole list: the caller and everyone's login role are looked up once. */
    public Predicate<Employee> proposablePeople(Authentication auth) {
        boolean admin = hasAnyRole(auth, "ADMIN");
        boolean manager = !admin && hasAnyRole(auth, "MANAGER");
        if (!admin && !manager) return e -> false;
        Employee self = resolvePrincipalEmployee(auth);
        Set<String> myNames = namesAReportMayUse(auth, self);
        Map<String, String> roleByEmail = loginRolesByEmail();
        Map<String, String> approverKeys = admin ? PayrollApprovalService.approverKeys(userRepository, employeeRepository) : Map.of();
        return e -> {
            if (e == null || e.getEmployeeId() == null || isSameRecord(e, self)) return false;
            boolean reportsToMe = e.getReportingManager() != null && myNames.contains(lower(e.getReportingManager()));
            boolean byAdmin = PROPOSED_BY_ADMIN.contains(roleOfRecord(e, roleByEmail));
            return admin ? (byAdmin || reportsToMe || PayrollApprovalService.hasNoManagerAbove(e, approverKeys)) : (reportsToMe && !byAdmin);
        };
    }

    /** The login role of the person on an employee record ("ADMIN", "HR", "MANAGER" or "EMPLOYEE"); EMPLOYEE when they have no login. */
    public String loginRoleOf(Employee e) {
        if (e == null || e.getEmail() == null || e.getEmail().isBlank()) return "EMPLOYEE";
        return userRepository.findByEmailIgnoreCase(e.getEmail().trim())
                .map(u -> u.getRole() == null ? "EMPLOYEE" : u.getRole().name().toUpperCase(Locale.ROOT))
                .orElse("EMPLOYEE");
    }

    /** {@link #canManageEmployee} resolved through the payslip's owning employee. */
    public boolean canManageEmployeeByPayslip(Authentication auth, Long payslipId) {
        if (payslipId == null) return false;
        if (hasAnyRole(auth, "ADMIN", "HR")) return true;
        Optional<Payslip> slip = payslipRepository.findById(payslipId);
        return slip.isPresent() && canManageEmployee(auth, slip.get().getEmployeeId());
    }

    /** {@link #canManageEmployee} resolved through the attendance record's owning employee. */
    public boolean canManageEmployeeByAttendanceRecord(Authentication auth, Long recordId) {
        if (recordId == null) return false;
        if (hasAnyRole(auth, "ADMIN", "HR")) return true;
        Optional<AttendanceRecord> rec = attendanceRecordRepository.findById(recordId);
        return rec.isPresent() && canManageEmployee(auth, rec.get().getEmployeeId());
    }

    /**
     * The employee IDs the caller is the reporting manager of, in whatever department they sit. {@code reportingManager}
     * is free text, so it may hold the manager's e-mail, employee ID, name or username (matched ignoring case).
     * Employees in the draft box are on nobody's team.
     */
    public Set<String> directReportIds(Authentication auth) {
        return directReports(auth)
                .map(Employee::getEmployeeId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    /**
     * The caller's own employee ID (their own pay record), or null for a login with no employee record. Payroll approval goes by
     * Reporting Manager, never by department: there is deliberately no "may this manager act on a department" check here.
     */
    public String ownEmployeeId(Authentication auth) {
        Employee self = resolvePrincipalEmployee(auth);
        return self == null ? null : self.getEmployeeId();
    }

    /**
     * Whether the caller is the Reporting Manager of this person: a Manager login that the record names, by e-mail, employee ID,
     * name or username, the same reading payroll approval uses. Nobody is their own Reporting Manager.
     */
    public boolean isReportingManagerOf(Authentication auth, Employee e) {
        return reportingManagerTest(auth).test(e);
    }

    /** {@link #isReportingManagerOf} for many people at once: the logins are read once, not once per person. */
    public Predicate<Employee> reportingManagerTest(Authentication auth) {
        if (auth == null || !hasAnyRole(auth, "MANAGER")) return e -> false;
        String me = lower(resolvePrincipalEmail(auth));
        if (me.isEmpty()) return e -> false;
        Map<String, String> keys = PayrollApprovalService.approverKeys(userRepository, employeeRepository);
        Employee self = resolvePrincipalEmployee(auth);
        return e -> e != null && !isSameRecord(e, self) && me.equals(keys.get(lower(e.getReportingManager())));
    }

    // ── Internals ────────────────────────────────────────────────────────────────

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isSameRecord(Employee e, Employee self) {
        if (self == null) return false;
        if (self.getId() != null && self.getId().equals(e.getId())) return true;
        return self.getEmployeeId() != null && self.getEmployeeId().equalsIgnoreCase(e.getEmployeeId());
    }

    /** What a report's reportingManager may hold for the caller: e-mail, employee ID, name or username (as {@link #directReports}). */
    private Set<String> namesAReportMayUse(Authentication auth, Employee self) {
        return Stream.of(resolvePrincipalEmail(auth), self == null ? null : self.getEmployeeId(), self == null ? null : self.getName(),
                        auth == null ? null : auth.getName())
                .filter(k -> k != null && !k.isBlank())
                .map(AuthorizationService::lower)
                .collect(Collectors.toSet());
    }

    private Map<String, String> loginRolesByEmail() {
        Map<String, String> roles = new HashMap<>();
        for (User u : userRepository.findAll()) {
            if (u.getEmail() != null && u.getRole() != null) roles.put(lower(u.getEmail()), u.getRole().name().toUpperCase(Locale.ROOT));
        }
        return roles;
    }

    private static String roleOfRecord(Employee e, Map<String, String> roleByEmail) {
        return e.getEmail() == null ? "EMPLOYEE" : roleByEmail.getOrDefault(lower(e.getEmail()), "EMPLOYEE");
    }

    private Stream<Employee> directReports(Authentication auth) {
        if (auth == null) return Stream.empty();
        String email = resolvePrincipalEmail(auth);
        Employee mgr = email == null ? null : employeeRepository.findByEmailIgnoreCase(email).orElse(null);
        return Stream.of(email, mgr == null ? null : mgr.getEmployeeId(), mgr == null ? null : mgr.getName(), auth.getName())
                .filter(key -> key != null && !key.isBlank())
                .distinct()
                .flatMap(key -> employeeRepository.findByReportingManagerIgnoreCase(key).stream())
                .filter(e -> !Boolean.TRUE.equals(e.getIsDeleted()));
    }

    private Employee resolvePrincipalEmployee(Authentication auth) {
        String email = resolvePrincipalEmail(auth);
        if (email != null) {
            Employee emp = employeeRepository.findByEmailIgnoreCase(email)
                    .or(() -> employeeRepository.findByEmail(email))
                    .orElse(null);
            if (emp != null) return emp;
        }
        if (auth != null && auth.getName() != null) {
            String name = auth.getName();
            return employeeRepository.findByEmployeeId(name)
                    .or(() -> employeeRepository.findByEmailIgnoreCase(name))
                    .orElse(null);
        }
        return null;
    }

    /** Public for controllers that need to resolve the caller's own employee email for team-scoping. */
    public String resolvePrincipalEmail(Authentication auth) {
        if (auth == null || auth.getName() == null) return null;
        String principalName = auth.getName();
        return userRepository.findByUsernameIgnoreCase(principalName)
                .or(() -> userRepository.findByUsername(principalName))
                .or(() -> userRepository.findByEmailIgnoreCase(principalName))
                .or(() -> userRepository.findByEmail(principalName))
                .map(User::getEmail)
                .orElseGet(() -> principalName.contains("@") ? principalName : null);
    }
}
