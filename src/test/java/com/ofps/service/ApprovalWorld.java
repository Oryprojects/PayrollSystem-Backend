package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.PayrollApproval;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollApprovalRepository;
import com.ofps.repository.PayrollApprovalSignOffRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.UserRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A {@link PayrollApprovalService} over an in-memory approvals table, people, logins and one run, for the tests of approval by
 * Reporting Manager. Add logins with {@link #login}, people with {@link #person} (each is put in the run), then call the service.
 */
final class ApprovalWorld {

    final UUID runId = UUID.randomUUID();
    final PayrollRun run = new PayrollRun();
    final List<PayrollApproval> table = new ArrayList<>();
    final Map<String, Employee> people = new LinkedHashMap<>();
    final List<User> logins = new ArrayList<>();
    final List<PayrollAttendanceRecord> attendance = new ArrayList<>();

    final PayrollRunService runService = mock(PayrollRunService.class);
    final PayrollApprovalRepository approvalRepo = mock(PayrollApprovalRepository.class);
    final AuditLogService audit = mock(AuditLogService.class);
    final NotificationService notifications = mock(NotificationService.class);
    final EmailService email = mock(EmailService.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final ApprovalLedgerFixture ledger = new ApprovalLedgerFixture();
    final PayrollApprovalService svc = new PayrollApprovalService();

    ApprovalWorld(PayrollRunStatus status, String periodLabel) {
        run.setId(runId);
        run.setStatus(status);
        run.setPeriodLabel(periodLabel);
        when(runService.getActiveRun(runId)).thenReturn(run);
        when(runService.getActiveRunForUpdate(runId)).thenReturn(run);   // the approval decisions take the run lock
        // a transition moves the run on, as the real one does
        when(runService.transitionStatus(eq(runId), any(), any(), any(), any())).thenAnswer(i -> {
            run.setStatus(i.getArgument(1));
            return run;
        });

        when(approvalRepo.findByRunId(runId)).thenAnswer(i -> new ArrayList<>(table));
        when(approvalRepo.findByRunIdAndDepartmentName(eq(runId), anyString())).thenAnswer(i -> row(i.getArgument(1)));
        when(approvalRepo.findByRunIdAndDepartmentNameForUpdate(eq(runId), anyString())).thenAnswer(i -> row(i.getArgument(1)));
        when(approvalRepo.save(any(PayrollApproval.class))).thenAnswer(i -> {
            PayrollApproval a = i.getArgument(0);
            if (a.getId() == null) a.setId(UUID.randomUUID());
            if (table.stream().noneMatch(x -> x == a)) table.add(a);
            return a;
        });
        doAnswer(i -> table.remove((PayrollApproval) i.getArgument(0))).when(approvalRepo).delete(any(PayrollApproval.class));
        doAnswer(i -> {
            List<PayrollApproval> gone = new ArrayList<>();
            ((Iterable<PayrollApproval>) i.getArgument(0)).forEach(gone::add);
            table.removeIf(x -> gone.stream().anyMatch(g -> g == x));
            return null;
        }).when(approvalRepo).deleteAll(any());

        PayrollAttendanceRecordRepository attendanceRepo = mock(PayrollAttendanceRecordRepository.class);
        when(attendanceRepo.findByRunId(runId)).thenAnswer(i -> new ArrayList<>(attendance));

        EmployeeRepository employees = mock(EmployeeRepository.class);
        when(employees.findByEmployeeId(anyString())).thenAnswer(i -> Optional.ofNullable(people.get((String) i.getArgument(0))));
        when(employees.findByEmailIgnoreCase(anyString())).thenAnswer(i -> people.values().stream()
                .filter(e -> e.getEmail() != null && e.getEmail().equalsIgnoreCase(((String) i.getArgument(0)).trim())).findFirst());

        UserRepository users = mock(UserRepository.class);
        when(users.findByRole(any())).thenAnswer(i -> logins.stream().filter(u -> u.getRole() == i.getArgument(0)).toList());
        when(users.findByUsername(anyString())).thenAnswer(i -> logins.stream()
                .filter(u -> Objects.equals(u.getUsername(), i.getArgument(0))).findFirst());
        when(users.findByUsernameIgnoreCase(anyString())).thenAnswer(i -> logins.stream()
                .filter(u -> u.getUsername() != null && u.getUsername().equalsIgnoreCase(i.getArgument(0))).findFirst());
        when(users.findByEmailIgnoreCase(anyString())).thenAnswer(i -> logins.stream()
                .filter(u -> u.getEmail() != null && u.getEmail().equalsIgnoreCase(i.getArgument(0))).findFirst());

        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        when(runRepo.findById(runId)).thenReturn(Optional.of(run));
        when(runRepo.findByStatus(any())).thenAnswer(i -> run.getStatus() == i.getArgument(0) ? List.of(run) : List.of());

        PayrollApprovalSignOffRepository signOffs = mock(PayrollApprovalSignOffRepository.class);
        when(signOffs.findByApprovalId(any())).thenReturn(List.of());
        when(email.getFrontendUrl()).thenReturn("https://payroll.example");

        ReflectionTestUtils.setField(svc, "payrollRunService", runService);
        ReflectionTestUtils.setField(svc, "approvalRepo", approvalRepo);
        ReflectionTestUtils.setField(svc, "attendanceRepo", attendanceRepo);
        ReflectionTestUtils.setField(svc, "employeeRepository", employees);
        ReflectionTestUtils.setField(svc, "auditLogService", audit);
        ReflectionTestUtils.setField(svc, "approvalHistoryService", ledger.service());
        ReflectionTestUtils.setField(svc, "notificationService", notifications);
        ReflectionTestUtils.setField(svc, "userRepository", users);
        ReflectionTestUtils.setField(svc, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(svc, "signOffRepo", signOffs);
        ReflectionTestUtils.setField(svc, "events", events);
        ReflectionTestUtils.setField(svc, "emailService", email);
    }

    private Optional<PayrollApproval> row(String key) {
        return table.stream().filter(a -> key.equals(a.getDepartmentName())).findFirst();
    }

    /** A login that can sign in. */
    User login(String username, String email, Role role) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setRole(role);
        logins.add(u);
        return u;
    }

    /** An employee record, in this run. */
    Employee person(String employeeId, String name, String email, String department, String reportingManager) {
        Employee e = new Employee();
        e.setEmployeeId(employeeId);
        e.setName(name);
        e.setEmail(email);
        e.setDepartment(department);
        e.setReportingManager(reportingManager);
        e.setStatus("Active");
        people.put(employeeId, e);
        PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
        rec.setRunId(runId);
        rec.setEmployeeId(employeeId);
        attendance.add(rec);
        return e;
    }

    /** An employee record that is not in this run (a manager whose own pay is decided elsewhere). */
    Employee staff(String employeeId, String name, String email) {
        Employee e = new Employee();
        e.setEmployeeId(employeeId);
        e.setName(name);
        e.setEmail(email);
        e.setStatus("Active");
        people.put(employeeId, e);
        return e;
    }

    /** A row of the table as it stands, or null. */
    PayrollApproval approval(String key) {
        return row(key.toLowerCase(Locale.ROOT)).or(() -> row(key)).orElse(null);
    }

    /** A department row from before approval by Reporting Manager. */
    PayrollApproval departmentRow(String department, PayrollApproval.ApprovalStatus status) {
        PayrollApproval a = new PayrollApproval();
        a.setId(UUID.randomUUID());
        a.setRunId(runId);
        a.setDepartmentName(department);
        a.setStatus(status);
        table.add(a);
        return a;
    }

    /**
     * The people and logins of the live server that the owner's examples name. manager2 (Sales) has somu and Nitish (Engineering),
     * Priya (Human Resources) and Arjun (Finance); manager@ has the rest, Neelakant (Sales) among them, and also Demo Admin and
     * Rahul. Both managers report to admin@, and an Admin approves nobody's pay, so each approves their own with their team's
     * (owner, 2026-12-14). Rahul is an
     * HR Executive who does not handle payroll (owner, 2026-12-09) and signs in as an employee.
     */
    static ApprovalWorld liveLike(PayrollRunStatus status) {
        ApprovalWorld w = new ApprovalWorld(status, "OCT 2026");
        w.login("admin", "admin@oryfolks.com", Role.ADMIN);
        w.login("hr", "hr@oryfolks.com", Role.HR);
        w.login("manager", "manager@oryfolks.com", Role.MANAGER);
        w.login("manager2", "manager2@oryfolks.com", Role.MANAGER);
        w.login("r.rahul", "r.rahul@oryfolks.com", Role.EMPLOYEE);
        w.person("EMP-DEMO-ADMIN", "Demo Admin", "admin@oryfolks.com", "Management", "manager@oryfolks.com");
        w.person("EMP-DEMO-HR", "Demo HR", "hr@oryfolks.com", "Human Resources", "manager@oryfolks.com");
        w.person("EMP-DEMO-MGR", "Demo Manager", "manager@oryfolks.com", "Engineering", "admin@oryfolks.com");
        w.person("EMP-DEMO-MGR2", "Demo Manager Two", "manager2@oryfolks.com", "Sales", "admin@oryfolks.com");
        w.person("EMP-2024-002", "Rahul Ravula", "r.rahul@oryfolks.com", "Human Resources", "manager@oryfolks.com");
        w.person("EMP-2024-001", "Siva Kumar Chundru", "c.siva@oryfolks.com", "Engineering", "manager@oryfolks.com");
        w.person("EMP-2024-005", "Neelakant", "u.neelakant@oryfolks.com", "Sales", "manager@oryfolks.com");
        w.person("EMP-2026-002", "somu", "somu@oryfolks.com", "Engineering", "manager2@oryfolks.com");
        w.person("EMP-2026-004", "Nitish", "nitish@oryfolks.com", "Engineering", "manager2@oryfolks.com");
        w.person("EMP002", "Priya Sharma", "priya.sharma@oryfolks.com", "Human Resources", "manager2@oryfolks.com");
        w.person("EMP003", "Arjun Reddy", "arjun.reddy@oryfolks.com", "Finance", "manager2@oryfolks.com");
        return w;
    }
}
