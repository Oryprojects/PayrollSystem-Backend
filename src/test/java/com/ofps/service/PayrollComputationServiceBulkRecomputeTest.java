package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.dto.TaxCalculationResult;
import com.ofps.dto.payroll.PayrollComputationResultDTO;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAdjustmentRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.service.calc.LopCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Found 2026-10-18: {@code computeAll} (and the in-place PAID recompute) deleted every record and rebuilt it with
 * {@code computeRecord}, never reading {@code payroll_adjustments}. After a manager rejected a run and an admin recomputed it,
 * a bonus the manager had applied stayed listed as applied (with an Undo button) but was no longer in the record, the payslip or
 * the bank file. The single-employee paths already re-folded; the whole-run path did not.
 */
class PayrollComputationServiceBulkRecomputeTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollComputationService svc;
    private PayrollRecordRepository recordRepository;
    private PayrollAdjustmentRepository adjustmentRepository;
    private PayrollAttendanceRecordRepository attendanceRepo;
    private PayrollRunRepository runRepository;
    private PayrollRun run;

    @BeforeEach
    void setUp() {
        PayrollRunService runService = mock(PayrollRunService.class);
        recordRepository = mock(PayrollRecordRepository.class);
        attendanceRepo = mock(PayrollAttendanceRecordRepository.class);
        adjustmentRepository = mock(PayrollAdjustmentRepository.class);
        runRepository = mock(PayrollRunRepository.class);
        EmployeeRepository employeeRepo = mock(EmployeeRepository.class);
        LopCalculator lop = mock(LopCalculator.class);
        when(lop.configuredFormula()).thenReturn("CALENDAR_DAYS");
        PayrollService payrollService = mock(PayrollService.class);
        when(payrollService.calculateNetSalary(any(), any()))
                .thenAnswer(i -> Money.sub(i.getArgument(0), i.getArgument(1)));
        TaxCalculationService taxService = mock(TaxCalculationService.class);
        // a stand-in slab: 20% of annual income above 7,00,000. Only the DIFFERENCE with and without the adjustment matters.
        when(taxService.calculate(anyDouble(), anyString(), any(), anyDouble(), anyDouble())).thenAnswer(i -> {
            double annual = i.getArgument(0);
            TaxCalculationResult r = new TaxCalculationResult();
            r.setAnnualTax(BigDecimal.valueOf(Math.max(0, (annual - 700000) * 0.2)));
            return r;
        });
        TaxDeclarationRepository declarations = mock(TaxDeclarationRepository.class);
        when(declarations.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());

        svc = spy(new PayrollComputationService());
        ReflectionTestUtils.setField(svc, "runService", runService);
        ReflectionTestUtils.setField(svc, "recordRepository", recordRepository);
        ReflectionTestUtils.setField(svc, "attendanceRepo", attendanceRepo);
        ReflectionTestUtils.setField(svc, "adjustmentRepository", adjustmentRepository);
        ReflectionTestUtils.setField(svc, "runRepository", runRepository);
        ReflectionTestUtils.setField(svc, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(svc, "lopCalculator", lop);
        ReflectionTestUtils.setField(svc, "payrollService", payrollService);
        ReflectionTestUtils.setField(svc, "taxCalculationService", taxService);
        ReflectionTestUtils.setField(svc, "taxDeclarationRepository", declarations);
        ReflectionTestUtils.setField(svc, "auditLogService", mock(AuditLogService.class));
        ReflectionTestUtils.setField(svc, "compensationQueue", mock(CompensationQueue.class));

        run = new PayrollRun();
        run.setId(RUN_ID);
        run.setStatus(PayrollRunStatus.ATTENDANCE_LOCKED);
        run.setMonth("October");
        run.setYear(2026);
        run.setCycleStart(LocalDate.of(2026, 9, 21));
        run.setCycleEnd(LocalDate.of(2026, 10, 20));
        when(runService.getActiveRun(RUN_ID)).thenReturn(run);

        Employee emp1 = new Employee();
        emp1.setEmployeeId("EMP-1");
        emp1.setTaxRegime("NEW_REGIME");
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp1));

        when(attendanceRepo.findByRunIdAndDeletedFalse(RUN_ID)).thenReturn(List.of(attendance("EMP-1"), attendance("EMP-2")));
        // a fresh base record per call, as the real engine returns: Rs 60,000 gross, Rs 1,000 TDS, Rs 5,000 total deductions
        doAnswer(i -> baseRecord(((PayrollAttendanceRecord) i.getArgument(1)).getEmployeeId()))
                .when(svc).computeRecord(any(PayrollRun.class), any(PayrollAttendanceRecord.class), anyString(), anyInt());
        when(recordRepository.save(any(PayrollRecord.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static PayrollAttendanceRecord attendance(String employeeId) {
        PayrollAttendanceRecord a = new PayrollAttendanceRecord();
        a.setEmployeeId(employeeId);
        return a;
    }

    private static PayrollRecord baseRecord(String employeeId) {
        PayrollRecord r = new PayrollRecord();
        r.setEmployeeId(employeeId);
        r.setBasic(Money.of("24000"));
        r.setHra(Money.of("12000"));
        r.setGrossEarnings(Money.of("60000"));
        r.setBonus(Money.zero());
        r.setPerformanceAllowance(Money.zero());
        r.setArrears(Money.zero());
        r.setTds(Money.of("1000"));
        r.setTotalDeductions(Money.of("5000"));
        r.setNetPay(Money.of("55000"));
        r.setStatus("Calculated");
        r.setComputationStatus("COMPUTED");
        return r;
    }

    private static PayrollAdjustment adjustment(String employeeId, PayrollAdjustment.AdjustmentType type, String amount) {
        PayrollAdjustment a = new PayrollAdjustment();
        a.setRunId(RUN_ID);
        a.setEmployeeId(employeeId);
        a.setType(type);
        a.setAmount(Money.of(amount));
        a.setReason("test");
        return a;
    }

    private List<PayrollRecord> savedRecords() {
        ArgumentCaptor<PayrollRecord> captor = ArgumentCaptor.forClass(PayrollRecord.class);
        verify(recordRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getAllValues();
    }

    private static PayrollRecord forEmployee(List<PayrollRecord> records, String employeeId) {
        return records.stream().filter(r -> employeeId.equals(r.getEmployeeId())).reduce((a, b) -> b).orElseThrow();
    }

    @Test
    @DisplayName("a full recompute folds the bonus and incentive the run already holds back into that employee's record")
    void computeAll_keepsTheAdjustmentsTheRunAlreadyHolds() {
        when(adjustmentRepository.findByRunId(RUN_ID)).thenReturn(List.of(
                adjustment("EMP-1", PayrollAdjustment.AdjustmentType.BONUS, "5000"),
                adjustment("EMP-1", PayrollAdjustment.AdjustmentType.INCENTIVE, "2000")));

        PayrollComputationResultDTO result = svc.computeAll(RUN_ID, "admin", "ADMIN");

        assertThat(result.getSuccessCount()).isEqualTo(2);
        PayrollRecord emp1 = forEmployee(savedRecords(), "EMP-1");
        assertThat(emp1.getBonus()).isEqualByComparingTo("5000");
        assertThat(emp1.getPerformanceAllowance()).isEqualByComparingTo("2000");
        assertThat(emp1.getArrears()).isEqualByComparingTo("0");
        assertThat(emp1.getGrossEarnings()).as("60,000 + 5,000 + 2,000").isEqualByComparingTo("67000");
        assertThat(emp1.getStatus()).isEqualTo("Modified");
        // one-time TDS: tax(annual + adjustments) - tax(annual) = 0.2 * (727000 - 720000) = 1400, added to the base 1000
        assertThat(emp1.getTds()).isEqualByComparingTo("2400");
        assertThat(emp1.getTotalDeductions()).as("5,000 - 1,000 + 2,400").isEqualByComparingTo("6400");
        assertThat(emp1.getNetPay()).isEqualByComparingTo("60600");
    }

    @Test
    @DisplayName("an employee with no adjustments is left exactly as the engine computed them")
    void computeAll_leavesEmployeesWithoutAdjustmentsAlone() {
        when(adjustmentRepository.findByRunId(RUN_ID)).thenReturn(List.of(
                adjustment("EMP-1", PayrollAdjustment.AdjustmentType.BONUS, "5000")));

        svc.computeAll(RUN_ID, "admin", "ADMIN");

        PayrollRecord emp2 = forEmployee(savedRecords(), "EMP-2");
        assertThat(emp2.getBonus()).isEqualByComparingTo("0");
        assertThat(emp2.getGrossEarnings()).isEqualByComparingTo("60000");
        assertThat(emp2.getStatus()).isEqualTo("Calculated");
        assertThat(emp2.getNetPay()).isEqualByComparingTo("55000");
    }

    @Test
    @DisplayName("the run's adjustments are read once for the whole run, not once per employee")
    void computeAll_readsTheAdjustmentsOnce() {
        svc.computeAll(RUN_ID, "admin", "ADMIN");

        verify(adjustmentRepository).findByRunId(RUN_ID);
        verify(adjustmentRepository, org.mockito.Mockito.never()).findByRunIdAndEmployeeId(eq(RUN_ID), anyString());
    }

    @Test
    @DisplayName("the in-place recompute of a PAID run keeps its adjustments too")
    void recomputeInPlace_keepsTheAdjustmentsToo() {
        run.setStatus(PayrollRunStatus.PAID);
        when(adjustmentRepository.findByRunId(RUN_ID)).thenReturn(List.of(
                adjustment("EMP-1", PayrollAdjustment.AdjustmentType.ARREARS, "3000")));
        when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
        ReflectionTestUtils.setField(svc, "payslipBatchService", mock(PayrollPayslipBatchService.class, org.mockito.Mockito.RETURNS_MOCKS));
        ReflectionTestUtils.setField(svc, "payrollAuditLogRepository", mock(com.ofps.repository.PayrollAuditLogRepository.class));

        svc.recomputeInPlacePreservingAttendance(RUN_ID, "admin");

        PayrollRecord emp1 = forEmployee(savedRecords(), "EMP-1");
        assertThat(emp1.getArrears()).isEqualByComparingTo("3000");
        assertThat(emp1.getGrossEarnings()).isEqualByComparingTo("63000");
    }
}
