package com.ofps.controller;

import com.ofps.model.Employee;
import org.junit.jupiter.api.DisplayName;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.User;
import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.PayPeriodCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bugs found 2026-08-21 during Manager Dashboard testing:
 * 1. "Team Net Pay" hardcoded YearMonth.now() (the current calendar month) instead of
 *    using the same lastSyncedRun period the attendance figures on the SAME response
 *    already use — the 21st-20th pay cycle for "the current calendar month" is rarely
 *    PAID by the time it's current, so this KPI showed a misleading ₹0 while the rest of
 *    the response correctly reported the latest real period.
 * 2. getTeam() used a case-SENSITIVE reportingManager match (see the identical fix and
 *    fuller rationale in AuthorizationServiceCanManageDepartmentTest).
 */
class ManagerControllerTest {

    private ManagerController ctrl;
    private EmployeeRepository employeeRepository;
    private UserRepository userRepository;
    private PayslipRepository payslipRepository;
    private PayrollRunRepository payrollRunRepository;
    private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;
    private com.ofps.repository.AttendanceFlagRepository flagRepository;
    private PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;
    private com.ofps.service.NotificationService notificationService;
    private com.ofps.repository.CompanySettingsRepository companySettingsRepository;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        userRepository = mock(UserRepository.class);
        payslipRepository = mock(PayslipRepository.class);
        payrollRunRepository = mock(PayrollRunRepository.class);
        payrollAttendanceRecordRepository = mock(PayrollAttendanceRecordRepository.class);
        notificationService = mock(com.ofps.service.NotificationService.class);
        companySettingsRepository = mock(com.ofps.repository.CompanySettingsRepository.class);

        ctrl = new ManagerController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(ctrl, "userRepository", userRepository);
        ReflectionTestUtils.setField(ctrl, "attendanceRecordRepository", mock(AttendanceRecordRepository.class));
        ReflectionTestUtils.setField(ctrl, "attendancePeriodRepository", mock(AttendancePeriodRepository.class));
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepository);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", mock(PayPeriodCalculator.class));
        ReflectionTestUtils.setField(ctrl, "payrollAttendanceRecordRepository", payrollAttendanceRecordRepository);
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", payrollRunRepository);
        payrollRecordRepository = mock(com.ofps.repository.PayrollRecordRepository.class);
        ReflectionTestUtils.setField(ctrl, "payrollRecordRepository", payrollRecordRepository);
        flagRepository = mock(com.ofps.repository.AttendanceFlagRepository.class);
        when(flagRepository.save(org.mockito.ArgumentMatchers.any(com.ofps.model.AttendanceFlag.class)))
                .thenAnswer(i -> { com.ofps.model.AttendanceFlag f = i.getArgument(0); f.setId(7L); return f; });
        ReflectionTestUtils.setField(ctrl, "attendanceFlagRepository", flagRepository);
        ReflectionTestUtils.setField(ctrl, "notificationService", notificationService);
        ReflectionTestUtils.setField(ctrl, "companySettingsRepository", companySettingsRepository);

        User manager = new User();
        manager.setUsername("manager1");
        manager.setEmail("manager1@oryfolks.com");
        when(userRepository.findByUsername("manager1")).thenReturn(Optional.of(manager));
    }

    private Employee report(String id) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(id);
        e.setIsDeleted(false);
        return e;
    }

    @Test
    void dashboardStats_teamNetPayUsesTheLastPaidRun_notTodaysCalendarMonth() {
        when(employeeRepository.findByReportingManagerIgnoreCase("manager1@oryfolks.com"))
                .thenReturn(List.of(report("EMP-1")));

        // July 2026 is the last genuinely PAID run — the current calendar month
        // (whatever it is when this test runs) has no PAID run yet. Found 2026-09-11:
        // Team Net Pay used to key off lastSyncedRun (any run with synced attendance,
        // even still-DRAFT/PROCESSING), which showed ₹0 the moment a newer cycle had
        // attendance synced but hadn't actually been paid — no Payslip rows exist until
        // PAYMENT_INITIATED/PAID. Now matches Admin/HR: only a genuinely PAID run's real
        // payout is shown here, decoupled from whatever period attendance most recently synced.
        PayrollRun julyRun = new PayrollRun();
        julyRun.setId(UUID.randomUUID());
        julyRun.setMonth("July");
        julyRun.setYear(2026);
        julyRun.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        when(payrollRunRepository.findAllOrderByYearDesc()).thenReturn(List.of(julyRun));

        PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
        rec.setEmployeeId("EMP-1");
        rec.setPresentDays(20.0);
        rec.setAbsentDays(0.0);
        rec.setLopDays(0.0);
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(julyRun.getId()))
                .thenReturn(List.of(rec));

        Payslip julySlip = new Payslip();
        julySlip.setEmployeeId("EMP-1");
        julySlip.setNetSalary(java.math.BigDecimal.valueOf(50000));
        when(payslipRepository.findByMonthAndYear("July", 2026)).thenReturn(List.of(julySlip));   // one query for the month

        Map<String, Object> body = ctrl.getDashboardStats((Principal) () -> "manager1").getBody();

        assertThat(body.get("attendancePeriod")).isEqualTo("July 2026");
        assertThat(body.get("totalNetPay")).isEqualTo(50000.0);
        assertThat(body.get("netPayPeriod")).isEqualTo("July 2026");
        assertThat(body.get("payslipsFound")).isEqualTo(1);
    }

    @Test
    void getTeam_matchesReportingManagerRegardlessOfCase() {
        when(employeeRepository.findByReportingManagerIgnoreCase("manager1@oryfolks.com"))
                .thenReturn(List.of(report("EMP-1")));
        when(payrollRunRepository.findAllOrderByYearDesc()).thenReturn(List.of());

        Map<String, Object> body = ctrl.getDashboardStats((Principal) () -> "manager1").getBody();

        assertThat(body.get("teamSize")).isEqualTo(1);
    }

    // ── Ownership boundary on the four per-employee endpoints (found 2026-08-21: this
    // boundary was correct in the code — every endpoint independently re-checks
    // reportingManager against the JWT-derived manager email, not just the team LIST —
    // but had ZERO automated test coverage given the access-control stakes involved).
    // Also pins the isDeleted fix applied to getEmployeeAttendanceHistory/
    // getEmployeePayslips, which previously only checked reportingManager and let a
    // manager pull data for a soft-deleted former direct report. ─────────────────────────

    private Employee reportOf(String id, String reportingManager, boolean deleted) {
        Employee e = report(id);
        e.setReportingManager(reportingManager);
        e.setIsDeleted(deleted);
        return e;
    }

    @Test
    void teamMemberAttendanceDays_isOnlyForADirectReport_andIsTheStaffView() {
        com.ofps.service.EmployeeAttendanceDaysService days = mock(com.ofps.service.EmployeeAttendanceDaysService.class);
        ReflectionTestUtils.setField(ctrl, "attendanceDaysService", days);
        Employee mine = reportOf("EMP-MINE", "manager1@oryfolks.com", false);
        Employee other = reportOf("EMP-OTHER", "someone.else@oryfolks.com", false);
        Employee gone = reportOf("EMP-GONE", "manager1@oryfolks.com", true);
        when(employeeRepository.findByEmployeeId("EMP-MINE")).thenReturn(Optional.of(mine));
        when(employeeRepository.findByEmployeeId("EMP-OTHER")).thenReturn(Optional.of(other));
        when(employeeRepository.findByEmployeeId("EMP-GONE")).thenReturn(Optional.of(gone));
        com.ofps.dto.EmployeeAttendanceDaysDTO dto = new com.ofps.dto.EmployeeAttendanceDaysDTO();
        when(days.view(mine, 6, 2026, true)).thenReturn(dto);

        assertThat(ctrl.getTeamMemberAttendanceDays("EMP-MINE", 6, 2026, (Principal) () -> "manager1").getBody()).isSameAs(dto);
        assertThat(ctrl.getTeamMemberAttendanceDays("EMP-OTHER", 6, 2026, (Principal) () -> "manager1").getStatusCode().value()).isEqualTo(404);
        assertThat(ctrl.getTeamMemberAttendanceDays("EMP-GONE", 6, 2026, (Principal) () -> "manager1").getStatusCode().value()).isEqualTo(404);
        assertThat(ctrl.getTeamMemberAttendanceDays("EMP-MINE", 13, 2026, (Principal) () -> "manager1").getStatusCode().value()).isEqualTo(400);
        org.mockito.Mockito.verify(days, org.mockito.Mockito.never()).view(other, 6, 2026, true);
    }

    @Test
    void getTeamMember_refusesAnEmployeeNotOnThisManagersTeam() {
        when(employeeRepository.findByEmployeeId("EMP-OTHER"))
                .thenReturn(Optional.of(reportOf("EMP-OTHER", "someone.else@oryfolks.com", false)));

        var resp = ctrl.getTeamMember("EMP-OTHER", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void getTeamMember_refusesASoftDeletedFormerDirectReport() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", true)));

        var resp = ctrl.getTeamMember("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void getTeamMember_allowsAGenuineDirectReport_caseInsensitively() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "Manager1@OryFolks.com", false)));

        var resp = ctrl.getTeamMember("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().get("employeeId")).isEqualTo("EMP-1");
    }

    @Test
    void getEmployeeAttendanceHistory_refusesAnEmployeeNotOnThisManagersTeam() {
        when(employeeRepository.findByEmployeeId("EMP-OTHER"))
                .thenReturn(Optional.of(reportOf("EMP-OTHER", "someone.else@oryfolks.com", false)));

        var resp = ctrl.getEmployeeAttendanceHistory("EMP-OTHER", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void getEmployeeAttendanceHistory_refusesASoftDeletedFormerDirectReport() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", true)));

        var resp = ctrl.getEmployeeAttendanceHistory("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    // ── QA bug found 2026-08-21 (Final Phase design audit): getEmployeeAttendanceHistory
    // used to be a 5-tier fallback cascade — PayrollAttendanceRecord unfiltered by run
    // lock status, two AttendanceRecord shapes, an unfiltered Payslip fallback, and a
    // fabricated synthetic row set — the exact anti-pattern already fixed on the Employee
    // side. Consolidated to the same two-tier, Locked-only chain. ─────────────────────────

    private PayrollAttendanceRecord parRecordFor(String empId, UUID runId) {
        PayrollAttendanceRecord par = new PayrollAttendanceRecord();
        par.setRunId(runId);
        par.setEmployeeId(empId);
        par.setPresentDays(20.0);
        par.setAbsentDays(1.0);
        par.setLopDays(1.0);
        return par;
    }

    private PayrollRun runWithStatus(UUID id, com.ofps.model.PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(id);
        r.setStatus(status);
        r.setMonth("March");
        r.setYear(2026);
        return r;
    }

    @Test
    void getEmployeeAttendanceHistory_cappsPresentOfASeededPayslipToTheWorkingDays() {
        // GAP-A on the manager's employee history: a seeded month keeps the pay MONTH's length (31) in workingDays, so
        // 31 - 2 LOP read as 29 present beside 21 working days. The label stays "Present Days"; the number must be it.
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", false)));
        when(payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        PayPeriodCalculator calc = (PayPeriodCalculator) ReflectionTestUtils.getField(ctrl, "payPeriodCalculator");
        when(calc.workingDaysOf("May", 2026)).thenReturn(21);
        com.ofps.model.Payslip seeded = new com.ofps.model.Payslip();
        seeded.setEmployeeId("EMP-1");
        seeded.setMonth("May");
        seeded.setYear(2026);
        seeded.setWorkingDays(31);
        seeded.setLopDays(2.0);
        seeded.setStatus("PAID");
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", com.ofps.model.Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(seeded));

        @SuppressWarnings("unchecked")
        var rows = (List<java.util.Map<String, Object>>) ctrl.getEmployeeAttendanceHistory("EMP-1", (Principal) () -> "manager1").getBody();

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("presentDays")).isEqualTo(19.0);
        assertThat(rows.get(0).get("lopDays")).isEqualTo(2.0);
    }

    @Test
    void getEmployeeAttendanceHistory_excludesARecordFromAnUnlockedDraftRun() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", false)));
        UUID runId = UUID.randomUUID();
        when(payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse("EMP-1"))
                .thenReturn(List.of(parRecordFor("EMP-1", runId)));
        when(payrollRunRepository.findById(runId))
                .thenReturn(Optional.of(runWithStatus(runId, com.ofps.model.PayrollRunStatus.DRAFT)));
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        var resp = ctrl.getEmployeeAttendanceHistory("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody()).isEmpty();
    }

    @Test
    void getEmployeeAttendanceHistory_includesARecordFromAnAttendanceLockedRun() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", false)));
        UUID runId = UUID.randomUUID();
        when(payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse("EMP-1"))
                .thenReturn(List.of(parRecordFor("EMP-1", runId)));
        when(payrollRunRepository.findById(runId))
                .thenReturn(Optional.of(runWithStatus(runId, com.ofps.model.PayrollRunStatus.ATTENDANCE_LOCKED)));

        var resp = ctrl.getEmployeeAttendanceHistory("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getBody()).hasSize(1);
        assertThat(resp.getBody().get(0).get("status")).isEqualTo("Synced");
    }

    @Test
    void getEmployeeAttendanceHistory_fallsThroughToALockedPayslipWhenAllRunsAreUnlocked() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", false)));
        UUID runId = UUID.randomUUID();
        when(payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse("EMP-1"))
                .thenReturn(List.of(parRecordFor("EMP-1", runId)));
        when(payrollRunRepository.findById(runId))
                .thenReturn(Optional.of(runWithStatus(runId, com.ofps.model.PayrollRunStatus.DRAFT)));

        Payslip locked = new Payslip();
        locked.setEmployeeId("EMP-1");
        locked.setMonth("February");
        locked.setYear(2026);
        locked.setWorkingDays(22);
        locked.setLopDays(0.0);
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of(locked));

        var resp = ctrl.getEmployeeAttendanceHistory("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getBody()).hasSize(1);
        assertThat(resp.getBody().get(0).get("month")).isEqualTo("February");
        assertThat(resp.getBody().get(0).get("status")).isEqualTo("Locked");
    }

    // QA bug found 2026-09-07: this endpoint used to return EITHER tier 1
    // (PayrollAttendanceRecord) OR tier 2 (Locked payslips), never both — so an
    // employee with only a handful of recent months in PayrollAttendanceRecord (the
    // newer FSM table) but years of older Locked payslips only ever saw those few
    // recent months on "Attendance Trend (last 6 months)", with the real older
    // history silently dropped instead of filling the gap from tier 2.
    @Test
    void getEmployeeAttendanceHistory_mergesOlderLockedPayslipsWithRecentPayrollAttendanceRecords() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", false)));

        UUID runId = UUID.randomUUID();
        PayrollAttendanceRecord augustRec = parRecordFor("EMP-1", runId);
        when(payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse("EMP-1"))
                .thenReturn(List.of(augustRec));
        PayrollRun augustRun = new PayrollRun();
        augustRun.setId(runId);
        augustRun.setStatus(com.ofps.model.PayrollRunStatus.ATTENDANCE_LOCKED);
        augustRun.setMonth("August");
        augustRun.setYear(2026);
        when(payrollRunRepository.findById(runId)).thenReturn(Optional.of(augustRun));

        Payslip oldSlip = new Payslip();
        oldSlip.setEmployeeId("EMP-1");
        oldSlip.setMonth("January");
        oldSlip.setYear(2024);
        oldSlip.setWorkingDays(22);
        oldSlip.setLopDays(0.0);
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of(oldSlip));

        var resp = ctrl.getEmployeeAttendanceHistory("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getBody()).hasSize(2);
        // Newest first — matches the frontend's slice(0, N) "latest months" assumption.
        assertThat(resp.getBody().get(0).get("month")).isEqualTo("August");
        assertThat(resp.getBody().get(0).get("year")).isEqualTo(2026);
        assertThat(resp.getBody().get(0).get("status")).isEqualTo("Synced");
        assertThat(resp.getBody().get(1).get("month")).isEqualTo("January");
        assertThat(resp.getBody().get(1).get("year")).isEqualTo(2024);
        assertThat(resp.getBody().get(1).get("status")).isEqualTo("Locked");
        // A payslip has no paid-leave count: the payslip-built month must not carry a made-up 0 (BUG-008),
        // while the run-based month does carry the real figure.
        assertThat(resp.getBody().get(1)).doesNotContainKey("absentDays");
        assertThat(resp.getBody().get(0)).containsKey("absentDays");
    }

    // Tier 1 (PayrollAttendanceRecord) is the more detailed, run-linked source, so when
    // both tiers have a row for the SAME period, tier 1's figures must win rather than
    // being silently overwritten by tier 2's coarser Payslip-derived approximation.
    @Test
    void getEmployeeAttendanceHistory_tier1WinsOverTier2ForTheSamePeriod() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", false)));

        UUID runId = UUID.randomUUID();
        when(payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse("EMP-1"))
                .thenReturn(List.of(parRecordFor("EMP-1", runId))); // presentDays=20, absentDays=1, lopDays=1
        when(payrollRunRepository.findById(runId))
                .thenReturn(Optional.of(runWithStatus(runId, com.ofps.model.PayrollRunStatus.ATTENDANCE_LOCKED))); // March 2026

        Payslip sameSlip = new Payslip();
        sameSlip.setEmployeeId("EMP-1");
        sameSlip.setMonth("March");
        sameSlip.setYear(2026);
        sameSlip.setWorkingDays(31);
        sameSlip.setLopDays(5.0);
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of(sameSlip));

        var resp = ctrl.getEmployeeAttendanceHistory("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getBody()).hasSize(1);
        assertThat(resp.getBody().get(0).get("status")).isEqualTo("Synced");
        assertThat(resp.getBody().get(0).get("presentDays")).isEqualTo(20.0);
    }

    @Test
    void getEmployeeAttendanceHistory_returnsEmptyRatherThanFabricatedDataWhenNothingConfirmed() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", false)));
        when(payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        var resp = ctrl.getEmployeeAttendanceHistory("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody()).isEmpty();
    }

    @Test
    void getEmployeePayslips_refusesAnEmployeeNotOnThisManagersTeam() {
        when(employeeRepository.findByEmployeeId("EMP-OTHER"))
                .thenReturn(Optional.of(reportOf("EMP-OTHER", "someone.else@oryfolks.com", false)));

        var resp = ctrl.getEmployeePayslips("EMP-OTHER", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void getEmployeePayslips_refusesASoftDeletedFormerDirectReport() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", true)));

        var resp = ctrl.getEmployeePayslips("EMP-1", (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void flagAttendance_noteOverTheLimitIsA400_andNothingIsSavedOrSent() {
        var tooLong = "n".repeat(com.ofps.common.NoteText.MAX + 1);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ctrl.flagAttendance(
                        Map.of("employeeId", "EMP-1", "month", "August", "reason", tooLong), (Principal) () -> "manager1"))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        org.mockito.Mockito.verify(notificationService, org.mockito.Mockito.never())
                .notifyByEmail(any(), any(), any(), any(), any(), any());
    }

    @Test
    void flagAttendance_refusesAnEmployeeNotOnThisManagersTeam() {
        when(employeeRepository.findByEmployeeId("EMP-OTHER"))
                .thenReturn(Optional.of(reportOf("EMP-OTHER", "someone.else@oryfolks.com", false)));

        var resp = ctrl.flagAttendance(Map.of("employeeId", "EMP-OTHER", "month", "August", "reason", "test"),
                (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        org.mockito.Mockito.verify(notificationService, org.mockito.Mockito.never())
                .notifyByEmail(any(), any(), any(), any(), any(), any());
    }

    // ── Found 2026-08-21: flagAttendance used to only System.out.printf the flag and
    // claim "HR team has been notified" — nobody actually was. Now routes through
    // NotificationService.notifyByEmail using CompanySettings.hrAlertEmail. ────────────

    // 2026-12-10: the whole HR team is told (the Settings address and every HR login), which NotificationService.hrTeamEmails
    // resolves and NotificationServiceTest pins; here only that the team is told.
    @Test
    void flagAttendance_actuallyNotifiesHrOnAGenuineDirectReport() {
        when(employeeRepository.findByEmployeeId("EMP-1"))
                .thenReturn(Optional.of(reportOf("EMP-1", "manager1@oryfolks.com", false)));

        var resp = ctrl.flagAttendance(
                Map.of("employeeId", "EMP-1", "month", "August 2026", "reason", "Unexplained absences"),
                (Principal) () -> "manager1");

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        org.mockito.Mockito.verify(notificationService).notifyHrTeam(
                org.mockito.ArgumentMatchers.eq(com.ofps.model.NotificationPreference.Category.GENERAL),
                any(), any(), any(), org.mockito.ArgumentMatchers.eq("EMP-1"));
    }

    // ── BUG-011: manager Team Attendance finds the run by cycle dates when the month/year label doesn't match ──
    @Test
    @SuppressWarnings("unchecked")
    void teamAttendance_fallsBackToTheCycleWindowWhenTheRunsMonthLabelDoesNotMatch() {
        when(employeeRepository.findByReportingManagerIgnoreCase("manager1@oryfolks.com"))
                .thenReturn(List.of(report("EMP-1")));
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        java.time.LocalDate start = java.time.LocalDate.of(2026, 7, 21), end = java.time.LocalDate.of(2026, 8, 20);
        when(calc.getPayPeriodStart(8, 2026)).thenReturn(start);
        when(calc.getPayPeriodEnd(8, 2026)).thenReturn(end);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", calc);

        java.util.UUID runId = java.util.UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(runId);
        run.setStatus(com.ofps.model.PayrollRunStatus.ATTENDANCE_REVIEW);
        run.setMonth("Aug");                      // label that does not equal "August"
        run.setYear(2026);
        when(payrollRunRepository.findByMonthAndYear("August", 2026)).thenReturn(Optional.empty());
        when(payrollRunRepository.findByCycleStartAndCycleEnd(start, end)).thenReturn(Optional.of(run));
        PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
        rec.setRunId(runId);
        rec.setEmployeeId("EMP-1");
        rec.setPresentDays(19.0);
        rec.setLopDays(1.0);
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(runId)).thenReturn(List.of(rec));

        List<Map<String, Object>> rows = ctrl.getTeamAttendance(8, 2026, () -> "manager1").getBody();

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("hasData")).isEqualTo(true);
        assertThat(rows.get(0).get("presentDays")).isEqualTo(19.0);
    }

    /** The month of August 2026 with a run, its attendance rows carrying the given sources, and a LOCKED period saying AUTO_SYNC. */
    @SuppressWarnings("unchecked")
    private String bannerSourceFor(String... rowSources) {
        List<Employee> team = new java.util.ArrayList<>();
        for (int i = 0; i < rowSources.length; i++) team.add(report("EMP-" + (i + 1)));
        when(employeeRepository.findByReportingManagerIgnoreCase("manager1@oryfolks.com")).thenReturn(team);
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getPayPeriodStart(8, 2026)).thenReturn(java.time.LocalDate.of(2026, 7, 21));
        when(calc.getPayPeriodEnd(8, 2026)).thenReturn(java.time.LocalDate.of(2026, 8, 20));
        when(calc.getWorkingDaysInPeriod(8, 2026)).thenReturn(23);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", calc);
        java.util.UUID runId = java.util.UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(runId);
        run.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        run.setMonth("August");
        run.setYear(2026);
        when(payrollRunRepository.findByMonthAndYear("August", 2026)).thenReturn(Optional.of(run));
        List<PayrollAttendanceRecord> recs = new java.util.ArrayList<>();
        for (int i = 0; i < rowSources.length; i++) {
            PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
            rec.setRunId(runId);
            rec.setEmployeeId("EMP-" + (i + 1));
            rec.setPresentDays(23.0);
            rec.setLopDays(0.0);
            rec.setSyncSource(rowSources[i]);
            recs.add(rec);
        }
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(runId)).thenReturn(recs);
        // Locking a month writes this constant on the period, whatever the source of the rows was.
        com.ofps.model.AttendancePeriod period = new com.ofps.model.AttendancePeriod();
        period.setStatus("LOCKED");
        period.setSyncSource("AUTO_SYNC");
        AttendancePeriodRepository periods = (AttendancePeriodRepository) ReflectionTestUtils.getField(ctrl, "attendancePeriodRepository");
        when(periods.findByPayMonthAndPayYear("August", 2026)).thenReturn(Optional.of(period));

        List<Map<String, Object>> rows = ctrl.getTeamAttendance(8, 2026, () -> "manager1").getBody();
        return (String) rows.get(0).get("periodSyncSource");
    }

    @Test
    @DisplayName("a locked month uploaded from Excel says Excel, not the AUTO_SYNC the lock writes on the period")
    void teamAttendance_bannerSaysExcelForAnExcelMonth() {
        assertThat(bannerSourceFor("EXCEL_UPLOAD", "EXCEL_UPLOAD")).isEqualTo("EXCEL_UPLOAD");
    }

    @Test
    @DisplayName("a locked month pulled from the HRMS still says HRMS")
    void teamAttendance_bannerSaysHrmsForAnHrmsMonth() {
        assertThat(bannerSourceFor("HRMS", "HRMS")).isEqualTo("HRMS");
    }

    @Test
    @DisplayName("one row edited by hand does not rename a whole month: the commonest source wins")
    void teamAttendance_bannerFollowsTheCommonestSource() {
        assertThat(bannerSourceFor("MANUAL", "EXCEL_UPLOAD", "EXCEL_UPLOAD")).isEqualTo("EXCEL_UPLOAD");
    }

    @Test
    @SuppressWarnings("unchecked")
    void teamAttendance_usesThePayrollRecordWhenTheRunHasNoAttendanceRows() {
        when(employeeRepository.findByReportingManagerIgnoreCase("manager1@oryfolks.com"))
                .thenReturn(List.of(report("EMP-1")));
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getPayPeriodStart(8, 2026)).thenReturn(java.time.LocalDate.of(2026, 7, 21));
        when(calc.getPayPeriodEnd(8, 2026)).thenReturn(java.time.LocalDate.of(2026, 8, 20));
        when(calc.getWorkingDaysInPeriod(8, 2026)).thenReturn(23);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", calc);
        java.util.UUID runId = java.util.UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(runId);
        run.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        run.setMonth("August");
        run.setYear(2026);
        when(payrollRunRepository.findByMonthAndYear("August", 2026)).thenReturn(Optional.of(run));
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(runId)).thenReturn(List.of());
        com.ofps.model.PayrollRecord pr = new com.ofps.model.PayrollRecord();
        pr.setEmployeeId("EMP-1");
        pr.setPresentDays(23.0);
        pr.setLopDays(0.0);
        when(payrollRecordRepository.findByRunId(runId)).thenReturn(List.of(pr));

        List<Map<String, Object>> rows = ctrl.getTeamAttendance(8, 2026, () -> "manager1").getBody();

        // used to be "No Data" for the whole team although HR and Admin showed August
        assertThat(rows.get(0).get("hasData")).isEqualTo(true);
        assertThat(rows.get(0).get("presentDays")).isEqualTo(23.0);
        assertThat(rows.get(0).get("attendanceRate")).isEqualTo(100.0);
        assertThat(rows.get(0)).doesNotContainKey("absentDays");   // unknown, not a made-up 0
        assertThat(rows.get(0).get("source")).isEqualTo("PAYROLL_RECORD");
        // the banner above the table must not say "not synced" over data that is shown
        assertThat(rows.get(0).get("periodSyncSource")).isEqualTo("PAYROLL_RECORD");
        assertThat(rows.get(0).get("periodStatus")).isEqualTo("PAID");
    }

    @Test
    @SuppressWarnings("unchecked")
    void teamAttendance_seededCalendarDaysPaidAreShownOnTheWorkingDayBasis() {
        when(employeeRepository.findByReportingManagerIgnoreCase("manager1@oryfolks.com"))
                .thenReturn(List.of(report("EMP-1")));
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getPayPeriodStart(5, 2026)).thenReturn(java.time.LocalDate.of(2026, 4, 21));
        when(calc.getPayPeriodEnd(5, 2026)).thenReturn(java.time.LocalDate.of(2026, 5, 20));
        when(calc.getWorkingDaysInPeriod(5, 2026)).thenReturn(21);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", calc);
        java.util.UUID runId = java.util.UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(runId);
        run.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        run.setMonth("May");
        run.setYear(2026);
        when(payrollRunRepository.findByMonthAndYear("May", 2026)).thenReturn(Optional.of(run));
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(runId)).thenReturn(List.of());
        com.ofps.model.PayrollRecord pr = new com.ofps.model.PayrollRecord();
        pr.setEmployeeId("EMP-1");
        pr.setPresentDays(31.0);   // seeded "days paid"
        pr.setLopDays(0.0);
        when(payrollRecordRepository.findByRunId(runId)).thenReturn(List.of(pr));

        List<Map<String, Object>> rows = ctrl.getTeamAttendance(5, 2026, () -> "manager1").getBody();

        assertThat(rows.get(0).get("presentDays")).isEqualTo(21.0);   // not 31 of 21 working days
        assertThat(rows.get(0).get("attendanceRate")).isEqualTo(100.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void teamAttendance_flagsRecordedPresentDaysAboveTheWorkingDays_onlyForThatRow() {
        // UI-MGR-ATT-004: the shown figure is capped, so without a flag the manager never learns the sheet said 31 of 22.
        when(employeeRepository.findByReportingManagerIgnoreCase("manager1@oryfolks.com"))
                .thenReturn(List.of(report("EMP-1"), report("EMP-2")));
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getPayPeriodStart(7, 2026)).thenReturn(java.time.LocalDate.of(2026, 6, 21));
        when(calc.getPayPeriodEnd(7, 2026)).thenReturn(java.time.LocalDate.of(2026, 7, 20));
        when(calc.getWorkingDaysInPeriod(7, 2026)).thenReturn(22);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", calc);
        java.util.UUID runId = java.util.UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(runId);
        run.setStatus(com.ofps.model.PayrollRunStatus.ATTENDANCE_REVIEW);
        run.setMonth("July");
        run.setYear(2026);
        when(payrollRunRepository.findByMonthAndYear("July", 2026)).thenReturn(Optional.of(run));
        PayrollAttendanceRecord bad = new PayrollAttendanceRecord();
        bad.setRunId(runId);
        bad.setEmployeeId("EMP-1");
        bad.setPresentDays(31.0);
        bad.setLopDays(0.0);
        PayrollAttendanceRecord ok = new PayrollAttendanceRecord();
        ok.setRunId(runId);
        ok.setEmployeeId("EMP-2");
        ok.setPresentDays(22.0);
        ok.setLopDays(0.0);
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(runId)).thenReturn(List.of(bad, ok));

        List<Map<String, Object>> rows = ctrl.getTeamAttendance(7, 2026, () -> "manager1").getBody();

        Map<String, Object> r1 = rows.stream().filter(r -> "EMP-1".equals(r.get("employeeId"))).findFirst().orElseThrow();
        Map<String, Object> r2 = rows.stream().filter(r -> "EMP-2".equals(r.get("employeeId"))).findFirst().orElseThrow();
        assertThat(r1.get("presentExceedsWorkingDays")).isEqualTo(true);
        assertThat(r1.get("recordedPresentDays")).isEqualTo(31.0);
        assertThat(r1.get("presentDays")).isEqualTo(22.0);               // still shown on the working-day basis
        assertThat(r1.get("workingDays")).isEqualTo(22);
        assertThat(r2.get("presentExceedsWorkingDays")).isEqualTo(false);   // exactly the working days is fine
    }

    @Test
    void dashboardStats_netPayIsExactAndNamesItsOwnPayMonth_whenAttendanceMonthIsNewer() {
        // MGR-DASH-001: attendance KPIs come from the newest synced run (August, still DRAFT) while Team Net Pay comes
        // from the last PAID run (July). The response must say which month the money belongs to, and add the payslips
        // to the paisa so it equals the Team Payslips page total.
        when(employeeRepository.findByReportingManagerIgnoreCase("manager1@oryfolks.com"))
                .thenReturn(List.of(report("EMP-1"), report("EMP-2")));
        PayrollRun july = new PayrollRun();
        july.setId(UUID.randomUUID());
        july.setMonth("July");
        july.setYear(2026);
        july.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        PayrollRun august = new PayrollRun();
        august.setId(UUID.randomUUID());
        august.setMonth("August");
        august.setYear(2026);
        august.setStatus(com.ofps.model.PayrollRunStatus.DRAFT);
        when(payrollRunRepository.findAllOrderByYearDesc()).thenReturn(List.of(july, august));
        PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
        rec.setEmployeeId("EMP-1");
        rec.setPresentDays(20.0);
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(august.getId())).thenReturn(List.of(rec));

        Payslip s1 = new Payslip();
        s1.setEmployeeId("EMP-1");
        s1.setNetSalary(new java.math.BigDecimal("12345.67"));
        Payslip s2 = new Payslip();
        s2.setEmployeeId("EMP-2");
        s2.setNetSalary(new java.math.BigDecimal("100.01"));
        when(payslipRepository.findByMonthAndYear("July", 2026)).thenReturn(List.of(s1, s2));

        Map<String, Object> body = ctrl.getDashboardStats((Principal) () -> "manager1").getBody();

        assertThat(body.get("attendancePeriod")).isEqualTo("August 2026");      // attendance cards
        assertThat(body.get("netPayPeriod")).isEqualTo("July 2026");             // Net Pay card names its own month
        assertThat(body.get("netPayMonth")).isEqualTo("July");
        assertThat(body.get("netPayYear")).isEqualTo(2026);
        assertThat(body.get("totalNetPay")).isEqualTo(12445.68);                 // exact, not rounded to 12446
        assertThat(body.get("payslipsFound")).isEqualTo(2);
    }

    // ── MGR-ATT-003: a manager's flag is a stored HR queue entry, not only a notification ──
    private Employee reportOf(String id, String name, String managerEmail) {
        Employee e = report(id);
        e.setName(name);
        e.setReportingManager(managerEmail);
        return e;
    }

    @Test
    void flagAttendance_savesAQueueEntryWithEmployeePeriodNoteAndManager() {
        when(employeeRepository.findByEmployeeId("EMP-DEMO")).thenReturn(Optional.of(reportOf("EMP-DEMO", "Demo Employee", "manager1@oryfolks.com")));

        var resp = ctrl.flagAttendance(Map.of("employeeId", "EMP-DEMO", "month", "July 2026",
                "reason", "  Present days (31) exceeds total calendar days (22). Please investigate. "), () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody().get("flagId")).isEqualTo("7");
        org.mockito.ArgumentCaptor<com.ofps.model.AttendanceFlag> cap = org.mockito.ArgumentCaptor.forClass(com.ofps.model.AttendanceFlag.class);
        org.mockito.Mockito.verify(flagRepository).save(cap.capture());
        com.ofps.model.AttendanceFlag f = cap.getValue();
        assertThat(f.getEmployeeId()).isEqualTo("EMP-DEMO");
        assertThat(f.getEmployeeName()).isEqualTo("Demo Employee");
        assertThat(f.getPeriodLabel()).isEqualTo("July 2026");
        assertThat(f.getPeriodMonth()).isEqualTo("July");
        assertThat(f.getPeriodYear()).isEqualTo(2026);
        assertThat(f.getManagerEmail()).isEqualTo("manager1@oryfolks.com");
        assertThat(f.getManagerNote()).isEqualTo("Present days (31) exceeds total calendar days (22). Please investigate.");
        assertThat(f.getStatus()).isEqualTo("OPEN");
    }

    @Test
    void flagAttendance_stillSavedWhenTheHeadsUpNotificationFails() {
        when(employeeRepository.findByEmployeeId("EMP-DEMO")).thenReturn(Optional.of(reportOf("EMP-DEMO", "Demo Employee", "manager1@oryfolks.com")));
        org.mockito.Mockito.doThrow(new RuntimeException("smtp down")).when(notificationService)
                .notifyByEmail(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

        var resp = ctrl.flagAttendance(Map.of("employeeId", "EMP-DEMO", "month", "July 2026", "reason", "check"), () -> "manager1");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);   // the flag is recorded; a mail problem is not a failed flag
        org.mockito.Mockito.verify(flagRepository).save(org.mockito.ArgumentMatchers.any(com.ofps.model.AttendanceFlag.class));
    }

    @Test
    void flagAttendance_requiresANoteAndAPeriod_andOnlyForYourOwnReports() {
        when(employeeRepository.findByEmployeeId("EMP-DEMO")).thenReturn(Optional.of(reportOf("EMP-DEMO", "Demo Employee", "manager1@oryfolks.com")));
        when(employeeRepository.findByEmployeeId("EMP-X")).thenReturn(Optional.of(reportOf("EMP-X", "Other", "someone.else@oryfolks.com")));

        assertThat(ctrl.flagAttendance(Map.of("employeeId", "EMP-DEMO", "month", "July 2026", "reason", " "), () -> "manager1")
                .getStatusCode().value()).isEqualTo(400);
        assertThat(ctrl.flagAttendance(Map.of("employeeId", "EMP-DEMO", "reason", "x"), () -> "manager1")
                .getStatusCode().value()).isEqualTo(400);
        assertThat(ctrl.flagAttendance(Map.of("employeeId", "EMP-X", "month", "July 2026", "reason", "x"), () -> "manager1")
                .getStatusCode().value()).isEqualTo(403);
        org.mockito.Mockito.verify(flagRepository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any(com.ofps.model.AttendanceFlag.class));
    }

    // ── Paid Days on the manager's payslip list = what the payslip PDF prints (owner rule, 2026-12-15):
    // all calendar days of the cycle, weekends and holidays included, minus LOP; a joiner only from the joining date. ──

    private static Payslip slip(String month, int year, String status, Integer workingDays, Integer span, double lop) {
        Payslip p = new Payslip();
        p.setMonth(month);
        p.setYear(year);
        p.setStatus(status);
        p.setWorkingDays(workingDays);
        p.setTotalCalendarDaysInPeriod(span);
        p.setLopDays(lop);
        return p;
    }

    private Map<String, Object> payslipRow(Employee e, String month) {
        when(employeeRepository.findByEmployeeId(e.getEmployeeId())).thenReturn(Optional.of(e));
        var rows = ctrl.getEmployeePayslips(e.getEmployeeId(), (Principal) () -> "manager1").getBody();
        return rows.stream().filter(r -> month.equals(r.get("month"))).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("Paid Days is the cycle's calendar days minus LOP, not the Mon-Fri count: 23 working days and 2 LOP in a 30-day cycle is 28 paid")
    void employeePayslips_paidDaysAreCalendarDaysMinusLop() {
        Employee e = reportOf("EMP-1", "manager1@oryfolks.com", false);
        when(payslipRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(slip("December", 2026, "Locked", 23, 30, 2.0)));

        Map<String, Object> row = payslipRow(e, "December");

        assertThat(row.get("workingDays")).isEqualTo(23);
        assertThat(row.get("cycleDays")).isEqualTo(30);
        assertThat(row.get("paidDays")).isEqualTo(28.0);
        assertThat((Double) row.get("paidDays") + (Double) row.get("lopDays")).isEqualTo(30.0);
    }

    @Test
    @DisplayName("A mid-cycle joiner is paid from the joining date: joined 5 Oct in a 30-day cycle, 1 LOP -> 15 paid")
    void employeePayslips_aJoinerCountsOnlyDaysFromTheJoiningDate() {
        Employee e = reportOf("EMP-NEW", "manager1@oryfolks.com", false);
        e.setJoinDate(java.time.LocalDate.of(2026, 10, 5));
        when(payslipRepository.findByEmployeeId("EMP-NEW")).thenReturn(List.of(slip("October", 2026, "Locked", 12, 30, 1.0)));

        Map<String, Object> row = payslipRow(e, "October");

        assertThat(row.get("paidDays")).isEqualTo(15.0);
        assertThat(row.get("cycleDays")).isEqualTo(30);
    }

    @Test
    @DisplayName("After the Admin changes the cycle, a seeded month is counted on the cycle in force for it (JAN 2027 under DAY_25 is 36 days)")
    void employeePayslips_followAChangedCycle() {
        Employee e = reportOf("EMP-1", "manager1@oryfolks.com", false);
        when(payslipRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(
                slip("January", 2027, "PAID", 31, null, 1.0),
                slip("February", 2027, "PAID", 28, null, 0.0),
                slip("December", 2026, "PAID", 31, null, 0.0)));
        com.ofps.service.PayPeriodCalculator.useSchedule(new com.ofps.service.PayCycleSchedule(
                Map.of(java.time.YearMonth.of(2027, 1), com.ofps.service.PayCycleRule.DAY_25)));
        try {
            Map<String, Object> jan = payslipRow(e, "January");
            Map<String, Object> feb = payslipRow(e, "February");
            Map<String, Object> dec = payslipRow(e, "December");

            assertThat(jan.get("cycleDays")).as("21 Dec - 25 Jan, the one longer month").isEqualTo(36);
            assertThat(jan.get("paidDays")).isEqualTo(35.0);
            assertThat(feb.get("cycleDays")).as("26 Jan - 25 Feb").isEqualTo(31);
            assertThat(feb.get("paidDays")).isEqualTo(31.0);
            assertThat(dec.get("cycleDays")).as("before the change: 21 Nov - 20 Dec").isEqualTo(30);
        } finally {
            com.ofps.service.PayPeriodCalculator.useSchedule(com.ofps.service.PayCycleSchedule.DEFAULT);
        }
    }
}
