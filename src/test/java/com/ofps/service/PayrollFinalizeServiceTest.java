package com.ofps.service;

import com.ofps.model.NotificationPreference;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA bug found 2026-08-21 during Notifications testing: markPaid()'s per-employee
 * "payslip available" notification used to build {@code new Notification()} and save it
 * directly, bypassing NotificationService entirely — the "Payslip Generated"
 * NotificationPreference toggle (and the company-wide switch) had ZERO effect on this,
 * the one real payslip-ready event in the whole app. Now routed through the single gate.
 */
class PayrollFinalizeServiceTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollRunService payrollRunService;
    private PayrollPayslipBatchService payslipBatchService;
    private PayrollRecordRepository recordRepository;
    private NotificationService notificationService;
    private PayrollAttendanceSyncService payrollAttendanceSyncService;
    private PayrollFinalizeService svc;

    private PayrollRun run() {
        PayrollRun r = new PayrollRun();
        r.setId(RUN_ID);
        r.setMonth("August");
        r.setYear(2026);
        r.setStatus(PayrollRunStatus.PAID);
        return r;
    }

    private PayrollRecord record(String empId) {
        PayrollRecord r = new PayrollRecord();
        r.setEmployeeId(empId);
        return r;
    }

    @BeforeEach
    void setUp() {
        payrollRunService = mock(PayrollRunService.class);
        payslipBatchService = mock(PayrollPayslipBatchService.class);
        recordRepository = mock(PayrollRecordRepository.class);
        notificationService = mock(NotificationService.class);
        payrollAttendanceSyncService = mock(PayrollAttendanceSyncService.class);

        when(payrollRunService.transitionStatus(eq(RUN_ID), eq(PayrollRunStatus.PAID), any(), any(), any()))
                .thenReturn(run());

        svc = new PayrollFinalizeService(payrollRunService,
                payslipBatchService, recordRepository, notificationService, payrollAttendanceSyncService);
    }

    @Test
    void markPaid_routesPayslipNotificationThroughNotificationService() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(record("EMP-1"), record("EMP-2")));

        svc.markPaid(RUN_ID, "admin", "ADMIN");

        verify(notificationService).notifyEmployees(
                eq(List.of("EMP-1", "EMP-2")), eq(NotificationPreference.Category.PAYSLIP_GENERATED),
                any(), any(), any(), eq(RUN_ID.toString()));
    }

    // ── 2026-12-02: the Admin records the payment date and the bank reference when marking a run PAID ──────────────

    private PayrollRun cycleEndingAug20() {
        PayrollRun r = run();
        r.setCycleEnd(java.time.LocalDate.of(2026, 8, 20));
        return r;
    }

    @Test
    void markPaid_recordsTheDateAndReference_andPutsThemInTheAuditNote() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(cycleEndingAug20());
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of());

        svc.markPaid(RUN_ID, "admin", "ADMIN", java.time.LocalDate.of(2026, 8, 31), "  UTR-2026/0831 ");

        verify(payrollRunService).recordPayment(RUN_ID, java.time.LocalDate.of(2026, 8, 31), "UTR-2026/0831");
        org.mockito.ArgumentCaptor<String> note = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(payrollRunService).transitionStatus(eq(RUN_ID), eq(PayrollRunStatus.PAID), any(), eq("ADMIN"), note.capture());
        org.assertj.core.api.Assertions.assertThat(note.getValue()).contains("paid on 2026-08-31").contains("reference UTR-2026/0831");
    }

    @Test
    void markPaid_withNoDate_usesToday_andAReferenceIsOptional() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(cycleEndingAug20());
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of());

        svc.markPaid(RUN_ID, "admin", "ADMIN");

        verify(payrollRunService).recordPayment(RUN_ID, java.time.LocalDate.now(), null);
    }

    @Test
    void markPaid_refusesADateInTheFuture_aDateBeforeTheCycleEnded_andAnOddReference_withoutTouchingTheRun() {
        when(payrollRunService.getActiveRun(RUN_ID)).thenReturn(cycleEndingAug20());

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        svc.markPaid(RUN_ID, "admin", "ADMIN", java.time.LocalDate.now().plusDays(1), null))
                .hasMessageContaining("cannot be in the future");
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        svc.markPaid(RUN_ID, "admin", "ADMIN", java.time.LocalDate.of(2026, 8, 19), null))
                .hasMessageContaining("before the pay cycle ended (2026-08-20)");
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        svc.markPaid(RUN_ID, "admin", "ADMIN", java.time.LocalDate.of(2026, 8, 31), "<script>"))
                .hasMessageContaining("payment reference");

        org.mockito.Mockito.verify(payrollRunService, org.mockito.Mockito.never())
                .transitionStatus(any(), any(), any(), any(), any());
        org.mockito.Mockito.verify(payrollRunService, org.mockito.Mockito.never()).recordPayment(any(), any(), any());
    }

    @Test
    void markPaid_stillRunsThePayslipCascade() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of());

        svc.markPaid(RUN_ID, "admin", "ADMIN");

        verify(payslipBatchService).refreshLockedRunSnapshots(eq(RUN_ID), eq("admin"));
        verify(payslipBatchService).lockForRun(RUN_ID);
        verify(payrollAttendanceSyncService).autoSyncDailyAttendanceFromPayroll(RUN_ID);
    }
}
