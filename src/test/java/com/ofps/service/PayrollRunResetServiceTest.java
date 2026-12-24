package com.ofps.service;

import com.ofps.model.AttendancePeriod;
import com.ofps.model.PayrollAuditLog;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.Payslip;
import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.PayrollApprovalRepository;
import com.ofps.repository.PayrollAttendanceDayRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipDispatchLogRepository;
import com.ofps.repository.PayslipRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA bug found 2026-08-21 during Payroll (runs list/history) testing: deleteRunCompletely
 * and revertToDraft had NO status guard at all — an ADMIN could hard-delete or wipe a PAID
 * run's approvals, computed register and payslips (statutory records CLAUDE.md §9 says to
 * never hard-delete), or revert a PAID/PAYMENT_INITIATED run back to DRAFT, contradicting
 * CLAUDE.md §7's "PAID is terminal and immutable." Both entry points (StageInitiateSync.jsx's
 * "Revert"/"Delete Run Completely" buttons) offered these actions on ANY run status.
 */
class PayrollRunResetServiceTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollRunService payrollRunService;
    private PayrollRunRepository runRepository;
    private PayrollApprovalRepository approvalRepository;
    private PayrollRecordRepository payrollRecordRepository;
    private PayslipRepository payslipRepository;
    private PayrollAttendanceDayRepository attendanceDayRepository;
    private CompensationQueue compensationQueue;
    private PayrollAuditLogRepository auditLogRepository;
    private AttendanceRecordRepository attendanceRecordRepository;
    private AttendancePeriodRepository attendancePeriodRepository;
    private PayrollRunResetService svc;

    private PayrollRun run(PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(RUN_ID);
        r.setStatus(status);
        r.setPeriodLabel("AUG 2026");
        return r;
    }

    @BeforeEach
    void setUp() {
        payrollRunService = mock(PayrollRunService.class);
        runRepository = mock(PayrollRunRepository.class);
        approvalRepository = mock(PayrollApprovalRepository.class);
        payrollRecordRepository = mock(PayrollRecordRepository.class);
        payslipRepository = mock(PayslipRepository.class);
        PayslipDispatchLogRepository dispatchLogRepository = mock(PayslipDispatchLogRepository.class);
        auditLogRepository = mock(PayrollAuditLogRepository.class);
        PayrollAttendanceRecordRepository attendanceRepository = mock(PayrollAttendanceRecordRepository.class);

        when(approvalRepository.findByRunId(any())).thenReturn(java.util.List.of());
        when(dispatchLogRepository.findByRunId(any())).thenReturn(java.util.List.of());

        attendanceDayRepository = mock(PayrollAttendanceDayRepository.class);
        compensationQueue = mock(CompensationQueue.class);
        attendanceRecordRepository = mock(AttendanceRecordRepository.class);
        attendancePeriodRepository = mock(AttendancePeriodRepository.class);

        svc = new PayrollRunResetService(payrollRunService, runRepository, approvalRepository,
                payrollRecordRepository, payslipRepository, dispatchLogRepository,
                auditLogRepository, attendanceRepository, attendanceDayRepository, compensationQueue);
        svc.setAttendanceRecordRepository(attendanceRecordRepository);
        svc.setAttendancePeriodRepository(attendancePeriodRepository);
    }

    @Test
    void deleteRunCompletely_refusesAPaidRun() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));   // a revert takes the run lock; the deletes read it plain

        assertThatThrownBy(() -> svc.deleteRunCompletely(RUN_ID, "admin"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));

        verify(runRepository, never()).delete(any());
        verify(payrollRecordRepository, never()).deleteByRunId(any());
    }

    @Test
    void deleteRunCompletely_refusesAPaymentInitiatedRun() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.PAYMENT_INITIATED));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.PAYMENT_INITIATED));   // a revert takes the run lock; the deletes read it plain

        assertThatThrownBy(() -> svc.deleteRunCompletely(RUN_ID, "admin"))
                .isInstanceOf(ResponseStatusException.class);

        verify(runRepository, never()).delete(any());
    }

    @Test
    void deleteRunCompletely_allowsAComputedRun() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.COMPUTED));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.COMPUTED));   // a revert takes the run lock; the deletes read it plain

        String label = svc.deleteRunCompletely(RUN_ID, "admin");

        assertThat(label).isEqualTo("AUG 2026");
        verify(runRepository).delete(any(PayrollRun.class));
    }

    @Test
    void revertToDraft_refusesAPaidRun() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));   // a revert takes the run lock; the deletes read it plain

        assertThatThrownBy(() -> svc.revertToDraft(RUN_ID, "admin"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));

        verify(runRepository, never()).save(any());
        verify(payrollRecordRepository, never()).deleteByRunId(any());
    }

    @Test
    void revertToDraft_allowsAnApprovedRun() {
        PayrollRun approved = run(PayrollRunStatus.APPROVED);
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(approved);
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(approved);   // a revert takes the run lock; the deletes read it plain
        when(runRepository.save(any(PayrollRun.class))).thenAnswer(i -> i.getArgument(0));

        PayrollRun result = svc.revertToDraft(RUN_ID, "admin");

        assertThat(result.getStatus()).isEqualTo(PayrollRunStatus.DRAFT);
    }

    // ── The day-by-day rows (V89) go wherever the attendance records go, and stay where they stay ──────────────

    @Test
    void deleteRunCompletely_clearsTheDayRowsWithTheAttendance() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.COMPUTED));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.COMPUTED));   // a revert takes the run lock; the deletes read it plain

        svc.deleteRunCompletely(RUN_ID, "admin");

        verify(attendanceDayRepository).deleteByRunId(RUN_ID);
    }

    @Test
    void revertPaidRunForResample_clearsTheDayRowsWithTheAttendance() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));   // a revert takes the run lock; the deletes read it plain
        when(runRepository.save(any(PayrollRun.class))).thenAnswer(i -> i.getArgument(0));

        svc.revertPaidRunForResample(RUN_ID, "admin");

        verify(attendanceDayRepository).deleteByRunId(RUN_ID);
    }

    @Test
    void revertToDraft_keepsTheDayRowsBecauseItKeepsTheAttendance() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.APPROVED));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.APPROVED));   // a revert takes the run lock; the deletes read it plain
        when(runRepository.save(any(PayrollRun.class))).thenAnswer(i -> i.getArgument(0));

        svc.revertToDraft(RUN_ID, "admin");

        verify(attendanceDayRepository, never()).deleteByRunId(any());
    }

    // ── Approved bonus / allowance / arrears entries survive the deletion of the run they were in ──────────────

    @Test
    void deleteRunCompletely_putsTheRunsQueuedEntriesBackInTheQueue() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.COMPUTED));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.COMPUTED));   // a revert takes the run lock; the deletes read it plain
        when(compensationQueue.releaseRun(RUN_ID)).thenReturn(2);

        svc.deleteRunCompletely(RUN_ID, "admin");

        verify(compensationQueue).releaseRun(RUN_ID);
        org.mockito.ArgumentCaptor<PayrollAuditLog> log = org.mockito.ArgumentCaptor.forClass(PayrollAuditLog.class);
        verify(auditLogRepository).save(log.capture());
        assertThat(log.getValue().getNotes()).contains("2 approved bonus / allowance / arrears entries were put back in the queue");
    }

    @Test
    void deletePaidRunForCorrection_alsoPutsThemBack_becauseTheMonthIsProcessedAgainFromScratch() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));   // a revert takes the run lock; the deletes read it plain

        svc.deletePaidRunForCorrection(RUN_ID, "admin", "Attendance sheet was uploaded for the wrong month");

        verify(compensationQueue).releaseRun(RUN_ID);
    }

    @Test
    void supersededRuns_putTheirEntriesBackToo_soTheNewRunOfThatMonthTakesThem() {
        PayrollRun old1 = olderRun(PayrollRunStatus.COMPUTED);
        when(runRepository.findByMonthAndYearOrderByCreatedAtDesc("September", 2026)).thenReturn(java.util.List.of(old1));

        svc.supersedeOlderRunsForMonth("September", 2026, "admin");

        verify(compensationQueue).releaseRun(old1.getId());
    }

    @Test
    void revertToDraft_keepsTheEntriesApplied_becauseItKeepsTheRunAndItsLines() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.APPROVED));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.APPROVED));   // a revert takes the run lock; the deletes read it plain
        when(runRepository.save(any(PayrollRun.class))).thenAnswer(i -> i.getArgument(0));

        svc.revertToDraft(RUN_ID, "admin");

        verify(compensationQueue, never()).releaseRun(any());
    }

    // ── Re-run of a month keeps only the updated run ─────────────────────────────

    private PayrollRun olderRun(PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(UUID.randomUUID());
        r.setStatus(status);
        r.setPeriodLabel("SEP 2026");
        r.setMonth("September");
        r.setYear(2026);
        return r;
    }

    @Test
    void supersedeOlderRunsForMonth_deletesOlderRunsAndTheirData() {
        PayrollRun old1 = olderRun(PayrollRunStatus.ATTENDANCE_LOCKED);
        PayrollRun old2 = olderRun(PayrollRunStatus.COMPUTED);
        when(runRepository.findByMonthAndYearOrderByCreatedAtDesc("September", 2026))
                .thenReturn(java.util.List.of(old1, old2));

        java.util.List<String> labels = svc.supersedeOlderRunsForMonth("September", 2026, "admin");

        assertThat(labels).hasSize(2);
        verify(runRepository).delete(old1);
        verify(runRepository).delete(old2);
        verify(payrollRecordRepository).deleteByRunId(old1.getId());
        verify(payrollRecordRepository).deleteByRunId(old2.getId());
    }

    @Test
    void supersedeOlderRunsForMonth_refusesAndDeletesNothingWhenAnOlderRunIsPaid() {
        PayrollRun locked = olderRun(PayrollRunStatus.ATTENDANCE_LOCKED);
        PayrollRun paid = olderRun(PayrollRunStatus.PAID);
        when(runRepository.findByMonthAndYearOrderByCreatedAtDesc("September", 2026))
                .thenReturn(java.util.List.of(locked, paid));

        assertThatThrownBy(() -> svc.supersedeOlderRunsForMonth("September", 2026, "admin"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));

        verify(runRepository, never()).delete(any(PayrollRun.class));
        verify(payrollRecordRepository, never()).deleteByRunId(any());
    }

    // ── Payslips are matched by month, so a sibling run's payslips must not be wiped ──

    private PayrollRun sibling(PayrollRunStatus status) {
        PayrollRun r = olderRun(status);
        r.setPeriodLabel("SEP 2026 (other)");
        return r;
    }

    private PayrollRun septemberRun(PayrollRunStatus status) {
        PayrollRun r = run(status);
        r.setMonth("September");
        r.setYear(2026);
        r.setPeriodLabel("SEP 2026");
        return r;
    }

    @Test
    void deleteRunCompletely_refusesWhenAnotherRunForTheMonthAlreadyHasPayslips() {
        PayrollRun target = septemberRun(PayrollRunStatus.ATTENDANCE_LOCKED);
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(target);
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(target);   // a revert takes the run lock; the deletes read it plain
        when(runRepository.findByMonthAndYearOrderByCreatedAtDesc("September", 2026))
                .thenReturn(java.util.List.of(sibling(PayrollRunStatus.COMPUTED), target));

        assertThatThrownBy(() -> svc.deleteRunCompletely(RUN_ID, "admin"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));

        verify(runRepository, never()).delete(any(PayrollRun.class));
        verify(payslipRepository, never()).deleteAll(any());
    }

    @Test
    void revertToDraft_refusesWhenAnotherRunForTheMonthAlreadyHasPayslips() {
        PayrollRun target = septemberRun(PayrollRunStatus.COMPUTED);
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(target);
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(target);   // a revert takes the run lock; the deletes read it plain
        when(runRepository.findByMonthAndYearOrderByCreatedAtDesc("September", 2026))
                .thenReturn(java.util.List.of(sibling(PayrollRunStatus.APPROVED), target));

        assertThatThrownBy(() -> svc.revertToDraft(RUN_ID, "admin"))
                .isInstanceOf(ResponseStatusException.class);

        verify(payrollRecordRepository, never()).deleteByRunId(any());
    }

    @Test
    void deleteRunCompletely_allowsWhenTheOtherRunForTheMonthHasNoPayslipsYet() {
        PayrollRun target = septemberRun(PayrollRunStatus.ATTENDANCE_LOCKED);
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(target);
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(target);   // a revert takes the run lock; the deletes read it plain
        when(runRepository.findByMonthAndYearOrderByCreatedAtDesc("September", 2026))
                .thenReturn(java.util.List.of(sibling(PayrollRunStatus.DRAFT), target));

        svc.deleteRunCompletely(RUN_ID, "admin");

        verify(runRepository).delete(target);
    }

    @Test
    void deletePaidRunForCorrection_needsAReason_andTouchesNothingWithoutOne() {
        for (String reason : new String[] {null, "", "   ", "too short"}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> svc.deletePaidRunForCorrection(RUN_ID, "admin", reason))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .hasMessageContaining("Say why this paid run is being deleted");
        }
        org.mockito.Mockito.verify(runRepository, org.mockito.Mockito.never()).delete(any(PayrollRun.class));
        org.mockito.Mockito.verifyNoInteractions(payrollRunService);
    }

    @Test
    void deletePaidRunForCorrection_putsTheReasonInTheAuditLog() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(run(PayrollRunStatus.PAID));   // a revert takes the run lock; the deletes read it plain

        svc.deletePaidRunForCorrection(RUN_ID, "admin", "  Attendance sheet was for the wrong month  ");

        org.mockito.ArgumentCaptor<PayrollAuditLog> log = org.mockito.ArgumentCaptor.forClass(PayrollAuditLog.class);
        verify(auditLogRepository).save(log.capture());
        assertThat(log.getValue().getAction()).isEqualTo("PAID_RUN_DELETED_FOR_CORRECTION");
        assertThat(log.getValue().getNotes()).contains("Reason given: Attendance sheet was for the wrong month");
    }

    @Test
    void deletePaidRunForCorrection_deletesArtifactsPayslipsAndAttendance() {
        PayrollRun paid = run(PayrollRunStatus.PAID);
        paid.setMonth("August");
        paid.setYear(2026);
        paid.setCycleStart(LocalDate.of(2026, 7, 26));
        paid.setCycleEnd(LocalDate.of(2026, 8, 25));
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(paid);
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(paid);   // a revert takes the run lock; the deletes read it plain
        when(runRepository.findByMonthAndYearOrderByCreatedAtDesc(any(), any())).thenReturn(List.of(paid));

        Payslip slip = new Payslip();
        when(payslipRepository.findByMonthInAndYear(any(), any())).thenReturn(List.of(slip));
        AttendancePeriod period = new AttendancePeriod();
        when(attendancePeriodRepository.findByPayMonthInAndPayYear(any(), any())).thenReturn(List.of(period));

        String label = svc.deletePaidRunForCorrection(RUN_ID, "admin", "Attendance sheet was uploaded for the wrong month");

        assertThat(label).isEqualTo("AUG 2026");
        verify(attendanceRecordRepository).deleteByAttendanceDateBetween(paid.getCycleStart(), paid.getCycleEnd());
        verify(payslipRepository).deleteAll(List.of(slip));
        verify(attendancePeriodRepository).deleteAll(List.of(period));
        verify(runRepository).delete(paid);
    }

    @Test
    void revertPaidRunForResample_clearsDailyAttendanceAndAttendancePeriod() {
        PayrollRun paid = run(PayrollRunStatus.PAID);
        paid.setMonth("August");
        paid.setYear(2026);
        paid.setCycleStart(LocalDate.of(2026, 7, 26));
        paid.setCycleEnd(LocalDate.of(2026, 8, 25));
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(paid);
        when(payrollRunService.getActiveRunForUpdate(RUN_ID)).thenReturn(paid);   // a revert takes the run lock; the deletes read it plain
        when(runRepository.save(any(PayrollRun.class))).thenAnswer(i -> i.getArgument(0));

        Payslip slip = new Payslip();
        when(payslipRepository.findByMonthInAndYear(any(), any())).thenReturn(List.of(slip));
        AttendancePeriod period = new AttendancePeriod();
        when(attendancePeriodRepository.findByPayMonthInAndPayYear(any(), any())).thenReturn(List.of(period));

        PayrollRun result = svc.revertPaidRunForResample(RUN_ID, "admin");

        assertThat(result.getStatus()).isEqualTo(PayrollRunStatus.DRAFT);
        verify(attendanceRecordRepository).deleteByAttendanceDateBetween(paid.getCycleStart(), paid.getCycleEnd());
        verify(payslipRepository).deleteAll(List.of(slip));
        verify(attendancePeriodRepository).deleteAll(List.of(period));
    }
}
