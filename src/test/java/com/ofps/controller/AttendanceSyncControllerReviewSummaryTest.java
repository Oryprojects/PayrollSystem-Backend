package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.*;
import com.ofps.service.PayPeriodCalculator;
import com.ofps.service.calc.LopCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * HR attendance review summary: 'Absent' is allocated paid leave (never loses pay), so a month rebuilt only from a
 * payroll record must not show its LOP days relabelled as absence, and paid leave alone must not raise "issues".
 */
class AttendanceSyncControllerReviewSummaryTest {

    private AttendanceSyncController controller;
    private PayrollRunRepository runRepo;
    private PayrollRecordRepository recordRepo;
    private PayrollAttendanceRecordRepository parRepo;

    @BeforeEach
    void setUp() {
        controller = new AttendanceSyncController();
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getMonthNumber("May")).thenReturn(5);
        when(calc.getPayPeriodStart(5, 2026)).thenReturn(LocalDate.of(2026, 4, 21));
        when(calc.getPayPeriodEnd(5, 2026)).thenReturn(LocalDate.of(2026, 5, 20));
        when(calc.getWorkingDaysInPeriod(5, 2026)).thenReturn(21);

        AttendanceRecordRepository attendanceRepo = mock(AttendanceRecordRepository.class);
        when(attendanceRepo.findByDateRange(any(), any())).thenReturn(List.of());

        Employee emp = new Employee();
        emp.setEmployeeId("EMP-1");
        emp.setName("Test Emp");
        emp.setStatus("Active");
        emp.setSalary(new BigDecimal("30000"));
        EmployeeRepository employeeRepo = mock(EmployeeRepository.class);
        when(employeeRepo.findAll()).thenReturn(List.of(emp));

        runRepo = mock(PayrollRunRepository.class);
        recordRepo = mock(PayrollRecordRepository.class);
        parRepo = mock(PayrollAttendanceRecordRepository.class);
        when(parRepo.findByRunIdAndDeletedFalse(any())).thenReturn(List.of());

        ReflectionTestUtils.setField(controller, "calculator", calc);
        ReflectionTestUtils.setField(controller, "attendanceRepo", attendanceRepo);
        ReflectionTestUtils.setField(controller, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(controller, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(controller, "payrollRecordRepository", recordRepo);
        ReflectionTestUtils.setField(controller, "payrollAttendanceRecordRepository", parRepo);
        LopCalculator lop = mock(LopCalculator.class);
        when(lop.calculate(anyDouble(), anyDouble(), anyInt(), anyInt())).thenReturn(0.0);
        ReflectionTestUtils.setField(controller, "lopCalculator", lop);
        ReflectionTestUtils.setField(controller, "compensationResolver", new com.ofps.service.CompensationResolver(
                org.mockito.Mockito.mock(com.ofps.repository.CompensationRequestRepository.class)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void payrollRecordOnlyMonthHasUnknownPaidLeaveNotLopRelabelled() {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20)))
                .thenReturn(Optional.of(run));
        PayrollRecord rec = new PayrollRecord();
        rec.setEmployeeId("EMP-1");
        rec.setPresentDays(18.0);   // a working-day figure (21 working days in the May fixture)
        rec.setLopDays(3.0);
        when(recordRepo.findByRunId(run.getId())).thenReturn(List.of(rec));

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        assertThat(row.get("absentDays")).isNull();          // unknown, not 3 and not a made-up 0
        assertThat(((Number) row.get("lopDays")).doubleValue()).isEqualTo(3.0);
        assertThat(row.get("hasIssues")).isEqualTo(true);    // because of the LOP
        assertThat(((Number) row.get("attendancePercentage")).doubleValue()).isEqualTo(85.7);   // 18 / (18 + 3)
    }

    @Test
    @SuppressWarnings("unchecked")
    void payrollRecordWithFullAttendanceIs100PercentNotDividedByTheCalendarCycle() {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20)))
                .thenReturn(Optional.of(run));
        PayrollRecord rec = new PayrollRecord();
        rec.setEmployeeId("EMP-1");
        rec.setPresentDays(23.0);   // days worked in a 23-working-day cycle: the live August data (BUG-011)
        rec.setLopDays(0.0);
        when(recordRepo.findByRunId(run.getId())).thenReturn(List.of(rec));

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        // used to be 23 / 31 calendar days = 74.2%
        assertThat(((Number) row.get("attendancePercentage")).doubleValue()).isEqualTo(100.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void dailyRecordsCountEveryStoredLopDayAsLossOfPay() {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20)))
                .thenReturn(Optional.of(run));
        AttendanceRecordRepository attendanceRepo =
                (AttendanceRecordRepository) ReflectionTestUtils.getField(controller, "attendanceRepo");
        when(attendanceRepo.findByDateRange(any(), any())).thenReturn(List.of(
                day("EMP-1", LocalDate.of(2026, 4, 22), "Present"),
                day("EMP-1", LocalDate.of(2026, 4, 23), "LOP"),         // a leave-without-pay day from the HRMS
                day("EMP-1", LocalDate.of(2026, 4, 24), "LOP"),
                day("EMP-1", LocalDate.of(2026, 4, 27), "Absent"),      // approved paid leave: never loses pay
                day("EMP-1", LocalDate.of(2026, 4, 28), "Half-Day")));  // other half is loss of pay

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        assertThat(row.get("dataSource")).isEqualTo("DAILY_RECORDS");
        assertThat(((Number) row.get("lopDays")).doubleValue()).isEqualTo(2.5);     // 2 LOP days + half of the half-day
        assertThat(((Number) row.get("absentDays")).doubleValue()).isEqualTo(1.0);  // paid leave is counted apart
        assertThat(row.get("hasIssues")).isEqualTo(true);
    }

    private static com.ofps.model.AttendanceRecord day(String emp, LocalDate date, String status) {
        com.ofps.model.AttendanceRecord r = new com.ofps.model.AttendanceRecord();
        r.setEmployeeId(emp);
        r.setAttendanceDate(date);
        r.setStatus(status);
        return r;
    }

    private Employee emp(String id, LocalDate join, LocalDate lastWorkingDay) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(id);
        e.setStatus("Active");
        e.setSalary(new BigDecimal("30000"));
        e.setJoinDate(join);
        e.setLastWorkingDay(lastWorkingDay);
        return e;
    }

    @Test
    void listsOnlyEmployeesOfThisCycleLikeTheTemplateAndUpload() {   // BuG-005
        EmployeeRepository employeeRepo = (EmployeeRepository) ReflectionTestUtils.getField(controller, "employeeRepo");
        when(employeeRepo.findAll()).thenReturn(List.of(
                emp("EMP-IN",     LocalDate.of(2024, 1, 1), null),
                emp("EMP-FUTURE", LocalDate.of(2026, 6, 1), null),                          // joins after the May cycle closes
                emp("EMP-GONE",   LocalDate.of(2023, 1, 1), LocalDate.of(2026, 3, 31))));   // left before it opens
        when(runRepo.findByCycleStartAndCycleEnd(any(), any())).thenReturn(Optional.empty());

        List<Map<String, Object>> rows = controller.getReviewSummary("May", 2026).getBody();

        assertThat(rows).extracting(r -> r.get("employeeId")).containsExactly("EMP-IN");
    }

    @Test
    @SuppressWarnings("unchecked")
    void paidLeaveAloneDoesNotRaiseIssues() {
        when(runRepo.findByCycleStartAndCycleEnd(any(), any())).thenReturn(Optional.empty());

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        assertThat(((Number) row.get("lopDays")).doubleValue()).isZero();
        assertThat(row.get("hasIssues")).isEqualTo(false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void attendanceRecordWithMorePresentThanWorkingDaysIsFlaggedAndPercentageStaysAtOrBelow100() {
        // HR-ATT-001: the card says 21 working days (May fixture) and the record says 22 present.
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20)))
                .thenReturn(Optional.of(run));
        com.ofps.model.PayrollAttendanceRecord par = new com.ofps.model.PayrollAttendanceRecord();
        par.setRunId(run.getId());
        par.setEmployeeId("EMP-1");
        par.setPresentDays(22.0);
        par.setAbsentDays(0.0);
        par.setLopDays(0.0);
        when(parRepo.findByRunIdAndDeletedFalse(run.getId())).thenReturn(List.of(par));

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        assertThat(row.get("presentExceedsWorkingDays")).isEqualTo(true);
        assertThat(row.get("hasIssues")).isEqualTo(true);
        assertThat(((Number) row.get("attendancePercentage")).doubleValue()).isEqualTo(100.0);   // was 104.8% (22 / 21)
    }

    @Test
    @SuppressWarnings("unchecked")
    void runRowWithCalendarBasedWorkingDaysIsShownOnTheCalendarsWorkingDays() {
        // Live May: header says 21 working days, the stored run row says 31 working days and 30 present / 1 LOP.
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20)))
                .thenReturn(Optional.of(run));
        com.ofps.model.PayrollAttendanceRecord par = new com.ofps.model.PayrollAttendanceRecord();
        par.setRunId(run.getId());
        par.setEmployeeId("EMP-1");
        par.setTotalWorkingDays(31);
        par.setPresentDays(30.0);
        par.setAbsentDays(0.0);
        par.setLopDays(1.0);
        when(parRepo.findByRunIdAndDeletedFalse(run.getId())).thenReturn(List.of(par));

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        assertThat(((Number) row.get("presentDays")).intValue()).isEqualTo(20);      // 21 working days - 1 LOP, not 30
        assertThat(((Number) row.get("workingDays")).intValue()).isEqualTo(21);
        assertThat(row.get("presentExceedsWorkingDays")).isEqualTo(true);            // still flagged: the stored row is stale
        assertThat(((Number) row.get("attendancePercentage")).doubleValue()).isEqualTo(95.2);   // 20 / (20 + 0 + 1)
    }

    @Test
    @SuppressWarnings("unchecked")
    void halfDayPresentIsShownAsFractionNotRoundedUp() {
        // HL: other half is LOP -> 20.5 present, 0.5 LOP on a 21-working-day month. The HR page used to round
        // 20.5 up to 21 while the Manager and Employee pages (and the pay run) said 20.5.
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20)))
                .thenReturn(Optional.of(run));
        com.ofps.model.PayrollAttendanceRecord par = new com.ofps.model.PayrollAttendanceRecord();
        par.setRunId(run.getId());
        par.setEmployeeId("EMP-1");
        par.setTotalWorkingDays(21);
        par.setPresentDays(20.5);
        par.setAbsentDays(0.0);
        par.setLopDays(0.5);
        when(parRepo.findByRunIdAndDeletedFalse(run.getId())).thenReturn(List.of(par));

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        assertThat(((Number) row.get("presentDays")).doubleValue()).isEqualTo(20.5);
        assertThat(((Number) row.get("attendancePercentage")).doubleValue()).isEqualTo(97.6);   // 20.5 / (20.5 + 0 + 0.5)
        assertThat(row.get("presentExceedsWorkingDays")).isEqualTo(false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void normalAttendanceRecordIsNotFlagged() {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20)))
                .thenReturn(Optional.of(run));
        com.ofps.model.PayrollAttendanceRecord par = new com.ofps.model.PayrollAttendanceRecord();
        par.setRunId(run.getId());
        par.setEmployeeId("EMP-1");
        par.setPresentDays(19.0);
        par.setAbsentDays(1.0);
        par.setLopDays(1.0);
        when(parRepo.findByRunIdAndDeletedFalse(run.getId())).thenReturn(List.of(par));

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        assertThat(row.get("presentExceedsWorkingDays")).isEqualTo(false);
        assertThat(((Number) row.get("attendancePercentage")).doubleValue()).isEqualTo(90.5);   // 19 / (19 + 1 + 1)
    }

    @Test
    @SuppressWarnings("unchecked")
    void seededCalendarDaysPaidAreShownOnTheWorkingDayBasis() {
        // HR-ATT-002 (May 2026): 21 working days, payroll record stores 31 "days paid" and 1 LOP.
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20)))
                .thenReturn(Optional.of(run));
        PayrollRecord rec = new PayrollRecord();
        rec.setEmployeeId("EMP-1");
        rec.setPresentDays(31.0);
        rec.setLopDays(1.0);
        when(recordRepo.findByRunId(run.getId())).thenReturn(List.of(rec));

        Map<String, Object> row = controller.getReviewSummary("May", 2026).getBody().get(0);

        assertThat(((Number) row.get("presentDays")).intValue()).isEqualTo(20);                    // was 31 beside "21 working days"
        assertThat(((Number) row.get("workingDaysInPeriod")).intValue()).isEqualTo(21);
        assertThat(((Number) row.get("attendancePercentage")).doubleValue()).isEqualTo(95.2);       // 20 / (20 + 1); old: 31 / 30 = 103.3%
        assertThat(((Number) row.get("attendancePercentage")).doubleValue()).isLessThanOrEqualTo(100.0);
        assertThat(row.get("presentExceedsWorkingDays")).isEqualTo(false);
    }
}
