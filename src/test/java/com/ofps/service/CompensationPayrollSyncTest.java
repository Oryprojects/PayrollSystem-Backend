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

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An approved increment must reach a pay run that was already computed for the employee, and only the runs where that is right:
 * COMPUTED / MANAGER_REVIEW, and only for a cycle the increment covers.
 */
class CompensationPayrollSyncTest {

    private CompensationPayrollSync sync;
    private PayrollRecordRepository recordRepository;
    private PayrollRunRepository runRepository;
    private PayrollComputationService computation;
    private AuditLogService audit;

    /** A raise effective from the cycle opening 21-Oct-2026 (the NOVEMBER pay month). */
    private static final CompensationChangedEvent EVENT =
            new CompensationChangedEvent("EMP-1", 41L, LocalDate.of(2026, 10, 21), "hr.priya");

    @BeforeEach
    void setUp() {
        recordRepository = mock(PayrollRecordRepository.class);
        runRepository = mock(PayrollRunRepository.class);
        computation = mock(PayrollComputationService.class);
        audit = mock(AuditLogService.class);

        sync = new CompensationPayrollSync();
        ReflectionTestUtils.setField(sync, "recordRepository", recordRepository);
        ReflectionTestUtils.setField(sync, "runRepository", runRepository);
        ReflectionTestUtils.setField(sync, "computation", computation);
        ReflectionTestUtils.setField(sync, "auditLogService", audit);
    }

    private UUID runWith(PayrollRunStatus status, LocalDate cycleStart, String label) {
        UUID id = UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(id);
        run.setStatus(status);
        run.setCycleStart(cycleStart);
        run.setPeriodLabel(label);
        when(runRepository.findById(id)).thenReturn(Optional.of(run));
        return id;
    }

    /** The only run in the table is this one. (The run is read BEFORE stubbing: a mock call inside thenReturn(...) breaks Mockito.) */
    private void onlyRunIs(UUID id) {
        PayrollRun run = runRepository.findById(id).orElseThrow();
        when(runRepository.findAll()).thenReturn(List.of(run));
    }

    private PayrollRecord recordIn(UUID runId) {
        PayrollRecord r = new PayrollRecord();
        r.setRunId(runId);
        r.setEmployeeId("EMP-1");
        return r;
    }

    @Test
    @DisplayName("a COMPUTED run for a cycle the raise covers is recomputed for that employee, and the audit trail says so")
    void computedRunCoveredByTheRaise_isRecomputed() {
        UUID run = runWith(PayrollRunStatus.COMPUTED, LocalDate.of(2026, 10, 21), "NOV 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(run)));
        when(computation.recomputeOpenRecord(run, "EMP-1", "hr.priya")).thenReturn(true);

        sync.applyToOpenRuns(EVENT);

        verify(computation).recomputeOpenRecord(run, "EMP-1", "hr.priya");
        verify(audit).logCommitted(eq("hr.priya"), eq("INCREMENT_RECOMPUTE"), eq("PAYROLL"), contains("NOV 2026"));
    }

    @Test
    @DisplayName("MANAGER_REVIEW is recomputed too, and a later cycle than the effective one is covered as well")
    void managerReviewAndLaterCycles() {
        UUID review = runWith(PayrollRunStatus.MANAGER_REVIEW, LocalDate.of(2026, 10, 21), "NOV 2026");
        UUID later = runWith(PayrollRunStatus.COMPUTED, LocalDate.of(2026, 11, 21), "DEC 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(review), recordIn(later)));
        when(computation.recomputeOpenRecord(any(), eq("EMP-1"), anyString())).thenReturn(true);

        sync.applyToOpenRuns(EVENT);

        verify(computation).recomputeOpenRecord(review, "EMP-1", "hr.priya");
        verify(computation).recomputeOpenRecord(later, "EMP-1", "hr.priya");
    }

    @Test
    @DisplayName("a run whose cycle opened BEFORE the raise takes effect still pays the old CTC and is left alone")
    void cycleBeforeTheRaise_isLeftAlone() {
        UUID run = runWith(PayrollRunStatus.COMPUTED, LocalDate.of(2026, 9, 21), "OCT 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(run)));

        sync.applyToOpenRuns(EVENT);

        verify(computation, never()).recomputeOpenRecord(any(), anyString(), anyString());
        verify(audit, never()).logCommitted(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("signed-off and paid runs, and runs not yet computed, are never touched")
    void otherStatesAreNeverTouched() {
        List<PayrollRecord> records = new java.util.ArrayList<>();
        for (PayrollRunStatus status : new PayrollRunStatus[]{
                PayrollRunStatus.DRAFT, PayrollRunStatus.ATTENDANCE_REVIEW, PayrollRunStatus.ATTENDANCE_LOCKED,
                PayrollRunStatus.PROCESSING, PayrollRunStatus.APPROVED, PayrollRunStatus.PAYMENT_INITIATED, PayrollRunStatus.PAID}) {
            records.add(recordIn(runWith(status, LocalDate.of(2026, 10, 21), "NOV 2026")));
        }
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(records);

        sync.applyToOpenRuns(EVENT);

        verify(computation, never()).recomputeOpenRecord(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("a run with two records for the employee is recomputed once")
    void aRunIsRecomputedOnce() {
        UUID run = runWith(PayrollRunStatus.COMPUTED, LocalDate.of(2026, 10, 21), "NOV 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(run), recordIn(run)));
        when(computation.recomputeOpenRecord(run, "EMP-1", "hr.priya")).thenReturn(true);

        sync.applyToOpenRuns(EVENT);

        verify(computation, times(1)).recomputeOpenRecord(run, "EMP-1", "hr.priya");
    }

    @Test
    @DisplayName("a recompute that fails is written to the audit trail for HR, and the next run is still tried")
    void aFailureIsReportedNotSwallowed() {
        UUID first = runWith(PayrollRunStatus.COMPUTED, LocalDate.of(2026, 10, 21), "NOV 2026");
        UUID second = runWith(PayrollRunStatus.MANAGER_REVIEW, LocalDate.of(2026, 11, 21), "DEC 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(first), recordIn(second)));
        when(computation.recomputeOpenRecord(first, "EMP-1", "hr.priya")).thenThrow(new RuntimeException("engine down"));
        when(computation.recomputeOpenRecord(second, "EMP-1", "hr.priya")).thenReturn(true);

        sync.applyToOpenRuns(EVENT);

        verify(audit).logCommitted(eq("hr.priya"), eq("INCREMENT_RECOMPUTE_FAILED"), eq("PAYROLL"), contains("engine down"));
        verify(computation).recomputeOpenRecord(second, "EMP-1", "hr.priya");
    }

    @Test
    @DisplayName("the listener itself never throws: a failure here must not undo the approval that was already committed")
    void listenerNeverThrows() {
        when(recordRepository.findByEmployeeId("EMP-1")).thenThrow(new RuntimeException("db gone"));
        sync.onCompensationChanged(EVENT);      // would fail the test by propagating
    }

    // ── a payment approved for a pay month whose run is already computed ──────────

    /** A bonus approved for the OCTOBER pay month: the cycle that opened 21-Sep-2026. */
    private static final CompensationQueuedEvent QUEUED =
            new CompensationQueuedEvent("EMP-1", 52L, LocalDate.of(2026, 9, 21), "hr.priya");

    @Test
    @DisplayName("COMPUTED or MANAGER_REVIEW run of that cycle: the employee's record is rebuilt so the payment is in it, and the audit trail says so")
    void queuedPaymentJoinsAnOpenRun() {
        for (PayrollRunStatus status : List.of(PayrollRunStatus.COMPUTED, PayrollRunStatus.MANAGER_REVIEW)) {
            org.mockito.Mockito.reset(computation, audit, runRepository);
            UUID run = runWith(status, LocalDate.of(2026, 9, 21), "OCT 2026");
            onlyRunIs(run);
            when(computation.recomputeOpenRecord(run, "EMP-1", "hr.priya")).thenReturn(true);

            sync.addToOpenRun(QUEUED);

            verify(computation).recomputeOpenRecord(run, "EMP-1", "hr.priya");
            verify(audit).logCommitted(eq("hr.priya"), eq("COMPENSATION_QUEUE_RECOMPUTE"), eq("PAYROLL"), contains("Request #52"));
        }
    }

    @Test
    @DisplayName("a run that is not computed yet takes it when it is; a signed-off or paid run is history and is never touched")
    void otherStatesAreLeftAlone() {
        for (PayrollRunStatus status : new PayrollRunStatus[]{
                PayrollRunStatus.DRAFT, PayrollRunStatus.ATTENDANCE_REVIEW, PayrollRunStatus.ATTENDANCE_LOCKED,
                PayrollRunStatus.PROCESSING, PayrollRunStatus.APPROVED, PayrollRunStatus.PAYMENT_INITIATED, PayrollRunStatus.PAID}) {
            org.mockito.Mockito.reset(runRepository);
            UUID id = runWith(status, LocalDate.of(2026, 9, 21), "OCT 2026");
            onlyRunIs(id);
            sync.addToOpenRun(QUEUED);
        }

        verify(computation, never()).recomputeOpenRecord(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("only the run of the payment's own cycle is looked at: a computed run of another month is not recomputed")
    void anotherCyclesRunIsNotTouched() {
        UUID november = runWith(PayrollRunStatus.COMPUTED, LocalDate.of(2026, 10, 21), "NOV 2026");
        onlyRunIs(november);

        sync.addToOpenRun(QUEUED);

        verify(computation, never()).recomputeOpenRecord(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("no run for that month yet: nothing to do, the run takes the payment when it is computed")
    void noRunYet() {
        when(runRepository.findAll()).thenReturn(List.of());

        sync.addToOpenRun(QUEUED);

        verify(computation, never()).recomputeOpenRecord(any(), anyString(), anyString());
        verify(audit, never()).logCommitted(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a rebuild that fails is written to the audit trail with what to do; the payment stays queued")
    void aFailureIsReported() {
        UUID run = runWith(PayrollRunStatus.COMPUTED, LocalDate.of(2026, 9, 21), "OCT 2026");
        onlyRunIs(run);
        when(computation.recomputeOpenRecord(run, "EMP-1", "hr.priya")).thenThrow(new RuntimeException("engine down"));

        sync.addToOpenRun(QUEUED);

        verify(audit).logCommitted(eq("hr.priya"), eq("COMPENSATION_QUEUE_RECOMPUTE_FAILED"), eq("PAYROLL"), contains("engine down"));
    }

    @Test
    @DisplayName("the payment listener never throws either")
    void queuedListenerNeverThrows() {
        when(runRepository.findAll()).thenThrow(new RuntimeException("db gone"));
        sync.onAdjustmentQueued(QUEUED);
    }

    @Test
    @DisplayName("a corrected salary is worked into the runs still open for calculation, not into an approved one")
    void correctedPay_reachesOpenRunsOnly() {
        UUID computed = runWith(PayrollRunStatus.COMPUTED, LocalDate.of(2026, 10, 21), "NOV 2026");
        UUID inReview = runWith(PayrollRunStatus.MANAGER_REVIEW, LocalDate.of(2026, 9, 21), "OCT 2026");
        UUID approved = runWith(PayrollRunStatus.APPROVED, LocalDate.of(2026, 8, 21), "SEP 2026");
        when(recordRepository.findByEmployeeId("EMP-1")).thenReturn(List.of(recordIn(computed), recordIn(inReview), recordIn(approved)));

        sync.applyCorrection(new PayCorrectedEvent("EMP-1", "admin"));

        verify(computation).recomputeOpenRecord(computed, "EMP-1", "admin");
        verify(computation).recomputeOpenRecord(inReview, "EMP-1", "admin");
        verify(computation, never()).recomputeOpenRecord(eq(approved), anyString(), anyString());
    }
}
