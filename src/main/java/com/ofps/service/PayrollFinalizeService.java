package com.ofps.service;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Finalizes a payroll run: PAYMENT_INITIATED -> PAID, then runs the PAID-side cascade.
 *
 * <p>The wizard previously reached PAID via the bare {@code transitionStatus('PAID')}
 * PATCH, which only flipped status. This service closes that gap: the FSM transition
 * and the payslip snapshot/lock cascade run in ONE transaction, so the run is marked
 * PAID only if the cascade also succeeds.
 *
 * <p>The transition itself stays owned by {@link PayrollRunService} (guard + role check
 * + audit log are unchanged); this service only orchestrates transition + cascade.
 */
@Service
public class PayrollFinalizeService {

    private final PayrollRunService payrollRunService;
    private final PayrollPayslipBatchService payslipBatchService;
    private final com.ofps.repository.PayrollRecordRepository recordRepository;
    private final NotificationService notificationService;
    private final PayrollAttendanceSyncService payrollAttendanceSyncService;

    public PayrollFinalizeService(PayrollRunService payrollRunService,
                                  PayrollPayslipBatchService payslipBatchService,
                                  com.ofps.repository.PayrollRecordRepository recordRepository,
                                  NotificationService notificationService,
                                  PayrollAttendanceSyncService payrollAttendanceSyncService) {
        this.payrollRunService = payrollRunService;
        this.payslipBatchService = payslipBatchService;
        this.recordRepository = recordRepository;
        this.notificationService = notificationService;
        this.payrollAttendanceSyncService = payrollAttendanceSyncService;
    }

    /**
     * Mark a run PAID and run the full PAID-side cascade atomically:
     * payslip snapshot + LOCK (employee self-service serves only
     * Locked payslips), and a per-employee notification. The run is marked PAID
     * only if the whole cascade succeeds.
     *
     * @throws org.springframework.security.access.AccessDeniedException role not ADMIN (403)
     * @throws IllegalStateException run not in PAYMENT_INITIATED (409 — PAID has no outgoing edges)
     */
    public PayrollRun markPaid(UUID runId, String actorName, String actorRole) {
        return markPaid(runId, actorName, actorRole, null, null);
    }

    /** The bank's reference: letters, digits and a few separators, as a NEFT batch number or UTR is written. */
    private static final java.util.regex.Pattern REFERENCE = java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9 ._/#-]{0,59}");

    /**
     * As above, recording the day the money went out and the bank's reference for it.
     *
     * @param paymentDate defaults to today; cannot be in the future, nor before the run's own pay cycle ended
     * @param paymentReference optional; 60 characters at most, written the way a NEFT batch number or UTR is
     */
    @Transactional
    public PayrollRun markPaid(UUID runId, String actorName, String actorRole,
                               java.time.LocalDate paymentDate, String paymentReference) {
        String reference = paymentReference == null || paymentReference.isBlank() ? null : paymentReference.trim();
        if (reference != null && !REFERENCE.matcher(reference).matches()) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "The payment reference can have letters, numbers, spaces and . _ / # - only, up to 60 characters.");
        }
        java.time.LocalDate today = java.time.LocalDate.now();
        java.time.LocalDate paidOn = paymentDate != null ? paymentDate : today;
        if (paidOn.isAfter(today)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "The payment date cannot be in the future.");
        }
        PayrollRun before = payrollRunService.getActiveRun(runId);
        if (before != null && before.getCycleEnd() != null && paidOn.isBefore(before.getCycleEnd())) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "The payment date cannot be before the pay cycle ended (" + before.getCycleEnd() + ").");
        }

        // 1. Guarded FSM transition (validates PAYMENT_INITIATED -> PAID, role, audit, finalizedAt).
        PayrollRun run = payrollRunService.transitionStatus(
                runId, PayrollRunStatus.PAID, null, actorRole,
                "Payment confirmed and run finalized by " + actorName + "; paid on " + paidOn
                        + (reference != null ? ", reference " + reference : ""));
        payrollRunService.recordPayment(runId, paidOn, reference);   // same managed row as `run`, so it carries them

        // 2. Refresh/generate payslip snapshots for this run to match the finalized approved register:
        payslipBatchService.refreshLockedRunSnapshots(runId, actorName);

        // 3. …then LOCK them — this is the moment payslips become visible in
        //    employee self-service (which filters on status "Locked").
        payslipBatchService.lockForRun(runId);

        // 4. Notify each employee their payslip is available (idempotent-enough:
        //    only fires on the one successful PAYMENT_INITIATED -> PAID transition).
        // Previously built `new Notification()` and saved it directly, bypassing
        // NotificationService entirely — the "Payslip Generated" preference toggle
        // (NotificationPreference.Category.PAYSLIP_GENERATED) had zero effect on the
        // real event because nothing ever checked it. Routed through the single gate
        // (CLAUDE.md §15) so both the company-wide switch and each employee's own
        // preference are finally respected. Found and fixed 2026-08-21.
        String period = run.getMonth() + " " + run.getYear();
        java.util.List<String> employeeIds = recordRepository.findByRunId(runId).stream()
                .map(com.ofps.model.PayrollRecord::getEmployeeId)
                .filter(java.util.Objects::nonNull)
                .toList();
        notificationService.notifyEmployees(employeeIds,
                com.ofps.model.NotificationPreference.Category.PAYSLIP_GENERATED,
                "Payslip available — " + period,
                "Your salary for " + period + " has been paid. "
                        + "Your payslip is now available under Payslips.",
                "success", String.valueOf(runId));
        
        // 5. Auto-sync daily attendance for HR/Manager panels to perfectly match the finalized payroll
        payrollAttendanceSyncService.autoSyncDailyAttendanceFromPayroll(runId);

        return run;
    }
}
