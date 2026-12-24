package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.PayPeriodCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bug found 2026-08-21 during Employee Attendance testing: GET /api/employee/attendance
 * (and the shared helper it uses with getDashboardStats()) showed PayrollAttendanceRecord
 * rows regardless of the parent PayrollRun's status, despite its own javadoc claiming this
 * was "locked cycle data" — an employee could see mid-review attendance HR was still
 * editing in DRAFT/ATTENDANCE_REVIEW. Same "self-service is Locked-only" contract already
 * enforced for payslips (PayslipControllerSelfServiceLockTest). The synthetic 6-month
 * fake-data fallback for employees with nothing confirmed yet was also removed in the same
 * fix — verified here as "returns empty", which lets the frontend's real empty state show.
 */
class EmployeePanelControllerAttendanceLockTest {

    private EmployeePanelController ctrl;
    private UserRepository userRepo;
    private EmployeeRepository empRepo;
    private PayrollAttendanceRecordRepository parRepo;
    private PayrollRunRepository runRepo;
    private PayslipRepository payslipRepo;
    private com.ofps.repository.PayrollRecordRepository payrollRecordRepo;

    @BeforeEach
    void setUp() {
        userRepo = mock(UserRepository.class);
        empRepo = mock(EmployeeRepository.class);
        parRepo = mock(PayrollAttendanceRecordRepository.class);
        runRepo = mock(PayrollRunRepository.class);
        // The controller loads a month's runs in ONE findAllById; the tests stub findById per run,
        // so answer the batch call from those same stubs.
        when(runRepo.findAllById(org.mockito.ArgumentMatchers.<Iterable<java.util.UUID>>any())).thenAnswer(inv -> {
            java.util.List<PayrollRun> out = new java.util.ArrayList<>();
            for (java.util.UUID id : inv.<Iterable<java.util.UUID>>getArgument(0)) {
                runRepo.findById(id).ifPresent(out::add);
            }
            return out;
        });
        payslipRepo = mock(PayslipRepository.class);

        ctrl = new EmployeePanelController();
        ReflectionTestUtils.setField(ctrl, "userRepository", userRepo);
        ReflectionTestUtils.setField(ctrl, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(ctrl, "payrollAttendanceRecordRepository", parRepo);
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepo);
        payrollRecordRepo = mock(com.ofps.repository.PayrollRecordRepository.class);
        ReflectionTestUtils.setField(ctrl, "payrollRecordRepository", payrollRecordRepo);
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getWorkingDaysInPeriod(8, 2026)).thenReturn(23);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", calc);

        Employee e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setName("Asha");
        e.setEmail("asha@oryfolks.com");
        User u = new User();
        u.setUsername("asha");
        u.setEmail(e.getEmail());
        when(userRepo.findByUsername("asha")).thenReturn(Optional.of(u));
        when(empRepo.findByEmail(e.getEmail())).thenReturn(Optional.of(e));
    }

    private Principal principal() {
        return () -> "asha";
    }

    private PayrollAttendanceRecord parRecord(UUID runId) {
        PayrollAttendanceRecord par = new PayrollAttendanceRecord();
        par.setRunId(runId);
        par.setEmployeeId("EMP-1");
        par.setPresentDays(20.0);
        par.setAbsentDays(1.0);
        par.setLopDays(1.0);
        return par;
    }

    private PayrollRun run(UUID id, PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(id);
        r.setStatus(status);
        r.setMonth("March");
        r.setYear(2026);
        return r;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> attendance() {
        ResponseEntity<?> resp = ctrl.getAttendance(principal(), null, null);
        return (Map<String, Object>) resp.getBody();
    }

    @Test
    @DisplayName("A record tied to a DRAFT run is excluded entirely")
    void excludesRecordFromDraftRun() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.DRAFT)));
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records).isEmpty();
    }

    @Test
    @DisplayName("A record tied to an ATTENDANCE_LOCKED run is included")
    void includesRecordFromLockedRun() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.ATTENDANCE_LOCKED)));

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("status")).isEqualTo("Synced");
    }

    @Test
    @DisplayName("A record tied to a PAID (fully complete) run is included")
    void includesRecordFromPaidRun() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.PAID)));

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records).hasSize(1);
    }

    @Test
    @DisplayName("No PayrollAttendanceRecord at all and no Locked payslip: returns empty, not fabricated data")
    void noConfirmedDataAtAll_returnsEmpty() {
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records).isEmpty();
    }

    @Test
    @DisplayName("All PayrollAttendanceRecords unlocked, but a Locked payslip exists: falls through to the payslip")
    void allUnlocked_fallsThroughToLockedPayslip() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.DRAFT)));

        Payslip locked = new Payslip();
        locked.setEmployeeId("EMP-1");
        locked.setMonth("February");
        locked.setYear(2026);
        locked.setWorkingDays(22);
        locked.setLopDays(0.0);
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of(locked));

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("month")).isEqualTo("February");
        assertThat(records.get(0).get("status")).isEqualTo("Locked");
    }

    @Test
    @DisplayName("BUG-001: summary keeps half-days and carries the shared Attendance % (present / (present+absent+LOP))")
    @SuppressWarnings("unchecked")
    void summaryKeepsHalfDaysAndReturnsAttendancePercentage() {
        UUID runId = UUID.randomUUID();
        PayrollAttendanceRecord par = parRecord(runId);
        par.setPresentDays(20.5);
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.ATTENDANCE_LOCKED)));

        Map<String, Object> summary = (Map<String, Object>) attendance().get("summary");

        assertThat((Double) summary.get("present")).isEqualTo(20.5);
        assertThat((Double) summary.get("lop")).isEqualTo(1.0);
        // 20.5 / (20.5 + 1 + 1) = 91.1%; the old longValue() truncation gave 20/22 = 90.9%
        assertThat((Double) summary.get("attendancePercentage")).isEqualTo(91.1);
    }

    @Test
    @DisplayName("Pay cycle month and year roll over together at the cutoff day (Dec 21-25 used to keep the old year)")
    void resolvePayCycleRollsMonthAndYearTogether() {
        // cycle end day is 20 (21st prev month -> 20th pay month)
        assertThat(EmployeePanelController.resolvePayCycle(java.time.LocalDate.of(2026, 12, 20), 20)).containsExactly(12, 2026);
        assertThat(EmployeePanelController.resolvePayCycle(java.time.LocalDate.of(2026, 12, 21), 20)).containsExactly(1, 2027);
        assertThat(EmployeePanelController.resolvePayCycle(java.time.LocalDate.of(2026, 12, 23), 20)).containsExactly(1, 2027);
        assertThat(EmployeePanelController.resolvePayCycle(java.time.LocalDate.of(2026, 12, 31), 20)).containsExactly(1, 2027);
        assertThat(EmployeePanelController.resolvePayCycle(java.time.LocalDate.of(2027, 1, 20), 20)).containsExactly(1, 2027);
        assertThat(EmployeePanelController.resolvePayCycle(java.time.LocalDate.of(2026, 9, 29), 20)).containsExactly(10, 2026);
        assertThat(EmployeePanelController.resolvePayCycle(java.time.LocalDate.of(2026, 9, 5), 20)).containsExactly(9, 2026);
    }

    @Test
    @DisplayName("A re-run month with two locked records shows only the updated one")
    @SuppressWarnings("unchecked")
    void reRunMonthKeepsOnlyTheUpdatedRecord() {
        UUID oldRunId = UUID.randomUUID();
        UUID newRunId = UUID.randomUUID();
        PayrollAttendanceRecord oldPar = parRecord(oldRunId);   // 20 present
        PayrollAttendanceRecord newPar = parRecord(newRunId);
        newPar.setPresentDays(22.0);
        newPar.setAbsentDays(0.0);
        newPar.setLopDays(0.0);
        PayrollRun oldRun = run(oldRunId, PayrollRunStatus.ATTENDANCE_LOCKED);
        oldRun.setCycleEnd(java.time.LocalDate.of(2026, 3, 19));
        PayrollRun newRun = run(newRunId, PayrollRunStatus.ATTENDANCE_LOCKED);
        newRun.setCycleEnd(java.time.LocalDate.of(2026, 3, 20));
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(oldPar, newPar));
        when(runRepo.findById(oldRunId)).thenReturn(Optional.of(oldRun));
        when(runRepo.findById(newRunId)).thenReturn(Optional.of(newRun));

        Map<String, Object> resp = attendance();
        List<Map<String, Object>> records = (List<Map<String, Object>>) resp.get("records");
        Map<String, Object> summary = (Map<String, Object>) resp.get("summary");

        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("presentDays")).isEqualTo(22.0);
        assertThat((Double) summary.get("attendancePercentage")).isEqualTo(100.0);
    }

    @Test
    @DisplayName("GAP-A: a migration-seeded payslip (31 'working' days) shows present within the real working days, like HR and Manager")
    @SuppressWarnings("unchecked")
    void seededPayslipPresentNeverExceedsWorkingDays() {
        PayPeriodCalculator calc = (PayPeriodCalculator) ReflectionTestUtils.getField(ctrl, "payPeriodCalculator");
        when(calc.getWorkingDaysInPeriod(5, 2026)).thenReturn(21);
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        Payslip may = new Payslip();
        may.setEmployeeId("EMP-1");
        may.setMonth("May");
        may.setYear(2026);
        may.setWorkingDays(31);      // seeded rows store calendar days here
        may.setLopDays(2.0);
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of(may));

        ResponseEntity<?> resp = ctrl.getAttendance(principal(), 5, 2026);
        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        List<Map<String, Object>> records = (List<Map<String, Object>>) body.get("records");
        assertThat(records.get(0).get("presentDays")).isEqualTo(19.0);   // 21 working days - 2 LOP, not 29
        assertThat(records.get(0).get("lopDays")).isEqualTo(2.0);
        assertThat(((Map<String, Object>) body.get("summary")).get("attendancePercentage")).isEqualTo(90.5);
    }

    @Test
    @DisplayName("BUG-005: a month with only a payslip still appears when other months come from run records")
    @SuppressWarnings("unchecked")
    void payslipFillsAMonthThatHasNoRunRecord() {
        // March: confirmed run record. April: only a Locked payslip, no run record.
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.ATTENDANCE_LOCKED))); // March 2026
        com.ofps.model.Payslip april = new com.ofps.model.Payslip();
        april.setEmployeeId("EMP-1");
        april.setMonth("April");
        april.setYear(2026);
        april.setWorkingDays(22);
        april.setLopDays(1.0);
        com.ofps.model.Payslip marchDuplicate = new com.ofps.model.Payslip();   // March is already covered by the run
        marchDuplicate.setEmployeeId("EMP-1");
        marchDuplicate.setMonth("March");
        marchDuplicate.setYear(2026);
        marchDuplicate.setWorkingDays(22);
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", com.ofps.model.Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(april, marchDuplicate));

        // The whole history: March (run) + April (payslip), March not duplicated.
        List<Map<String, Object>> all = (List<Map<String, Object>>) attendance().get("records");
        assertThat(all).hasSize(2);

        // Selecting April returns the payslip-derived record: 22 working days - 1 LOP = 21 present.
        ResponseEntity<?> resp = ctrl.getAttendance(principal(), 4, 2026);
        List<Map<String, Object>> records = (List<Map<String, Object>>) ((Map<String, Object>) resp.getBody()).get("records");
        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("presentDays")).isEqualTo(21.0);
        assertThat(records.get(0).get("lopDays")).isEqualTo(1.0);
        // BUG-008: a payslip has no paid-leave count, so it must be "unknown" (key absent), not a made-up 0
        // sitting next to a LOP figure.
        assertThat(records.get(0)).doesNotContainKey("paidLeaveDays");
        assertThat(((Map<String, Object>) ((Map<String, Object>) resp.getBody()).get("summary")).get("paidLeaveKnown"))
                .isEqualTo(false);

        // Selecting March keeps the run record (20 present), not the payslip's.
        ResponseEntity<?> march = ctrl.getAttendance(principal(), 3, 2026);
        List<Map<String, Object>> marchRecords = (List<Map<String, Object>>) ((Map<String, Object>) march.getBody()).get("records");
        assertThat(marchRecords).hasSize(1);
        assertThat(marchRecords.get(0).get("presentDays")).isEqualTo(20.0);
        // a real run record does carry a paid-leave count (here 1 'A' day)
        assertThat(marchRecords.get(0).get("paidLeaveDays")).isEqualTo(1.0);
        assertThat(((Map<String, Object>) ((Map<String, Object>) march.getBody()).get("summary")).get("paidLeaveKnown"))
                .isEqualTo(true);
    }

    @Test
    @DisplayName("Paid leave on My Attendance (A days + half of each paid half-day) lowers Attendance % but never pay")
    @SuppressWarnings("unchecked")
    void paidLeaveIncludesPaidHalfDays_andCountsInAttendancePercentage() {
        UUID runId = UUID.randomUUID();
        PayrollAttendanceRecord par = parRecord(runId);
        par.setPresentDays(20.5);     // 20 P + the present half of one paid half-day
        par.setAbsentDays(1.5);       // paid leave: one full 'A' day + half of one HP half-day
        par.setPaidHalfDays(1);       // (the HP counter, informational)
        par.setLopDays(1.0);
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.ATTENDANCE_LOCKED)));

        Map<String, Object> resp = attendance();
        List<Map<String, Object>> records = (List<Map<String, Object>>) resp.get("records");
        Map<String, Object> summary = (Map<String, Object>) resp.get("summary");

        assertThat(records.get(0).get("paidLeaveDays")).isEqualTo(1.5);   // 1 + 0.5
        assertThat(summary.get("paidLeave")).isEqualTo(1.5);
        // 20.5 / (20.5 + 1.5 + 1) = 89.1% : days present out of all working days
        assertThat((Double) summary.get("attendancePercentage")).isEqualTo(89.1);
    }

    // ── BUG-011: tell the employee a synced-but-unlocked month is under review ───────────────────────
    @SuppressWarnings("unchecked")
    private Map<String, Object> attendanceFor(int month, int year) {
        return (Map<String, Object>) ctrl.getAttendance(principal(), month, year).getBody();
    }

    private PayrollRun augustRun(UUID id, PayrollRunStatus status) {
        PayrollRun r = run(id, status);
        r.setMonth("August");
        r.setYear(2026);
        return r;
    }

    @Test
    @DisplayName("BUG-011: synced August attendance on a run still in ATTENDANCE_REVIEW => empty records, underReview=true, no numbers")
    void unlockedMonthIsFlaggedUnderReviewWithoutLeakingNumbers() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(augustRun(runId, PayrollRunStatus.ATTENDANCE_REVIEW)));
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        Map<String, Object> body = attendanceFor(8, 2026);

        assertThat((List<?>) body.get("records")).isEmpty();
        assertThat(body.get("underReview")).isEqualTo(true);
        assertThat(((Map<String, Object>) body.get("summary")).get("total")).isEqualTo(0);
    }

    @Test
    @DisplayName("BUG-011: once the run is locked the month shows normally and is no longer 'under review'")
    void lockedMonthShowsRecordsAndIsNotUnderReview() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(augustRun(runId, PayrollRunStatus.ATTENDANCE_LOCKED)));

        Map<String, Object> body = attendanceFor(8, 2026);

        assertThat((List<?>) body.get("records")).hasSize(1);
        assertThat(body.get("underReview")).isEqualTo(false);
    }

    @Test
    @DisplayName("BUG-011: a different month's unlocked run does not make the selected month 'under review'")
    void otherMonthsUnlockedRunIsIgnored() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(augustRun(runId, PayrollRunStatus.DRAFT)));
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        assertThat(attendanceFor(7, 2026).get("underReview")).isEqualTo(false);
        assertThat(attendanceFor(8, 2025).get("underReview")).isEqualTo(false);
    }

    @Test
    @DisplayName("BUG-011: no synced attendance at all => plain empty state, not 'under review'")
    void nothingSyncedIsNotUnderReview() {
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        assertThat(attendanceFor(8, 2026).get("underReview")).isEqualTo(false);
    }

    // ── BUG-011: a PAID run with no attendance rows still shows its payroll-record figures to the employee ──
    private com.ofps.model.PayrollRecord payrollRecord(UUID runId, double present, double lop) {
        com.ofps.model.PayrollRecord r = new com.ofps.model.PayrollRecord();
        r.setRunId(runId);
        r.setEmployeeId("EMP-1");
        r.setPresentDays(present);
        r.setLopDays(lop);
        return r;
    }

    @Test
    @DisplayName("BUG-011: PAID run, no attendance rows, no payslip: employee sees the payroll record's present/LOP (paid leave unknown)")
    @SuppressWarnings("unchecked")
    void paidRunWithoutAttendanceRowsFallsBackToThePayrollRecord() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());
        when(payrollRecordRepo.findByEmployeeId("EMP-1")).thenReturn(List.of(payrollRecord(runId, 23.0, 0.0)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(augustRun(runId, PayrollRunStatus.PAID)));

        Map<String, Object> body = attendanceFor(8, 2026);
        List<Map<String, Object>> records = (List<Map<String, Object>>) body.get("records");

        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("presentDays")).isEqualTo(23.0);
        assertThat(records.get(0).get("lopDays")).isEqualTo(0.0);
        assertThat(records.get(0)).doesNotContainKey("paidLeaveDays");
        assertThat(((Map<String, Object>) body.get("summary")).get("attendancePercentage")).isEqualTo(100.0);
        assertThat(body.get("underReview")).isEqualTo(false);
    }

    @Test
    @DisplayName("BUG-011: a payroll record on a run that is not PAID yet is not shown to the employee")
    @SuppressWarnings("unchecked")
    void payrollRecordOfAnUnpaidRunIsNotShown() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());
        when(payrollRecordRepo.findByEmployeeId("EMP-1")).thenReturn(List.of(payrollRecord(runId, 23.0, 0.0)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(augustRun(runId, PayrollRunStatus.COMPUTED)));

        assertThat((List<?>) attendanceFor(8, 2026).get("records")).isEmpty();
    }

    @Test
    @DisplayName("HR-ATT-002: a PAID run's payroll record with calendar 'days paid' is shown within the working days")
    @SuppressWarnings("unchecked")
    void paidRunPayrollRecordWithCalendarDaysIsShownWithinWorkingDays() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());
        when(payrollRecordRepo.findByEmployeeId("EMP-1")).thenReturn(List.of(payrollRecord(runId, 31.0, 1.0)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(augustRun(runId, PayrollRunStatus.PAID)));

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendanceFor(8, 2026).get("records");

        assertThat(records.get(0).get("presentDays")).isEqualTo(22.0);   // 23 working days - 1 LOP, not 31
    }

    // ── BUG-005 (reopened): a payslip the employee can see must never be filtered out of its own month ─────────────

    private Payslip visiblePayslip(String month, int year, int workingDays, double lop) {
        Payslip ps = new Payslip();
        ps.setEmployeeId("EMP-1");
        ps.setMonth(month);
        ps.setYear(year);
        ps.setWorkingDays(workingDays);
        ps.setLopDays(lop);
        return ps;
    }

    @ParameterizedTest(name = "payslip month stored as \"{0}\" still fills August")
    @ValueSource(strings = {"August", "AUGUST", " august ", "Aug", "AUG", "8", "08"})
    @SuppressWarnings("unchecked")
    void payslipStoredWithAnyMonthSpelling_stillFillsItsOwnMonth(String stored) {
        // Historical imports stored months as "Aug" / "8". The payslips page reads them tolerantly and shows the
        // payslip; this page used Month.valueOf() on the raw text, dropped the row and said "No records for August".
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(visiblePayslip(stored, 2026, 23, 1.0)));

        Map<String, Object> body = attendanceFor(8, 2026);
        List<Map<String, Object>> records = (List<Map<String, Object>>) body.get("records");

        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("month")).isEqualTo("August");    // canonical, whatever was stored
        assertThat(records.get(0).get("presentDays")).isEqualTo(22.0);  // 23 working days - 1 LOP
        assertThat(records.get(0).get("lopDays")).isEqualTo(1.0);
        assertThat((List<?>) attendanceFor(7, 2026).get("records")).isEmpty();   // and only its own month
    }

    @ParameterizedTest(name = "seeded payslip stored as \"{0}\" is capped to the working days like \"July\"")
    @ValueSource(strings = {"July", "Jul", "JUL", "7", "07"})
    @SuppressWarnings("unchecked")
    void seededPayslipIsCappedToWorkingDaysWhateverTheMonthSpelling(String stored) {
        // A migration-seeded payslip stores calendar days (31) as "working days". The cap to the cycle's real working days
        // (21) needs the month as a number; with "Jul" it was not applied and the page said 29 present / 93.5% where HR and
        // Manager say 19 / 90.5%.
        PayPeriodCalculator calc = (PayPeriodCalculator) ReflectionTestUtils.getField(ctrl, "payPeriodCalculator");
        when(calc.getWorkingDaysInPeriod(7, 2026)).thenReturn(21);
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(visiblePayslip(stored, 2026, 31, 2.0)));

        Map<String, Object> body = attendanceFor(7, 2026);
        List<Map<String, Object>> records = (List<Map<String, Object>>) body.get("records");

        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("presentDays")).isEqualTo(19.0);   // 21 working days - 2 LOP, not 29
        assertThat(((Map<String, Object>) body.get("summary")).get("attendancePercentage")).isEqualTo(90.5);
    }

    @Test
    @DisplayName("an abbreviated month on a payslip does not duplicate a month the run records already cover")
    @SuppressWarnings("unchecked")
    void abbreviatedPayslipMonthDoesNotDuplicateARunRecordedMonth() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.ATTENDANCE_LOCKED)));   // March 2026
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(visiblePayslip("Mar", 2026, 22, 0.0)));

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("status")).isEqualTo("Synced");   // the run record wins, as for "March"
    }

    @Test
    @DisplayName("the unfiltered history is newest month first, so the page opens on the real newest month")
    @SuppressWarnings("unchecked")
    void historyIsListedNewestMonthFirst() {
        // March comes from a run record (added first), the rest from payslips in no particular order - the order in
        // which the tiers happen to add them must not decide which month the page opens on.
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run(runId, PayrollRunStatus.ATTENDANCE_LOCKED)));   // March 2026
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of(
                visiblePayslip("December", 2025, 22, 0.0),
                visiblePayslip("Aug", 2026, 23, 0.0),
                visiblePayslip("April", 2026, 22, 1.0),
                visiblePayslip("November", 2024, 22, 0.0)));

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records).extracting(r -> r.get("month") + " " + r.get("year")).containsExactly(
                "August 2026", "April 2026", "March 2026", "December 2025", "November 2024");
    }

    @Test
    @DisplayName("sortNewestMonthFirst: year then month; a row that is not a real month goes last; equal months keep their order")
    void sortNewestMonthFirst_orderRules() {
        java.util.List<Map<String, Object>> rows = new java.util.ArrayList<>(List.of(
                Map.<String, Object>of("month", "Latest", "year", 2026),
                Map.<String, Object>of("month", "January", "year", 2027),
                Map.<String, Object>of("month", "12", "year", 2026),
                Map.<String, Object>of("month", "Sept", "year", 2026),
                Map.<String, Object>of("month", "June", "year", "2026")));

        EmployeePanelController.sortNewestMonthFirst(rows);

        assertThat(rows).extracting(r -> r.get("month").toString())
                .containsExactly("January", "12", "Sept", "June", "Latest");
    }

    // ── BUG-008 (reopened): how the month's numbers tie to its pay cycle ──────────────────────────────────────

    @Test
    @DisplayName("a selected month carries its pay cycle: dates, calendar days (the LOP divisor), working days and the paid weekends/holidays")
    @SuppressWarnings("unchecked")
    void selectedMonthCarriesItsPayCycle() {
        PayPeriodCalculator calc = (PayPeriodCalculator) ReflectionTestUtils.getField(ctrl, "payPeriodCalculator");
        when(calc.getPayPeriodStart(5, 2026)).thenReturn(java.time.LocalDate.of(2026, 4, 21));
        when(calc.getPayPeriodEnd(5, 2026)).thenReturn(java.time.LocalDate.of(2026, 5, 20));
        when(calc.getCalendarDaysInPeriod(5, 2026)).thenReturn(30);
        when(calc.getWorkingDaysInPeriod(5, 2026)).thenReturn(21);
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(visiblePayslip("May", 2026, 31, 2.0)));

        Map<String, Object> cycle = (Map<String, Object>) attendanceFor(5, 2026).get("cycle");

        assertThat(cycle.get("start")).isEqualTo(java.time.LocalDate.of(2026, 4, 21));
        assertThat(cycle.get("end")).isEqualTo(java.time.LocalDate.of(2026, 5, 20));
        assertThat(cycle.get("calendarDays")).isEqualTo(30);
        assertThat(cycle.get("workingDays")).isEqualTo(21);
        assertThat(cycle.get("nonWorkingDays")).isEqualTo(9);
    }

    @Test
    @DisplayName("no cycle without a selected month, and none when the calculator knows nothing about it")
    void noCycleWithoutAMonthOrWithoutCycleData() {
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        assertThat(attendance()).doesNotContainKey("cycle");               // the unfiltered history
        assertThat(attendanceFor(5, 2026)).doesNotContainKey("cycle");     // the mocked calculator returns no dates
    }

    @Test
    @DisplayName("BUG-005 end to end: locked run for July, payslip-only August, nothing for September - each month answers for itself")
    @SuppressWarnings("unchecked")
    void eachMonthAnswersForItself() {
        UUID julyRun = UUID.randomUUID();
        PayrollRun july = run(julyRun, PayrollRunStatus.ATTENDANCE_LOCKED);
        july.setMonth("July");
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(julyRun)));
        when(runRepo.findById(julyRun)).thenReturn(Optional.of(july));
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(visiblePayslip("August", 2026, 23, 0.0)));

        assertThat((List<?>) attendanceFor(7, 2026).get("records")).hasSize(1);       // run record
        assertThat((List<?>) attendanceFor(8, 2026).get("records")).hasSize(1);       // payslip only: NOT "No records"
        Map<String, Object> september = attendanceFor(9, 2026);
        assertThat((List<?>) september.get("records")).isEmpty();                      // really nothing
        assertThat(september.get("underReview")).isEqualTo(false);
    }

    @Test
    @DisplayName("Seeded months store 'days paid' (30) as present: My Attendance shows the working days (21), like HR and Manager")
    @SuppressWarnings("unchecked")
    void seededCalendarDaysPaidAreCappedToTheWorkingDays() {
        UUID runId = UUID.randomUUID();
        PayrollAttendanceRecord par = new PayrollAttendanceRecord();
        par.setRunId(runId);
        par.setEmployeeId("EMP-1");
        par.setPresentDays(30.0);      // calendar days paid
        par.setAbsentDays(0.0);
        par.setLopDays(0.0);
        PayrollRun may = run(runId, PayrollRunStatus.PAID);
        may.setMonth("May");
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par));
        when(runRepo.findById(runId)).thenReturn(Optional.of(may));
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());
        PayPeriodCalculator calc = (PayPeriodCalculator) ReflectionTestUtils.getField(ctrl, "payPeriodCalculator");
        when(calc.getWorkingDaysInPeriod(5, 2026)).thenReturn(21);

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("presentDays")).isEqualTo(21.0);
    }

    @Test
    @DisplayName("Real working-day present counts are left exactly as recorded (with leave and LOP)")
    @SuppressWarnings("unchecked")
    void realPresentDaysAreNotTouched() {
        UUID runId = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(parRecord(runId)));   // 20 present, 1 leave, 1 LOP
        PayrollRun august = run(runId, PayrollRunStatus.PAID);
        august.setMonth("August");
        when(runRepo.findById(runId)).thenReturn(Optional.of(august));
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        List<Map<String, Object>> records = (List<Map<String, Object>>) attendance().get("records");

        assertThat(records.get(0).get("presentDays")).isEqualTo(20.0);
    }
}
