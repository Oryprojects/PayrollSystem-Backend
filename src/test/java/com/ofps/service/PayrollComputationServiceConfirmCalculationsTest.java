package com.ofps.service;

import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA gap found 2026-08-21 during Run Payroll testing: the wizard's "Send for Manager
 * Review" button (StageVerify.jsx) used to call POST /submit-for-approval directly, which
 * has NO math-verification gate — only POST /confirm-calculations (which this test covers)
 * checks getMathVerification().isAllPassed() before allowing COMPUTED → MANAGER_REVIEW. A
 * run whose numbers didn't reconcile after the automatic recompute could silently proceed
 * all the way to Manager Review (and from there to PAID) with nothing in the UI/API path the
 * wizard actually used ever surfacing that. The frontend now calls /confirm-calculations
 * instead; this test locks in the backend half of that fix — the actual enforcement point.
 */
class PayrollComputationServiceConfirmCalculationsTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollComputationService svc;
    private PayrollRunService runService;
    private PayrollApprovalService approvalService;
    private PayrollRecordRepository recordRepository;
    private CompensationQueue compensationQueue;

    private PayrollRun run() {
        PayrollRun r = new PayrollRun();
        r.setId(RUN_ID);
        r.setStatus(PayrollRunStatus.COMPUTED);
        r.setCycleStart(LocalDate.of(2026, 7, 21));
        r.setCycleEnd(LocalDate.of(2026, 8, 20));
        return r;
    }

    @BeforeEach
    void setUp() {
        runService = mock(PayrollRunService.class);
        approvalService = mock(PayrollApprovalService.class);
        recordRepository = mock(PayrollRecordRepository.class);
        EmployeeRepository employeeRepo = mock(EmployeeRepository.class);
        PayrollRunRepository runRepository = mock(PayrollRunRepository.class);
        PayrollAttendanceRecordRepository attendanceRepo = mock(PayrollAttendanceRecordRepository.class);
        when(attendanceRepo.findByRunIdAndEmployeeId(any(), anyString())).thenReturn(Optional.empty());
        com.ofps.service.calc.LopCalculator lopCalculator = mock(com.ofps.service.calc.LopCalculator.class);
        when(lopCalculator.configuredFormula()).thenReturn("CALENDAR_DAYS");

        when(runService.getActiveRun(RUN_ID)).thenReturn(run());

        svc = new PayrollComputationService();
        ReflectionTestUtils.setField(svc, "runService", runService);
        ReflectionTestUtils.setField(svc, "approvalService", approvalService);
        ReflectionTestUtils.setField(svc, "recordRepository", recordRepository);
        ReflectionTestUtils.setField(svc, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(svc, "runRepository", runRepository);
        ReflectionTestUtils.setField(svc, "attendanceRepo", attendanceRepo);
        ReflectionTestUtils.setField(svc, "lopCalculator", lopCalculator);
        compensationQueue = mock(CompensationQueue.class);
        ReflectionTestUtils.setField(svc, "compensationQueue", compensationQueue);
    }

    private PayrollRecord cleanRecord(String empId) {
        PayrollRecord r = new PayrollRecord();
        r.setEmployeeId(empId);
        r.setComputationStatus("COMPUTED");
        r.setBasic(new BigDecimal("40000"));
        r.setHra(new BigDecimal("20000"));
        r.setConveyance(new BigDecimal("11250"));
        r.setMedical(new BigDecimal("6250"));
        r.setSpecialAllowance(new BigDecimal("22500"));
        r.setGrossEarnings(new BigDecimal("100000")); // sums exactly
        r.setPf(new BigDecimal("1800"));
        r.setTotalDeductions(new BigDecimal("1800"));
        r.setNetPay(new BigDecimal("98200")); // gross - deductions, exactly
        return r;
    }

    private PayrollRecord mismatchedRecord(String empId) {
        PayrollRecord r = cleanRecord(empId);
        // Gross doesn't match the component sum (100000) — a genuine earnings-identity mismatch.
        r.setGrossEarnings(new BigDecimal("999999"));
        return r;
    }

    @Test
    @DisplayName("confirmCalculations: all records reconcile → transitions to MANAGER_REVIEW and seeds department approvals")
    void allRecordsReconcile_confirmsAndSubmitsForApproval() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(cleanRecord("EMP-1")));
        when(runService.getActiveRun(RUN_ID)).thenReturn(run()); // called again after submitForApproval

        svc.confirmCalculations(RUN_ID, "hr.jane", "HR");

        verify(approvalService).submitForApproval(RUN_ID, "hr.jane", "HR");
        // anything approved for this cycle since the compute is taken into the register before managers see it
        verify(compensationQueue).materialize(any(PayrollRun.class), any(), eq("hr.jane"));
    }

    @Test
    @DisplayName("confirmCalculations: a mismatched record is rejected with 422 and NEVER reaches manager review")
    void mismatchedRecord_rejectedWithoutSubmittingForApproval() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(mismatchedRecord("EMP-2")));

        assertThatThrownBy(() -> svc.confirmCalculations(RUN_ID, "hr.jane", "HR"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));

        verify(approvalService, never()).submitForApproval(any(), any(), any());
    }

    @Test
    @DisplayName("confirmCalculations: refuses a run that isn't COMPUTED, before even checking math")
    void nonComputedRun_rejectedWithConflict() {
        PayrollRun notComputed = run();
        notComputed.setStatus(PayrollRunStatus.MANAGER_REVIEW);
        when(runService.getActiveRun(RUN_ID)).thenReturn(notComputed);

        assertThatThrownBy(() -> svc.confirmCalculations(RUN_ID, "hr.jane", "HR"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));

        verify(approvalService, never()).submitForApproval(any(), any(), any());
    }
}
