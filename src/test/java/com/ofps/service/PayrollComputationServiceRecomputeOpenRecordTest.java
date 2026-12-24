package com.ofps.service;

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
import com.ofps.service.calc.LopCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link PayrollComputationService#recomputeOpenRecord}: what a tax-regime switch uses to put a pay run that is still
 * open on the regime now in effect. Guards first - only COMPUTED / MANAGER_REVIEW, only if the employee has attendance
 * in the run - then the record is rebuilt in place and the run's totals refreshed.
 */
class PayrollComputationServiceRecomputeOpenRecordTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollComputationService svc;
    private PayrollRunService runService;
    private PayrollRecordRepository recordRepository;
    private PayrollAttendanceRecordRepository attendanceRepo;
    private PayrollAdjustmentRepository adjustmentRepository;
    private PayrollRunRepository runRepository;
    private CompensationQueue compensationQueue;
    private EmployeeRepository employeeRepo;
    private PayrollRun run;
    private PayrollRecord freshRecord;

    @BeforeEach
    void setUp() {
        runService = mock(PayrollRunService.class);
        recordRepository = mock(PayrollRecordRepository.class);
        attendanceRepo = mock(PayrollAttendanceRecordRepository.class);
        adjustmentRepository = mock(PayrollAdjustmentRepository.class);
        runRepository = mock(PayrollRunRepository.class);
        LopCalculator lop = mock(LopCalculator.class);
        when(lop.configuredFormula()).thenReturn("CALENDAR_DAYS");

        svc = spy(new PayrollComputationService());
        ReflectionTestUtils.setField(svc, "runService", runService);
        ReflectionTestUtils.setField(svc, "recordRepository", recordRepository);
        ReflectionTestUtils.setField(svc, "attendanceRepo", attendanceRepo);
        ReflectionTestUtils.setField(svc, "adjustmentRepository", adjustmentRepository);
        ReflectionTestUtils.setField(svc, "runRepository", runRepository);
        ReflectionTestUtils.setField(svc, "lopCalculator", lop);
        compensationQueue = mock(CompensationQueue.class);
        ReflectionTestUtils.setField(svc, "compensationQueue", compensationQueue);
        employeeRepo = mock(EmployeeRepository.class);
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(svc, "employeeRepo", employeeRepo);

        run = new PayrollRun();
        run.setId(RUN_ID);
        run.setCycleStart(LocalDate.of(2026, 9, 21));
        run.setCycleEnd(LocalDate.of(2026, 10, 20));
        when(runService.getActiveRun(RUN_ID)).thenReturn(run);

        freshRecord = new PayrollRecord();
        freshRecord.setEmployeeId("EMP-1");
        doReturn(freshRecord).when(svc).computeRecord(any(PayrollRun.class), any(PayrollAttendanceRecord.class), anyString(), anyInt());

        when(attendanceRepo.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(Optional.of(new PayrollAttendanceRecord()));
        when(adjustmentRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(List.of());
        when(recordRepository.sumGrossEarningsByRunId(RUN_ID)).thenReturn(new BigDecimal("500000"));
        when(recordRepository.sumTotalDeductionsByRunId(RUN_ID)).thenReturn(new BigDecimal("60000"));
        when(recordRepository.sumNetPayByRunId(RUN_ID)).thenReturn(new BigDecimal("440000"));
    }

    @Test
    @DisplayName("a COMPUTED run: the employee's record is replaced by a fresh one and the run totals are refreshed")
    void computedRun_recordRebuiltAndTotalsRefreshed() {
        PayrollRecord old = new PayrollRecord();
        run.setStatus(PayrollRunStatus.COMPUTED);
        when(recordRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(Optional.of(old));

        boolean rebuilt = svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya");

        assertThat(rebuilt).isTrue();
        // anything approved for this employee and cycle since the run was computed is taken into the run first
        verify(compensationQueue).materializeFor(run, "EMP-1", "hr.priya");
        verify(recordRepository).delete(old);
        verify(recordRepository).save(freshRecord);
        assertThat(run.getTotalGrossPay()).isEqualByComparingTo("500000");
        assertThat(run.getTotalDeductions()).isEqualByComparingTo("60000");
        assertThat(run.getTotalNetPay()).isEqualByComparingTo("440000");
        verify(runRepository).save(run);
    }

    @Test
    @DisplayName("the old record's DELETE is flushed BEFORE the new record is saved (else the INSERT trips uq_payroll_records_run_employee)")
    void deleteIsFlushedBeforeTheReplacementIsSaved() {
        // Hibernate sends INSERTs before DELETEs at commit. With V73's unique (run_id, employee_id) the replacement row
        // then failed with HTTP 500 "duplicate key": adjustments, single-employee recompute and corrections were all broken.
        PayrollRecord old = new PayrollRecord();
        run.setStatus(PayrollRunStatus.COMPUTED);
        when(recordRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(Optional.of(old));

        svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya");

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(recordRepository);
        order.verify(recordRepository).delete(old);
        order.verify(recordRepository).flush();
        order.verify(recordRepository).save(freshRecord);
    }

    @Test
    @DisplayName("MANAGER_REVIEW without adjustments is rebuilt the same way")
    void managerReviewWithoutAdjustments_isRebuilt() {
        run.setStatus(PayrollRunStatus.MANAGER_REVIEW);
        when(recordRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(Optional.empty());

        assertThat(svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya")).isTrue();
        verify(recordRepository).save(freshRecord);
    }

    @Test
    @DisplayName("every state from APPROVED on, and every state before COMPUTED, is refused without touching anything")
    void otherStates_areNotTouched() {
        for (PayrollRunStatus status : new PayrollRunStatus[]{
                PayrollRunStatus.DRAFT, PayrollRunStatus.ATTENDANCE_REVIEW, PayrollRunStatus.ATTENDANCE_LOCKED,
                PayrollRunStatus.PROCESSING, PayrollRunStatus.APPROVED, PayrollRunStatus.PAYMENT_INITIATED,
                PayrollRunStatus.PAID}) {
            run.setStatus(status);

            assertThat(svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya")).as(status.name()).isFalse();
        }
        verify(recordRepository, never()).delete(any(PayrollRecord.class));
        verify(recordRepository, never()).save(any(PayrollRecord.class));
        verify(runRepository, never()).save(any(PayrollRun.class));
        verify(compensationQueue, never()).materializeFor(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("an employee with no attendance in the run has nothing to rebuild")
    void noAttendanceInTheRun_isANoOp() {
        run.setStatus(PayrollRunStatus.COMPUTED);
        when(attendanceRepo.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(Optional.empty());

        assertThat(svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya")).isFalse();
        verify(recordRepository, never()).save(any(PayrollRecord.class));
        verify(compensationQueue, never()).materializeFor(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("adjustments already applied take the adjustment path (rebuilt from a clean base with them re-folded), not the plain one")
    void withAdjustments_takesTheRefoldPath() {
        run.setStatus(PayrollRunStatus.MANAGER_REVIEW);
        PayrollAdjustment bonus = new PayrollAdjustment();
        bonus.setType(PayrollAdjustment.AdjustmentType.BONUS);
        bonus.setAmount(new BigDecimal("5000"));
        when(adjustmentRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(List.of(bonus));
        // the refold path looks the employee up to re-fold the bonus; with none on file it stops there
        when(recordRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(Optional.empty());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya"))
                .hasMessageContaining("Employee not found");     // reached the refold path (it needs the employee row)
        verify(svc).computeRecord(eq(run), any(PayrollAttendanceRecord.class), anyString(), anyInt());
    }
}
