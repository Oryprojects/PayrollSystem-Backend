package com.ofps.service;

import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * "Maintain the changes in salary according to the changes in tax regime": a regime switch must reach a pay run that was
 * already computed for the employee, and only the runs where that is still allowed.
 */
class TaxRegimePayrollSyncTest {

    private TaxRegimePayrollSync sync;
    private PayrollRecordRepository recordRepository;
    private PayrollRunRepository runRepository;
    private PayrollComputationService computation;
    private AuditLogService audit;

    private static final TaxRegimeChangedEvent EVENT = new TaxRegimeChangedEvent(
            "EMP-1", "NEW_REGIME", "OLD_REGIME", LocalDateTime.of(2026, 10, 8, 17, 44), "hr.priya");

    @BeforeEach
    void setUp() {
        recordRepository = mock(PayrollRecordRepository.class);
        runRepository = mock(PayrollRunRepository.class);
        computation = mock(PayrollComputationService.class);
        audit = mock(AuditLogService.class);

        sync = new TaxRegimePayrollSync();
        ReflectionTestUtils.setField(sync, "recordRepository", recordRepository);
        ReflectionTestUtils.setField(sync, "runRepository", runRepository);
        ReflectionTestUtils.setField(sync, "computation", computation);
        ReflectionTestUtils.setField(sync, "auditLogService", audit);
    }

    private UUID runWith(PayrollRunStatus status, String label) {
        UUID id = UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(id);
        run.setStatus(status);
        run.setPeriodLabel(label);
        when(runRepository.findById(id)).thenReturn(Optional.of(run));
        return id;
    }

    private PayrollRecord recordIn(UUID runId) {
        PayrollRecord r = new PayrollRecord();
        r.setRunId(runId);
        r.setEmployeeId("EMP-1");
        return r;
    }

    @Test
    @DisplayName("a COMPUTED run is recomputed for the employee, and the audit trail says so")
    void computedRun_isRecomputed() {
        UUID run = runWith(PayrollRunStatus.COMPUTED, "OCT 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(run)));
        when(computation.recomputeOpenRecord(run, "EMP-1", "hr.priya")).thenReturn(true);

        sync.applyToOpenRuns(EVENT);

        verify(computation).recomputeOpenRecord(run, "EMP-1", "hr.priya");
        verify(audit).logCommitted(eq("hr.priya"), eq("REGIME_CHANGE_RECOMPUTE"), eq("PAYROLL"), contains("OCT 2026"));
    }

    @Test
    @DisplayName("a MANAGER_REVIEW run is recomputed too (the method keeps the adjustments)")
    void managerReviewRun_isRecomputed() {
        UUID run = runWith(PayrollRunStatus.MANAGER_REVIEW, "OCT 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(run)));
        when(computation.recomputeOpenRecord(run, "EMP-1", "hr.priya")).thenReturn(true);

        sync.applyToOpenRuns(EVENT);

        verify(computation).recomputeOpenRecord(run, "EMP-1", "hr.priya");
    }

    @Test
    @DisplayName("an APPROVED or PAYMENT_INITIATED run is signed off: not touched, and a note says the new regime applies from the next run")
    void approvedRun_isLeftAloneWithANote() {
        UUID approved = runWith(PayrollRunStatus.APPROVED, "OCT 2026");
        UUID paying = runWith(PayrollRunStatus.PAYMENT_INITIATED, "SEP 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(approved), recordIn(paying)));

        sync.applyToOpenRuns(EVENT);

        verify(computation, never()).recomputeOpenRecord(any(), anyString(), anyString());
        verify(audit).logCommitted(eq("hr.priya"), eq("REGIME_CHANGE_NEXT_RUN"), eq("PAYROLL"), contains("OCT 2026"));
        verify(audit).logCommitted(eq("hr.priya"), eq("REGIME_CHANGE_NEXT_RUN"), eq("PAYROLL"), contains("SEP 2026"));
    }

    @Test
    @DisplayName("PAID history and runs not yet computed are never touched, and nothing is written about them")
    void paidAndEarlierRuns_areLeftAlone() {
        UUID paid = runWith(PayrollRunStatus.PAID, "AUG 2026");
        UUID draft = runWith(PayrollRunStatus.DRAFT, "OCT 2026");
        UUID locked = runWith(PayrollRunStatus.ATTENDANCE_LOCKED, "NOV 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(paid), recordIn(draft), recordIn(locked)));

        sync.applyToOpenRuns(EVENT);

        verify(computation, never()).recomputeOpenRecord(any(), anyString(), anyString());
        verify(audit, never()).logCommitted(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a run is handled once even if the employee has two records in it")
    void duplicateRecordsInOneRun_areHandledOnce() {
        UUID run = runWith(PayrollRunStatus.COMPUTED, "OCT 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(run), recordIn(run)));
        when(computation.recomputeOpenRecord(run, "EMP-1", "hr.priya")).thenReturn(true);

        sync.applyToOpenRuns(EVENT);

        verify(computation, org.mockito.Mockito.times(1)).recomputeOpenRecord(run, "EMP-1", "hr.priya");
    }

    @Test
    @DisplayName("a recompute that fails is written to the audit trail for HR and never thrown back at the regime switch")
    void failedRecompute_isReportedNotThrown() {
        UUID run = runWith(PayrollRunStatus.COMPUTED, "OCT 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(run)));
        when(computation.recomputeOpenRecord(run, "EMP-1", "hr.priya")).thenThrow(new RuntimeException("attendance missing"));

        sync.onRegimeChanged(EVENT);      // the entry point the event calls: must not throw

        verify(audit).logCommitted(eq("hr.priya"), eq("REGIME_CHANGE_RECOMPUTE_FAILED"), eq("PAYROLL"), contains("attendance missing"));
    }

    @Test
    @DisplayName("an employee with no payroll records, or an unreadable run list, is a quiet no-op")
    void nothingToDo() {
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of());
        sync.onRegimeChanged(EVENT);
        verify(computation, never()).recomputeOpenRecord(any(), anyString(), anyString());

        when(recordRepository.findByEmployeeId("EMP-1")).thenThrow(new RuntimeException("db hiccup"));
        sync.onRegimeChanged(EVENT);      // swallowed: the regime switch itself already committed
    }
}
