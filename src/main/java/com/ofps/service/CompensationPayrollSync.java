package com.ofps.service;

import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Keeps an open pay run in step with an approved increment. The employee row changes at the moment of approval and payroll reads
 * it each time it computes, so a run that has not been computed yet picks the increment up by itself. A run that HAS been computed
 * holds the old figure until someone recomputes it; this does that, for that one employee, as soon as the approval is committed:
 *
 * <ul>
 *   <li>COMPUTED or MANAGER_REVIEW, for a cycle the increment covers - the record is rebuilt (adjustments kept) and the run's
 *       totals refreshed.</li>
 *   <li>A run whose cycle opened BEFORE the increment's effective cycle is not touched: it correctly stays on the old CTC
 *       ({@link CompensationResolver}).</li>
 *   <li>APPROVED, PAYMENT_INITIATED and PAID are signed off and left alone.</li>
 * </ul>
 *
 * A failure here never undoes the approval: it is written to the audit trail for HR to act on. Same shape as
 * {@link TaxRegimePayrollSync}.
 */
@Component
public class CompensationPayrollSync {

    @Autowired private PayrollRecordRepository recordRepository;
    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayrollComputationService computation;
    @Autowired private AuditLogService auditLogService;

    // After the commit, so the recompute (its own transaction) reads the CTC that was just saved.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCompensationChanged(CompensationChangedEvent event) {
        try {
            applyToOpenRuns(event);
        } catch (Exception e) {
            System.err.println("[CompensationPayrollSync] could not apply the increment of " + event.employeeId()
                    + " to open pay runs: " + e.getMessage());
        }
    }

    // An approved bonus / allowance / arrears entry whose pay month's run has already been computed joins that run now; a run that
    // has not been computed picks the queue up when it is. Same rules as above: after the commit, and never able to undo the approval
    // (the entry then simply stays APPROVED and the next compute, or the confirm step, takes it).
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAdjustmentQueued(CompensationQueuedEvent event) {
        try {
            addToOpenRun(event);
        } catch (Exception e) {
            System.err.println("[CompensationPayrollSync] could not add request #" + event.requestId() + " for " + event.employeeId()
                    + " to its pay run: " + e.getMessage());
        }
    }

    // A wrongly typed salary corrected before any payslip: a run already calculated on the old figure is worked out again.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPayCorrected(PayCorrectedEvent event) {
        try {
            applyCorrection(event);
        } catch (Exception e) {
            System.err.println("[CompensationPayrollSync] could not apply the pay correction of " + event.employeeId()
                    + " to open pay runs: " + e.getMessage());
        }
    }

    void applyCorrection(PayCorrectedEvent event) {
        String actor = event.actor() != null ? event.actor() : "system";
        String what = "Pay correction of " + event.employeeId();
        Set<UUID> seen = new HashSet<>();
        for (PayrollRecord record : recordRepository.findByEmployeeId(event.employeeId())) {
            UUID runId = record.getRunId();
            if (runId == null || !seen.add(runId)) continue;
            PayrollRun run = runRepository.findById(runId).orElse(null);
            if (run == null || (run.getStatus() != PayrollRunStatus.COMPUTED && run.getStatus() != PayrollRunStatus.MANAGER_REVIEW)) {
                continue;
            }
            try {
                if (computation.recomputeOpenRecord(runId, event.employeeId(), actor)) {
                    auditLogService.logCommitted(actor, "PAY_CORRECTION_RECOMPUTE", "PAYROLL",
                            what + ": " + run.getPeriodLabel() + " (" + run.getStatus() + ") worked out again.");
                }
            } catch (Exception e) {
                auditLogService.logCommitted(actor, "PAY_CORRECTION_RECOMPUTE_FAILED", "PAYROLL",
                        what + ": " + run.getPeriodLabel() + " could not be recalculated (" + e.getMessage()
                                + "). Recompute this employee manually.");
            }
        }
    }

    void addToOpenRun(CompensationQueuedEvent event) {
        String actor = event.actor() != null ? event.actor() : "system";
        String what = "Request #" + event.requestId() + " for " + event.employeeId();
        PayrollRun run = runRepository.findAll().stream()
                .filter(r -> event.cycleStart().equals(r.getCycleStart()))
                .findFirst().orElse(null);
        if (run == null || run.getStatus() == null) return;     // no run yet: it is taken when one is computed
        switch (run.getStatus()) {
            case COMPUTED, MANAGER_REVIEW -> {
                try {
                    if (computation.recomputeOpenRecord(run.getId(), event.employeeId(), actor)) {
                        auditLogService.logCommitted(actor, "COMPENSATION_QUEUE_RECOMPUTE", "PAYROLL",
                                what + ": added to " + run.getPeriodLabel() + " (" + run.getStatus() + ").");
                    }
                } catch (Exception e) {
                    auditLogService.logCommitted(actor, "COMPENSATION_QUEUE_RECOMPUTE_FAILED", "PAYROLL",
                            what + ": " + run.getPeriodLabel() + " could not take it yet (" + e.getMessage()
                                    + "). It stays queued; recompute this employee to add it.");
                }
            }
            default -> { /* not computed yet: taken by the compute; signed off or PAID: history, never touched */ }
        }
    }

    void applyToOpenRuns(CompensationChangedEvent event) {
        String actor = event.actor() != null ? event.actor() : "system";
        String what = "Increment #" + event.requestId() + " for " + event.employeeId();
        Set<UUID> seen = new HashSet<>();
        for (PayrollRecord record : recordRepository.findByEmployeeId(event.employeeId())) {
            UUID runId = record.getRunId();
            if (runId == null || !seen.add(runId)) continue;
            PayrollRun run = runRepository.findById(runId).orElse(null);
            if (run == null || run.getStatus() == null) continue;
            // a cycle that opened before the increment takes effect still pays the old CTC: nothing to change
            if (run.getCycleStart() != null && run.getCycleStart().isBefore(event.effectiveFrom())) continue;

            switch (run.getStatus()) {
                case COMPUTED, MANAGER_REVIEW -> {
                    try {
                        if (computation.recomputeOpenRecord(runId, event.employeeId(), actor)) {
                            auditLogService.logCommitted(actor, "INCREMENT_RECOMPUTE", "PAYROLL",
                                    what + ": " + run.getPeriodLabel() + " (" + run.getStatus() + ") recomputed on the new CTC.");
                        }
                    } catch (Exception e) {
                        auditLogService.logCommitted(actor, "INCREMENT_RECOMPUTE_FAILED", "PAYROLL",
                                what + ": " + run.getPeriodLabel() + " could not be recomputed (" + e.getMessage()
                                        + "). Recompute this employee manually.");
                    }
                }
                default -> { /* not computed yet: picked up when it is; signed off or PAID: history, never touched */ }
            }
        }
    }
}
