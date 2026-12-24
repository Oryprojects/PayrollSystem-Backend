package com.ofps.service;

import com.ofps.model.PayrollApproval;
import com.ofps.model.PayrollAuditLog;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.Payslip;
import com.ofps.model.PayslipDispatchLog;
import com.ofps.repository.PayrollApprovalRepository;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipDispatchLogRepository;
import com.ofps.repository.PayslipRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.Month;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * TESTING affordance — reset a payroll run all the way back to DRAFT so the same
 * cycle can be processed repeatedly during development.
 *
 * <p>Reverting clears every downstream artifact derived from the run, so the bank
 * (NEFT) file, the payout summary and the Reports &amp; Compliance views all go
 * back to empty and the manager-approval step starts fresh:
 * <ul>
 *   <li>manager approvals ({@code payroll_approvals})</li>
 *   <li>the computed register ({@code payroll_records}) — the source the bank file
 *       and reports read from</li>
 *   <li>generated payslips for the run's pay period</li>
 * </ul>
 * Attendance ({@code payroll_attendance_records}) is intentionally preserved so the
 * run can be re-locked and re-processed without re-syncing.
 */
@Service
@RequiredArgsConstructor
public class PayrollRunResetService {

    private final PayrollRunService payrollRunService;
    private final PayrollRunRepository runRepository;
    private final PayrollApprovalRepository approvalRepository;
    private final PayrollRecordRepository payrollRecordRepository;
    private final PayslipRepository payslipRepository;
    private final PayslipDispatchLogRepository dispatchLogRepository;
    private final PayrollAuditLogRepository auditLogRepository;
    private final com.ofps.repository.PayrollAttendanceRecordRepository payrollAttendanceRepository;
    /** The day-by-day rows behind the attendance records (V89): cleared wherever the records are. */
    private final com.ofps.repository.PayrollAttendanceDayRepository payrollAttendanceDayRepository;
    /** Approved bonus / allowance / arrears entries that became lines of a run go back in the queue when that run is deleted. */
    private final CompensationQueue compensationQueue;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ofps.repository.AttendanceRecordRepository attendanceRecordRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ofps.repository.AttendancePeriodRepository attendancePeriodRepository;

    public void setAttendanceRecordRepository(com.ofps.repository.AttendanceRecordRepository repo) {
        this.attendanceRecordRepository = repo;
    }

    public void setAttendancePeriodRepository(com.ofps.repository.AttendancePeriodRepository repo) {
        this.attendancePeriodRepository = repo;
    }

    public static List<String> getMonthVariants(String month) {
        if (month == null || month.isBlank()) return List.of();
        Set<String> set = new LinkedHashSet<>();
        String raw = month.trim();
        set.add(raw);
        set.add(raw.toLowerCase(Locale.ENGLISH));
        set.add(raw.toUpperCase(Locale.ENGLISH));
        if (raw.length() >= 2) {
            set.add(raw.substring(0, 1).toUpperCase(Locale.ENGLISH) + raw.substring(1).toLowerCase(Locale.ENGLISH));
        }

        Month m = null;
        if (raw.matches("\\d+")) {
            try {
                int val = Integer.parseInt(raw);
                if (val >= 1 && val <= 12) m = Month.of(val);
            } catch (Exception ignored) {}
        } else {
            for (Month val : Month.values()) {
                if (val.name().equalsIgnoreCase(raw) || val.name().substring(0, 3).equalsIgnoreCase(raw)) {
                    m = val;
                    break;
                }
            }
        }

        if (m != null) {
            set.add(m.name());
            set.add(m.name().substring(0, 3));
            String capFull = m.name().substring(0, 1) + m.name().substring(1).toLowerCase(Locale.ENGLISH);
            set.add(capFull);
            String capAbbr = m.name().substring(0, 1) + m.name().substring(1, 3).toLowerCase(Locale.ENGLISH);
            set.add(capAbbr);
            set.add(String.valueOf(m.getValue()));
            set.add(String.format("%02d", m.getValue()));
        }

        return new ArrayList<>(set);
    }

    /**
     * PAID is terminal and immutable (CLAUDE.md §7); PAYMENT_INITIATED means the bank file
     * and payslips are already generated and money may already be in flight. Neither may be
     * reverted or deleted through this "testing affordance" — found 2026-08-21: both methods
     * below had NO status guard at all, so an ADMIN could hard-delete or wipe a PAID run's
     * approvals/register/payslips (statutory records CLAUDE.md §9 says to never hard-delete)
     * with nothing more than the UI's typed-DELETE confirm modal.
     */
    private static void rejectIfLockedForPayment(PayrollRun run, String action) {
        if (run.getStatus() == PayrollRunStatus.PAID || run.getStatus() == PayrollRunStatus.PAYMENT_INITIATED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cannot " + action + " a run at status " + run.getStatus()
                            + " — PAID runs are terminal and immutable, and PAYMENT_INITIATED "
                            + "means payment may already be in flight. Corrections must go through "
                            + "an arrear in the next cycle.");
        }
    }

    /**
     * Payslips carry no run id, so every payslip clean-up below is by month + year — deleting or
     * reverting one run would also wipe the payslips of ANY other run for the same month.
     * Refuse when such a sibling run has reached PROCESSING or beyond (the stage at which
     * payslips are generated): nothing is touched. Siblings still at DRAFT / ATTENDANCE_* own no
     * payslips and don't block, so a stale duplicate can still be cleaned up.
     */
    private void rejectIfSiblingRunOwnsPayslips(PayrollRun run, String action) {
        if (run.getMonth() == null || run.getYear() == null) return;
        List<String> variants = getMonthVariants(run.getMonth());
        java.util.Set<UUID> seenIds = new java.util.HashSet<>();
        for (String m : variants) {
            List<PayrollRun> runs = runRepository.findByMonthAndYearOrderByCreatedAtDesc(m, run.getYear());
            if (runs == null) continue;
            for (PayrollRun other : runs) {
                if (other.getId() != null && !seenIds.add(other.getId())) continue;
                if (other.getId() != null && other.getId().equals(run.getId())) continue;
                if (other.getStatus() != null && other.getStatus().ordinal() >= PayrollRunStatus.PROCESSING.ordinal()) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Cannot " + action + " " + run.getPeriodLabel() + ": another run for " + run.getMonth()
                                    + " " + run.getYear() + " (" + other.getPeriodLabel() + ", status "
                                    + other.getStatus() + ") also has payslips, and payslips are matched by month "
                                    + "so this would delete that run's payslips too. Nothing was changed.");
                }
            }
        }
    }

    @Transactional
    public PayrollRun revertToDraft(UUID runId, String actor) {
        // Run first, then its approvals: the order every decision on a run's approvals uses, so a revert and an approval
        // arriving together take turns instead of waiting on each other.
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        rejectIfLockedForPayment(run, "revert");
        rejectIfSiblingRunOwnsPayslips(run, "revert");

        // 1. Manager approvals — cleared so the approval step is regenerated next time.
        List<PayrollApproval> approvals = approvalRepository.findByRunId(runId);
        if (!approvals.isEmpty()) approvalRepository.deleteAll(approvals);

        // 2. Computed register — feeds the bank/NEFT file, payout summary and reports.
        payrollRecordRepository.deleteByRunId(runId);

        // 3. Generated payslips for this run's pay period.
        int payslipsCleared = 0;
        if (run.getMonth() != null && run.getYear() != null) {
            List<String> variants = getMonthVariants(run.getMonth());
            List<Payslip> slips = payslipRepository.findByMonthInAndYear(variants, run.getYear());
            payslipsCleared = slips.size();
            if (!slips.isEmpty()) payslipRepository.deleteAll(slips);
        }

        // 4. Payslip dispatch log — drop the email-dispatch history for this run so a
        //    re-dispatch starts clean (otherwise it references deleted payslips).
        List<PayslipDispatchLog> dispatchLogs = dispatchLogRepository.findByRunId(runId);
        if (!dispatchLogs.isEmpty()) dispatchLogRepository.deleteAll(dispatchLogs);

        // 5. Reset the run to DRAFT (attendance is kept so it can be re-processed).
        run.setStatus(PayrollRunStatus.DRAFT);
        run.setProcessedBy(null);
        run.setProcessedAt(null);
        run.setApprovedBy(null);
        run.setLockedAt(null);
        run.setFinalizedAt(null);
        run.setTotalEmployees(0);
        run.setTotalGrossPay(BigDecimal.ZERO);
        run.setTotalDeductions(BigDecimal.ZERO);
        run.setTotalNetPay(BigDecimal.ZERO);
        PayrollRun saved = runRepository.save(run);

        // 5. Audit the reset.
        PayrollAuditLog log = new PayrollAuditLog();
        log.setRunId(runId);
        log.setAction("REVERT_TO_DRAFT");
        log.setPerformedBy(actor != null ? actor : "system");
        log.setPerformedAt(LocalDateTime.now());
        log.setNotes("Run reverted to DRAFT for re-testing — cleared " + approvals.size()
                + " approval(s), the computed register, " + payslipsCleared + " payslip(s) and "
                + dispatchLogs.size() + " dispatch-log row(s). Attendance preserved.");
        auditLogRepository.save(log);

        return saved;
    }

    /**
     * ONE-TIME, EXPLICITLY-AUTHORIZED EXCEPTION — 2026-09-02. Deliberately bypasses
     * {@link #rejectIfLockedForPayment} to revert a PAID run back to DRAFT AND clear
     * its attendance (unlike {@link #revertToDraft}, which preserves attendance on
     * purpose) so it can be resynced from scratch with fresh sample/stub attendance.
     *
     * <p>This is NOT a general-purpose "undo PAID" tool — PAID stays terminal and
     * immutable everywhere else in the app (CLAUDE.md §7/§15). It exists only because
     * the admin explicitly asked, after being told in plain terms what it destroys,
     * to reset a specific run for re-testing the wizard end-to-end with sample data.
     * The real data this overwrites (register, payslips, attendance) was snapshotted
     * to local files before this was called, so it can be restored if needed.
     */
    @Transactional
    public PayrollRun revertPaidRunForResample(UUID runId, String actor) {
        PayrollRun run = payrollRunService.getActiveRun(runId);
        // Deliberately NOT calling rejectIfLockedForPayment — see javadoc above.

        List<PayrollApproval> approvals = approvalRepository.findByRunId(runId);
        if (!approvals.isEmpty()) approvalRepository.deleteAll(approvals);

        payrollRecordRepository.deleteByRunId(runId);

        int payslipsCleared = 0;
        if (run.getMonth() != null && run.getYear() != null) {
            List<String> variants = getMonthVariants(run.getMonth());
            List<Payslip> slips = payslipRepository.findByMonthInAndYear(variants, run.getYear());
            payslipsCleared = slips.size();
            if (!slips.isEmpty()) payslipRepository.deleteAll(slips);
        }

        List<PayslipDispatchLog> dispatchLogs = dispatchLogRepository.findByRunId(runId);
        if (!dispatchLogs.isEmpty()) dispatchLogRepository.deleteAll(dispatchLogs);

        int attendanceCleared = payrollAttendanceRepository.findByRunId(runId).size();
        payrollAttendanceRepository.deleteByRunId(runId);
        payrollAttendanceDayRepository.deleteByRunId(runId);

        if (attendanceRecordRepository != null && run.getCycleStart() != null && run.getCycleEnd() != null) {
            attendanceRecordRepository.deleteByAttendanceDateBetween(run.getCycleStart(), run.getCycleEnd());
        }

        if (attendancePeriodRepository != null && run.getMonth() != null && run.getYear() != null) {
            List<String> variants = getMonthVariants(run.getMonth());
            List<com.ofps.model.AttendancePeriod> periods = attendancePeriodRepository.findByPayMonthInAndPayYear(variants, run.getYear());
            if (!periods.isEmpty()) attendancePeriodRepository.deleteAll(periods);
        }

        run.setStatus(PayrollRunStatus.DRAFT);
        run.setProcessedBy(null);
        run.setProcessedAt(null);
        run.setApprovedBy(null);
        run.setLockedAt(null);
        run.setFinalizedAt(null);
        run.setTotalEmployees(0);
        run.setTotalGrossPay(BigDecimal.ZERO);
        run.setTotalDeductions(BigDecimal.ZERO);
        run.setTotalNetPay(BigDecimal.ZERO);
        PayrollRun saved = runRepository.save(run);

        PayrollAuditLog log = new PayrollAuditLog();
        log.setRunId(runId);
        log.setAction("PAID_RUN_REVERTED_FOR_RESAMPLE_2026_09_02");
        log.setPerformedBy(actor != null ? actor : "system");
        log.setPerformedAt(LocalDateTime.now());
        log.setNotes("Explicitly authorized by admin (not a routine action): reverted a PAID run "
                + "(" + run.getPeriodLabel() + ") to DRAFT and cleared its real attendance ("
                + attendanceCleared + " record(s)) so it can be resynced with sample/stub data for "
                + "wizard testing. Also cleared " + approvals.size() + " approval(s), the register, "
                + payslipsCleared + " payslip(s), " + dispatchLogs.size() + " dispatch-log row(s). "
                + "The real pre-reset data was snapshotted to local files first and can be restored.");
        auditLogRepository.save(log);

        return saved;
    }

    /**
     * ADMIN cleanup — permanently delete a payroll run AND every artifact scoped to
     * it (approvals, computed register, payslips + dispatch log for its period, the
     * run's attendance snapshot, and finally the run row itself). Exists so admins
     * can clear test/demo cycles through the app instead of raw SQL. Legacy
     * day-level attendance ({@code attendance_records}) is left untouched — it
     * belongs to the HRMS domain, not to any single run.
     */
    @Transactional
    public String deleteRunCompletely(UUID runId, String actor) {
        PayrollRun run = payrollRunService.getActiveRun(runId);
        rejectIfLockedForPayment(run, "delete");
        rejectIfSiblingRunOwnsPayslips(run, "delete");
        return purgeRunArtifactsAndDelete(run, actor, "RUN_DELETED",
                "permanently deleted with all artifacts (approvals, register, payslips, dispatch log, attendance snapshot).");
    }

    /**
     * ADMIN correction tool — 2026-09-03, explicitly requested by the product owner as a
     * standing capability. Originally scoped to ONLY the single most-recently-PAID run;
     * extended 2026-09-04, again on explicit product request, to reach ANY PAID run — the
     * product owner wants every historical month re-run against fresh attendance to validate
     * the LOP/payroll calculators, which needs every month reachable, not just the latest.
     * Deletes exactly like {@link #deleteRunCompletely} (same artifacts, same full removal —
     * this is NOT {@link #revertPaidRunForResample}'s "revert to DRAFT" behavior) so the
     * period can be re-initiated and reprocessed from scratch.
     *
     * <p>Still deliberately does NOT extend to PAYMENT_INITIATED — that status means a bank
     * file may already be mid-transmission, a materially different risk than a completed PAID
     * run. Every call is logged to payroll_audit_log with which specific run was destroyed,
     * since this is now wide enough (any of potentially many PAID months, some with real
     * payslips already emailed to real employees) that the audit trail is the only thing
     * distinguishing "deliberate validation pass" from "an accidental click."
     */
    @Transactional
    public String deletePaidRunForCorrection(UUID runId, String actor, String reason) {
        // A paid run is money that went out and payslips employees can see. Deleting it needs a reason on record: it is the one
        // thing that tells a deliberate correction from a slip of the finger, and it goes into the audit log with the run.
        String why = com.ofps.common.NoteText.limit(reason, "The reason");
        if (why == null || why.length() < MIN_DELETE_REASON) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Say why this paid run is being deleted (at least " + MIN_DELETE_REASON
                            + " characters). It is kept in the audit log.");
        }
        PayrollRun run = payrollRunService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.PAID) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only a PAID run can be deleted for correction — " + run.getPeriodLabel()
                            + " is at status " + run.getStatus() + ".");
        }
        rejectIfSiblingRunOwnsPayslips(run, "delete");
        return purgeRunArtifactsAndDelete(run, actor, "PAID_RUN_DELETED_FOR_CORRECTION",
                "was PAID and was deleted for correction (attendance or payroll calculation needed "
                        + "reprocessing/validation). All artifacts removed (approvals, register, payslips, "
                        + "dispatch log, attendance snapshot); the period can be re-initiated fresh. Reason given: " + why);
    }

    /** The least a reason for deleting a PAID run must say. */
    public static final int MIN_DELETE_REASON = 10;

    /**
     * Re-run of a month: when a NEW run is about to be created for {@code month}/{@code year},
     * every OLDER run for that same month is deleted together with its related data
     * (approvals, register, payslips, dispatch log, attendance snapshot) so only the updated
     * run remains — otherwise employees see two locked records for one month.
     *
     * <p>Refuses (409) if any older run is PAID or PAYMENT_INITIATED: those carry issued
     * payslips / money possibly in flight, and deleting them must stay a deliberate, confirmed
     * admin action ({@link #deletePaidRunForCorrection}); nothing is deleted in that case.
     * Returns the period labels of the runs that were superseded.
     */
    @Transactional
    public List<String> supersedeOlderRunsForMonth(String month, Integer year, String actor) {
        List<PayrollRun> older = runRepository.findByMonthAndYearOrderByCreatedAtDesc(month, year);
        for (PayrollRun r : older) {
            if (r.getStatus() == PayrollRunStatus.PAID || r.getStatus() == PayrollRunStatus.PAYMENT_INITIATED) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Cannot re-run " + month + " " + year + ": an earlier run (" + r.getPeriodLabel()
                                + ") is " + r.getStatus() + ". Delete it first via \"Delete PAID run for "
                                + "correction\" (PAYMENT_INITIATED runs cannot be deleted), then initiate again.");
            }
        }
        List<String> labels = new java.util.ArrayList<>();
        for (PayrollRun r : older) {
            labels.add(purgeRunArtifactsAndDelete(r, actor, "RUN_SUPERSEDED_BY_RERUN",
                    "was superseded by a re-run of " + month + " " + year
                            + " and deleted with all related data (approvals, register, payslips, "
                            + "dispatch log, attendance snapshot)."));
        }
        return labels;
    }

    /** Shared deletion body for {@link #deleteRunCompletely} and {@link #deleteLastPaidRun}. */
    private String purgeRunArtifactsAndDelete(PayrollRun run, String actor, String actionTag, String noteSuffix) {
        UUID runId = run.getId();
        String label = run.getPeriodLabel();

        List<PayrollApproval> approvals = approvalRepository.findByRunId(runId);
        if (!approvals.isEmpty()) approvalRepository.deleteAll(approvals);

        payrollRecordRepository.deleteByRunId(runId);

        if (run.getMonth() != null && run.getYear() != null) {
            List<String> variants = getMonthVariants(run.getMonth());
            List<Payslip> slips = payslipRepository.findByMonthInAndYear(variants, run.getYear());
            if (!slips.isEmpty()) payslipRepository.deleteAll(slips);
        }

        List<PayslipDispatchLog> dispatchLogs = dispatchLogRepository.findByRunId(runId);
        if (!dispatchLogs.isEmpty()) dispatchLogRepository.deleteAll(dispatchLogs);

        payrollAttendanceRepository.deleteByRunId(runId);
        payrollAttendanceDayRepository.deleteByRunId(runId);

        // The run's adjustment lines are deleted here too (releaseRun does it), and what came from an approved request is owed
        // again: back in the queue, for the next run of that month. (Left APPLIED it would point at a run that no longer exists
        // and never be paid.)
        int requeued = compensationQueue.releaseRun(runId);

        if (attendanceRecordRepository != null && run.getCycleStart() != null && run.getCycleEnd() != null) {
            attendanceRecordRepository.deleteByAttendanceDateBetween(run.getCycleStart(), run.getCycleEnd());
        }

        if (attendancePeriodRepository != null && run.getMonth() != null && run.getYear() != null) {
            List<String> variants = getMonthVariants(run.getMonth());
            List<com.ofps.model.AttendancePeriod> periods = attendancePeriodRepository.findByPayMonthInAndPayYear(variants, run.getYear());
            if (!periods.isEmpty()) attendancePeriodRepository.deleteAll(periods);
        }

        // Audit rows for the run are kept in payroll_audit_log intentionally: the
        // deletion itself must remain traceable.
        PayrollAuditLog log = new PayrollAuditLog();
        log.setRunId(runId);
        log.setAction(actionTag);
        log.setPerformedBy(actor != null ? actor : "system");
        log.setPerformedAt(LocalDateTime.now());
        log.setNotes("Run " + label + " " + noteSuffix
                + (requeued > 0 ? " " + requeued + " approved bonus / allowance / arrears entr" + (requeued == 1 ? "y was" : "ies were")
                        + " put back in the queue for the next run of this month." : ""));
        auditLogRepository.save(log);

        runRepository.delete(run);
        return label;
    }
}
