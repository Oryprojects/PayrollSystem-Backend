package com.ofps.service;

import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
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
 * Keeps the salary in step with the tax regime. The regime lives on the employee and payroll reads it each time it
 * computes, so a run that has not been computed yet picks a switch up by itself. A run that HAS been computed holds TDS
 * (and so net pay) worked out on the old regime until someone recomputes it; this does that, for that one employee, as
 * soon as the switch is committed:
 *
 * <ul>
 *   <li>COMPUTED or MANAGER_REVIEW - the record is rebuilt (adjustments kept) and the run's totals refreshed.</li>
 *   <li>APPROVED or PAYMENT_INITIATED - signed off, so left alone; a note in the audit trail says the new regime
 *       applies from the next run.</li>
 *   <li>PAID - immutable history, untouched.</li>
 * </ul>
 *
 * A failure here never undoes the switch: it is written to the audit trail for HR to act on.
 */
@Component
public class TaxRegimePayrollSync {

    @Autowired private PayrollRecordRepository recordRepository;
    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayrollComputationService computation;
    @Autowired private AuditLogService auditLogService;

    // After the commit, so the recompute (its own transaction) reads the regime that was just saved.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRegimeChanged(TaxRegimeChangedEvent event) {
        try {
            applyToOpenRuns(event);
        } catch (Exception e) {
            System.err.println("[TaxRegimePayrollSync] could not apply the regime change of " + event.employeeId()
                    + " to open pay runs: " + e.getMessage());
        }
    }

    void applyToOpenRuns(TaxRegimeChangedEvent event) {
        String actor = event.actor() != null ? event.actor() : "system";
        String what = event.employeeId() + " moved from " + label(event.fromRegime()) + " to " + label(event.toRegime());
        Set<UUID> seen = new HashSet<>();
        for (PayrollRecord record : recordRepository.findByEmployeeId(event.employeeId())) {
            UUID runId = record.getRunId();
            if (runId == null || !seen.add(runId)) continue;
            PayrollRun run = runRepository.findById(runId).orElse(null);
            if (run == null || run.getStatus() == null) continue;

            switch (run.getStatus()) {
                case COMPUTED, MANAGER_REVIEW -> {
                    try {
                        if (computation.recomputeOpenRecord(runId, event.employeeId(), actor)) {
                            auditLogService.logCommitted(actor, "REGIME_CHANGE_RECOMPUTE", "PAYROLL",
                                    what + ": " + run.getPeriodLabel() + " (" + run.getStatus() + ") recomputed on the new regime.");
                        }
                    } catch (Exception e) {
                        auditLogService.logCommitted(actor, "REGIME_CHANGE_RECOMPUTE_FAILED", "PAYROLL",
                                what + ": " + run.getPeriodLabel() + " could not be recomputed (" + e.getMessage()
                                        + "). Recompute this employee manually.");
                    }
                }
                case APPROVED, PAYMENT_INITIATED -> auditLogService.logCommitted(actor, "REGIME_CHANGE_NEXT_RUN", "PAYROLL",
                        what + ": " + run.getPeriodLabel() + " is already " + run.getStatus()
                                + ", so the new regime applies from the next pay run.");
                default -> { /* not computed yet: picked up when it is; PAID: history, never touched */ }
            }
        }
    }

    private static String label(String regime) {
        return TaxRegimeService.OLD_REGIME.equals(regime) ? "the Old Regime" : "the New Regime";
    }
}
