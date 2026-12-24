package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.dto.payroll.*;
import com.ofps.model.*;
import com.ofps.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class PayrollComputationService {

    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayrollRunService runService;
    @Autowired private PayrollRecordRepository recordRepository;
    @Autowired private PayrollAttendanceRecordRepository attendanceRepo;
    @Autowired private EmployeeRepository employeeRepo;
    @Autowired private PayrollService payrollService;
    @Autowired private PayrollApprovalService approvalService;
    @Autowired private PayrollApprovalRepository approvalRepository;
    @Autowired private com.ofps.service.calc.LopCalculator lopCalculator;
    @Autowired private PayrollAdjustmentRepository adjustmentRepository;
    @Autowired private TaxCalculationService taxCalculationService;
    @Autowired private TaxDeclarationRepository taxDeclarationRepository;
    @Autowired private AuditLogService auditLogService;
    @Autowired private PayrollPayslipBatchService payslipBatchService;
    @Autowired private PayrollAuditLogRepository payrollAuditLogRepository;
    @Autowired private PayslipRepository payslipRepository;
    @Autowired private CompensationResolver compensationResolver;
    @Autowired private CompensationQueue compensationQueue;
    /** Marks the first month on a revised salary in the register; absent in a bare unit test. */
    @Autowired(required = false) private SalaryRevisedMarker salaryRevisedMarker;

    // ── Core computation ──────────────────────────────────────────────────────

    /**
     * Computes the run. FSM (REDESIGN.md §2):
     * ATTENDANCE_LOCKED → PROCESSING is triggered by the ADMIN caller;
     * PROCESSING → COMPUTED (success) and PROCESSING → ATTENDANCE_LOCKED (failure)
     * are SYSTEM-internal transitions. A COMPUTED run is first sent back to
     * PROCESSING (admin recompute) and recomputed. Idempotent.
     */
    @Transactional
    public PayrollComputationResultDTO computeAll(UUID runId, String actorName, String actorRole) {
        // Settings, tax slabs, PT ladder and salary components are read once for the whole run, not once per
        // employee per use (ConfigScope lives only for this call, so a setting saved a moment ago is honoured).
        return com.ofps.common.ConfigScope.run(() -> computeAllInScope(runId, actorName, actorRole));
    }

    private PayrollComputationResultDTO computeAllInScope(UUID runId, String actorName, String actorRole) {
        PayrollRun run = runService.getActiveRun(runId);
        PayrollRunStatus status = run.getStatus();

        if (status == PayrollRunStatus.ATTENDANCE_LOCKED) {
            runService.transitionStatus(runId, PayrollRunStatus.PROCESSING,
                    null, actorRole, "Computation triggered by " + actorName);
        } else if (status == PayrollRunStatus.COMPUTED) {
            // Admin recompute: COMPUTED → PROCESSING
            runService.transitionStatus(runId, PayrollRunStatus.PROCESSING,
                    null, actorRole, "Recompute triggered by " + actorName);
        } else if (status != PayrollRunStatus.PROCESSING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Run must be ATTENDANCE_LOCKED (or COMPUTED for recompute, or retrying PROCESSING)"
                            + " to compute payroll. Current status: " + status);
        }

        // LOP formula resolved ONCE per run from company settings (admin-configurable)
        String formula = lopCalculator.configuredFormula();
        int calDays = (int) ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1;

        try {
            // Delete any previous records for this run (idempotent recompute)
            recordRepository.deleteByRunId(runId);

            List<PayrollAttendanceRecord> attendanceRecords =
                    attendanceRepo.findByRunIdAndDeletedFalse(runId);
            // Bonus / performance allowance / arrears entries approved for this cycle become lines of the run first, so the fold
            // below carries them like any other line.
            materializeQueued(run, attendanceRecords, actorName);
            // Adjustments the run already holds (bonus / incentive / arrears a manager applied in review, queued entries
            // materialised into the run). The records are rebuilt from scratch below, so they are folded back in as each is made.
            Map<String, List<PayrollAdjustment>> held = heldAdjustmentsByEmployee(runId);
            // every employee's tax declaration in one query instead of one per employee
            payrollService.preloadTaxDeclarations(
                    attendanceRecords.stream().map(PayrollAttendanceRecord::getEmployeeId)
                            .filter(java.util.Objects::nonNull).toList(),
                    java.time.Month.valueOf(run.getMonth().toUpperCase()).getValue(), run.getYear());

            List<FailedEmployeeDTO> failures = new ArrayList<>();
            int successCount = 0;

            for (PayrollAttendanceRecord att : attendanceRecords) {
                try {
                    PayrollRecord rec = computeRecordKeepingAdjustments(run, att, formula, calDays, held);
                    recordRepository.save(rec);
                    successCount++;
                } catch (Exception ex) {
                    failures.add(new FailedEmployeeDTO(
                            att.getEmployeeId(),
                            att.getEmployeeName(),
                            ex.getMessage()));
                }
            }

            // Update run aggregate totals
            BigDecimal totalGross = Money.of(recordRepository.sumGrossEarningsByRunId(runId));
            BigDecimal totalDed   = Money.of(recordRepository.sumTotalDeductionsByRunId(runId));
            BigDecimal totalNet   = Money.of(recordRepository.sumNetPayByRunId(runId));

            run.setTotalEmployees(successCount);
            run.setTotalGrossPay(totalGross);
            run.setTotalDeductions(totalDed);
            run.setTotalNetPay(totalNet);
            run.setProcessedBy(actorName);
            run.setProcessedAt(LocalDateTime.now());
            runRepository.save(run);

            // SYSTEM transition: PROCESSING → COMPUTED
            runService.systemTransition(runId, PayrollRunStatus.COMPUTED,
                    "Computation finished: " + successCount + " ok, " + failures.size() + " failed");

            // ── Self-verification loop ────────────────────────────────────────
            // Recompute-and-compare every stored record (accounting identities +
            // engine parity). On mismatch, automatically recompute ONCE and
            // re-verify — the engine is deterministic, so a second failure is a
            // real defect and is surfaced instead of silently passing.
            MathVerificationResultDTO verification = getMathVerification(runId);
            if (!verification.isAllPassed()) {
                auditLogService.log(actorName, "PAYROLL_AUTO_RECOMPUTE", "PAYROLL",
                        "Verification found " + verification.getMismatchCount()
                        + " mismatch(es) — automatic recompute triggered");
                recordRepository.deleteByRunId(runId);
                failures.clear();
                successCount = 0;
                for (PayrollAttendanceRecord att : attendanceRecords) {
                    try {
                        recordRepository.save(computeRecordKeepingAdjustments(run, att, formula, calDays, held));
                        successCount++;
                    } catch (Exception ex) {
                        failures.add(new FailedEmployeeDTO(att.getEmployeeId(),
                                att.getEmployeeName(), ex.getMessage()));
                    }
                }
                totalGross = Money.of(recordRepository.sumGrossEarningsByRunId(runId));
                totalDed   = Money.of(recordRepository.sumTotalDeductionsByRunId(runId));
                totalNet   = Money.of(recordRepository.sumNetPayByRunId(runId));
                run.setTotalEmployees(successCount);
                run.setTotalGrossPay(totalGross);
                run.setTotalDeductions(totalDed);
                run.setTotalNetPay(totalNet);
                runRepository.save(run);
                verification = getMathVerification(runId);
            }

            PayrollComputationResultDTO result = new PayrollComputationResultDTO();
            result.setRunId(runId);
            result.setTotalProcessed(attendanceRecords.size());
            result.setSuccessCount(successCount);
            result.setFailedCount(failures.size());
            result.setTotalGrossEarnings(totalGross);
            result.setTotalDeductions(totalDed);
            result.setTotalNetPay(totalNet);
            result.setLopFormulaKey(formula);
            result.setFailures(failures);
            result.setVerificationPassed(verification.isAllPassed());
            result.setVerificationMismatchCount(verification.getMismatchCount());
            result.setVerificationNote(verification.isAllPassed()
                    ? "All " + verification.getTotalChecked()
                      + " records verified: earnings/deduction/net identities + engine-parity recompute."
                    : verification.getMismatchCount()
                      + " record(s) still mismatched after automatic recompute — review before approval.");
            return result;

        } catch (RuntimeException fatal) {
            // SYSTEM back-edge on computation failure: PROCESSING → ATTENDANCE_LOCKED.
            // Logged in the audit trail; surfaced to the caller as a 500.
            runService.systemTransition(runId, PayrollRunStatus.ATTENDANCE_LOCKED,
                    "Computation failed: " + fatal.getMessage());
            PayrollComputationResultDTO failed = new PayrollComputationResultDTO();
            failed.setRunId(runId);
            failed.setSuccessCount(0);
            failed.setFailedCount(0);
            failed.setLopFormulaKey(formula);
            failed.setFailures(List.of(new FailedEmployeeDTO(
                    "*", "Run-level failure", fatal.getMessage())));
            return failed;
        }
    }

    /**
     * ONE-TIME, AUDITED correction for the 2026-09-02 LOP-divisor rule change
     * (CLAUDE.md §6.2): recomputes a PAID run's {@code payroll_records} through
     * the real engine using its EXISTING, preserved attendance
     * ({@code payroll_attendance_records} is never touched — no re-sync, no risk
     * of losing HR-reviewed LOP days), then refreshes the matching Payslip
     * snapshots to match. Explicitly bypasses the normal PAID-immutability guard
     * ({@code PayrollRunResetService.rejectIfLockedForPayment}) because that guard
     * exists to stop admins from re-processing against DIFFERENT attendance or
     * deleting history — neither happens here. Deliberately does NOT call
     * {@code PayrollFinalizeService.markPaid} or {@code NotificationService}, so no
     * employee notification/email is sent and Payslip status (e.g. "Locked") is
     * left exactly as it was. Not exposed as a general API — call only for this
     * specific, reviewed migration.
     */
    @Transactional
    public PayrollComputationResultDTO recomputeInPlacePreservingAttendance(UUID runId, String actorName) {
        PayrollRun run = runRepository.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "PayrollRun not found: " + runId));
        PayrollRunStatus originalStatus = run.getStatus();

        String formula = lopCalculator.configuredFormula();
        int calDays = (int) ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1;

        recordRepository.deleteByRunId(runId);
        List<PayrollAttendanceRecord> attendanceRecords = attendanceRepo.findByRunIdAndDeletedFalse(runId);
        Map<String, List<PayrollAdjustment>> held = heldAdjustmentsByEmployee(runId);

        List<FailedEmployeeDTO> failures = new ArrayList<>();
        int successCount = 0;
        for (PayrollAttendanceRecord att : attendanceRecords) {
            try {
                recordRepository.save(computeRecordKeepingAdjustments(run, att, formula, calDays, held));
                successCount++;
            } catch (Exception ex) {
                failures.add(new FailedEmployeeDTO(att.getEmployeeId(), att.getEmployeeName(), ex.getMessage()));
            }
        }

        BigDecimal totalGross = Money.of(recordRepository.sumGrossEarningsByRunId(runId));
        BigDecimal totalDed   = Money.of(recordRepository.sumTotalDeductionsByRunId(runId));
        BigDecimal totalNet   = Money.of(recordRepository.sumNetPayByRunId(runId));
        run.setTotalEmployees(successCount);
        run.setTotalGrossPay(totalGross);
        run.setTotalDeductions(totalDed);
        run.setTotalNetPay(totalNet);
        // Status is untouched (stays PAID) — this is a figures-only correction, not an FSM transition.
        runRepository.save(run);

        PayslipBatchResultDTO payslipResult = payslipBatchService.refreshLockedRunSnapshots(runId, actorName);

        PayrollAuditLog log = new PayrollAuditLog();
        log.setRunId(runId);
        log.setAction("LOP_DIVISOR_RECOMPUTE_2026_09_02");
        log.setPerformedBy(actorName != null ? actorName : "system");
        log.setPerformedAt(LocalDateTime.now());
        log.setNotes("Recomputed under the 2026-09-02 LOP-divisor rule change (CLAUDE.md §6.2: cycle-span "
                + "divisor, the days of the pay cycle). Attendance preserved unchanged. "
                + successCount + " record(s) recomputed, " + failures.size() + " failed. Payslip snapshots: "
                + payslipResult.getGenerated() + " refreshed, " + payslipResult.getSkippedLocked() + " skipped, "
                + payslipResult.getFailed() + " failed. Run status untouched (" + originalStatus + "). "
                + "No employee notification or email dispatched.");
        payrollAuditLogRepository.save(log);

        PayrollComputationResultDTO result = new PayrollComputationResultDTO();
        result.setRunId(runId);
        result.setTotalProcessed(attendanceRecords.size());
        result.setSuccessCount(successCount);
        result.setFailedCount(failures.size());
        result.setTotalGrossEarnings(totalGross);
        result.setTotalDeductions(totalDed);
        result.setTotalNetPay(totalNet);
        result.setLopFormulaKey(formula);
        result.setFailures(failures);
        return result;
    }

    /**
     * INCIDENT RECOVERY — 2026-09-02. {@code recomputeInPlacePreservingAttendance}
     * assumed every PAID run has {@code payroll_attendance_records} to recompute
     * from; JAN-MAY 2026 runs do not (they predate the FSM attendance pipeline —
     * their {@code payroll_records} were never attendance-driven), so calling it
     * against them deleted those runs' {@code payroll_records} rows and left
     * nothing to regenerate them with, wiping the register for those 5 months.
     * {@code payslips} was NOT touched (the refresh loop iterates recomputed
     * {@code payroll_records}, which were empty, so it never ran) — this method
     * rebuilds {@code payroll_records} field-for-field from the still-intact
     * {@code payslips} row for each employee, applies the new cycle-days LOP
     * divisor (gross and lopDays are already known from the payslip, so this is
     * a real recompute, not a guess), then updates the payslip's LOP/deduction/
     * net figures to match. No attendance is touched or re-synced. No employee
     * notification or email. Not a general API — one-time recovery only.
     */
    @Transactional
    public PayrollComputationResultDTO recoverRecordsFromPayslips(UUID runId, String actorName) {
        PayrollRun run = runRepository.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "PayrollRun not found: " + runId));
        String monthName = run.getMonth();
        int year = run.getYear();
        int monthNumber = java.time.Month.valueOf(monthName.toUpperCase()).getValue();
        String formula = lopCalculator.configuredFormula();
        int divisor = lopCalculator.divisor(formula, monthNumber, year);

        List<Payslip> payslips = payslipRepository.findByMonthAndYear(monthName, year);
        recordRepository.deleteByRunId(runId); // idempotent — already empty from the incident

        List<FailedEmployeeDTO> failures = new ArrayList<>();
        int successCount = 0;
        for (Payslip p : payslips) {
            try {
                BigDecimal gross = Money.nz(p.getGrossSalary());
                BigDecimal lopDaysBd = BigDecimal.valueOf(p.getLopDays() != null ? p.getLopDays() : 0);
                BigDecimal newLop = payrollService.calculateLop(gross, divisor, lopDaysBd);

                BigDecimal pf = Money.nz(p.getPf());
                BigDecimal esi = Money.nz(p.getEsi());
                BigDecimal pt = Money.nz(p.getProfessionalTax());
                BigDecimal tds = Money.nz(p.getTds());
                BigDecimal totalDeductions = Money.add(Money.add(pf, esi), Money.add(pt, newLop));
                totalDeductions = Money.add(totalDeductions, tds);
                BigDecimal netPay = payrollService.calculateNetSalary(gross, totalDeductions);

                PayrollRecord rec = new PayrollRecord();
                rec.setRunId(runId);
                rec.setEmployeeId(p.getEmployeeId());
                rec.setMonth(monthName);
                rec.setYear(year);
                rec.setPayDate(p.getPayDate());
                rec.setCycleDays(p.getTotalCalendarDaysInPeriod());
                rec.setPresentDays(p.getEmployeeWorkingDays() != null ? p.getEmployeeWorkingDays().doubleValue() : null);
                rec.setLopDays(p.getLopDays() != null ? p.getLopDays().doubleValue() : 0.0);
                rec.setBasic(Money.nz(p.getBasicSalary()));
                rec.setHra(Money.nz(p.getHra()));
                rec.setDa(Money.nz(p.getDa()));
                rec.setConveyance(Money.nz(p.getConvenienceAllowance()));
                rec.setMedical(Money.nz(p.getMedicalAllowance()));
                rec.setSpecialAllowance(Money.nz(p.getSpecialAllowance()));
                rec.setPerformanceAllowance(Money.nz(p.getPerformanceAllowance()));
                rec.setArrears(Money.nz(p.getArrears()));
                rec.setBonus(Money.nz(p.getBonus()));
                rec.setGrossEarnings(gross);
                rec.setPf(pf);
                rec.setEsi(esi);
                rec.setEmployerPf(Money.nz(p.getPfEmployer()));
                rec.setEmployerEsi(Money.nz(p.getEsiEmployer()));
                rec.setProfessionalTax(pt);
                rec.setTds(tds);
                rec.setLopAmount(newLop);
                rec.setLopFormulaKey(formula);
                rec.setTotalDeductions(totalDeductions);
                rec.setNetPay(netPay);
                rec.setStatus("Locked");
                rec.setComputationStatus("COMPUTED");
                rec.setComputedAt(LocalDateTime.now());
                recordRepository.save(rec);

                p.setLop(newLop);
                p.setLopCalculationMethod(formula);
                p.setTotalDeductions(totalDeductions);
                p.setNetSalary(netPay);
                payslipRepository.save(p);

                successCount++;
            } catch (Exception ex) {
                failures.add(new FailedEmployeeDTO(p.getEmployeeId(), p.getEmployeeName(), ex.getMessage()));
            }
        }

        BigDecimal totalGross = Money.of(recordRepository.sumGrossEarningsByRunId(runId));
        BigDecimal totalDed   = Money.of(recordRepository.sumTotalDeductionsByRunId(runId));
        BigDecimal totalNet   = Money.of(recordRepository.sumNetPayByRunId(runId));
        run.setTotalEmployees(successCount);
        run.setTotalGrossPay(totalGross);
        run.setTotalDeductions(totalDed);
        run.setTotalNetPay(totalNet);
        runRepository.save(run);

        PayrollAuditLog log = new PayrollAuditLog();
        log.setRunId(runId);
        log.setAction("LOP_DIVISOR_RECOMPUTE_RECOVERY_2026_09_02");
        log.setPerformedBy(actorName != null ? actorName : "system");
        log.setPerformedAt(LocalDateTime.now());
        log.setNotes("Recovery: payroll_records for this run was accidentally emptied by an earlier "
                + "recompute call that assumed attendance existed to rebuild from (it didn't, for this "
                + "pre-FSM run). Rebuilt " + successCount + " record(s) field-for-field from the still-"
                + "intact payslips table, applying the 2026-09-02 cycle-days LOP divisor. " + failures.size()
                + " failed. Payslip LOP/deductions/net updated to match; all other payslip fields and "
                + "status untouched. No attendance touched. No employee notification or email dispatched.");
        payrollAuditLogRepository.save(log);

        PayrollComputationResultDTO result = new PayrollComputationResultDTO();
        result.setRunId(runId);
        result.setTotalProcessed(payslips.size());
        result.setSuccessCount(successCount);
        result.setFailedCount(failures.size());
        result.setTotalGrossEarnings(totalGross);
        result.setTotalDeductions(totalDed);
        result.setTotalNetPay(totalNet);
        result.setLopFormulaKey(formula);
        result.setFailures(failures);
        return result;
    }

    /**
     * ONE-TIME BACKFILL — 2026-09-02. Demo HR and Demo Manager have real
     * {@code Employee} rows but never went through the real HRMS/Excel attendance
     * sync for any run — they have Payslip snapshots (with a real, already-paid
     * LOP days figure) but zero {@code payroll_attendance_records}, so the admin
     * dashboard's attendance widgets (which read only that table) silently
     * exclude them, while the headcount widgets (which read the Employee table)
     * correctly include them. That mismatch is what this backfills.
     *
     * <p>Purely additive — refuses to touch an existing record for this
     * (run, employee) pair. {@code lopDays} is taken as ground truth from the
     * employee's own locked payslip (that's the real, already-paid figure);
     * {@code presentDays} is derived as {@code totalWorkingDays - lopDays} since
     * no real day-level attendance history exists to recover — there was never
     * a separate paid-leave/absence breakdown recorded for these two, so none is
     * fabricated here either. {@code totalWorkingDays} (and, where applicable,
     * totalMonthDays/weekOffDays/publicHolidayDays) must be passed as exactly
     * what every other real employee's record for the same run already has, so
     * the new row doesn't skew the run's per-department totals.
     */
    @Transactional
    public PayrollAttendanceRecord backfillMissingAttendanceRecord(
            UUID runId, String employeeId, String employeeName, String department,
            int totalWorkingDays, int lopDays, Integer totalMonthDays, Integer weekOffDays,
            Integer publicHolidayDays, String actorName) {
        if (attendanceRepo.findByRunIdAndEmployeeId(runId, employeeId).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Attendance record already exists for " + employeeId + " on run " + runId + " — refusing to overwrite.");
        }
        int presentDays = Math.max(0, totalWorkingDays - lopDays);

        PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
        rec.setRunId(runId);
        rec.setEmployeeId(employeeId);
        rec.setEmployeeName(employeeName);
        rec.setDepartment(department);
        rec.setTotalWorkingDays(totalWorkingDays);
        rec.setTotalMonthDays(totalMonthDays);
        rec.setWeekOffDays(weekOffDays);
        rec.setPublicHolidayDays(publicHolidayDays);
        rec.setPresentDays((double) presentDays);
        rec.setAbsentDays(0.0);
        rec.setHalfDays(0);
        rec.setWfhDays(0);
        rec.setLeaveDays(0);
        rec.setLopDays((double) lopDays);
        rec.setSyncSource("EXCEL_UPLOAD");
        rec.setNotes("Backfilled 2026-09-02: this employee had NO attendance record for this run "
                + "(never went through real attendance sync), which hid them from the admin dashboard's "
                + "attendance widgets despite having a real, already-paid payslip. lopDays is the real "
                + "figure from that locked payslip; presentDays = totalWorkingDays - lopDays since no "
                + "day-level history exists to recover (no separate absence/leave breakdown fabricated).");
        rec.setSyncedAt(LocalDateTime.now());
        PayrollAttendanceRecord saved = attendanceRepo.save(rec);

        PayrollAuditLog log = new PayrollAuditLog();
        log.setRunId(runId);
        log.setAction("ATTENDANCE_BACKFILL_2026_09_02");
        log.setPerformedBy(actorName != null ? actorName : "system");
        log.setPerformedAt(LocalDateTime.now());
        log.setNotes("Backfilled missing payroll_attendance_records row for " + employeeId
                + " (" + employeeName + "): totalWorkingDays=" + totalWorkingDays + ", lopDays=" + lopDays
                + " (from locked payslip), presentDays=" + presentDays + ". No payroll_records/payslip data "
                + "changed — this only fixes attendance-dashboard visibility.");
        payrollAuditLogRepository.save(log);

        return saved;
    }

    @Transactional
    public PayrollComputationResultDTO recomputeEmployee(UUID runId, String employeeId, String actorName) {
        PayrollRun run = runService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.COMPUTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Recompute only allowed in COMPUTED state. Current: " + run.getStatus());
        }

        PayrollAttendanceRecord att = attendanceRepo.findByRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attendance record not found for employee: " + employeeId));

        int calDays = (int) ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1;
        String formula = lopCalculator.configuredFormula();

        // Delete old record for this employee
        deleteRecordNow(runId, employeeId);

        List<FailedEmployeeDTO> failures = new ArrayList<>();
        try {
            PayrollRecord rec = computeRecord(run, att, formula, calDays);
            recordRepository.save(rec);
        } catch (Exception ex) {
            failures.add(new FailedEmployeeDTO(employeeId, att.getEmployeeName(), ex.getMessage()));
        }

        // Refresh aggregates
        BigDecimal totalGross = Money.of(recordRepository.sumGrossEarningsByRunId(runId));
        BigDecimal totalDed   = Money.of(recordRepository.sumTotalDeductionsByRunId(runId));
        BigDecimal totalNet   = Money.of(recordRepository.sumNetPayByRunId(runId));
        run.setTotalGrossPay(totalGross);
        run.setTotalDeductions(totalDed);
        run.setTotalNetPay(totalNet);
        runRepository.save(run);

        PayrollComputationResultDTO result = new PayrollComputationResultDTO();
        result.setRunId(runId);
        result.setSuccessCount(failures.isEmpty() ? 1 : 0);
        result.setFailedCount(failures.size());
        result.setTotalGrossEarnings(totalGross);
        result.setTotalDeductions(totalDed);
        result.setTotalNetPay(totalNet);
        result.setLopFormulaKey(formula);
        result.setFailures(failures);
        return result;
    }

    /**
     * Delete the employee's record in the run and flush the DELETE to the database at once. A replacement is inserted
     * moments later in the same transaction, and Hibernate sends INSERTs before DELETEs when it flushes at commit, so
     * without this the new row reached the database first and tripped {@code uq_payroll_records_run_employee} (V73): an
     * adjustment, a recompute or a correction of a single employee failed with HTTP 500 "duplicate key".
     */
    private void deleteRecordNow(UUID runId, String employeeId) {
        recordRepository.findByRunIdAndEmployeeId(runId, employeeId).ifPresent(recordRepository::delete);
        recordRepository.flush();
    }

    /**
     * Rebuild one employee's record in a pay run that is still open, against the data as it is now. Used when something
     * that sets their pay changed after the run was computed - a tax-regime switch (see {@link TaxRegimePayrollSync}).
     * Adjustments already applied are kept: they are re-folded onto the fresh base. Only COMPUTED and MANAGER_REVIEW
     * runs: from APPROVED on the numbers are signed off, and the change applies from the next run.
     *
     * <p>Runs in its own transaction so that it sees what the caller just committed and so that a failure here can
     * never roll that back.
     *
     * @return true when a record was rebuilt
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recomputeOpenRecord(UUID runId, String employeeId, String actorName) {
        PayrollRun run = runService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.COMPUTED && run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            return false;
        }
        PayrollAttendanceRecord att = attendanceRepo.findByRunIdAndEmployeeId(runId, employeeId).orElse(null);
        if (att == null) return false;

        // an entry approved for this cycle since the run was computed (or arrears an increment has just queued) joins the run now
        boolean joined = !compensationQueue.materializeFor(run, employeeId, actorName).isEmpty();
        String cause = joined ? "a payment approved in Compensation joined the run"
                : "their pay was recalculated after a change that applies from this month (a raise, or a tax regime)";
        if (!adjustmentRepository.findByRunIdAndEmployeeId(runId, employeeId).isEmpty()) {
            refoldAdjustments(run, att, employeeId, actorName, cause);
        } else {
            int calDays = (int) ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1;
            String formula = lopCalculator.configuredFormula();
            Figures was = Figures.of(recordRepository.findByRunIdAndEmployeeId(runId, employeeId).orElse(null));
            deleteRecordNow(runId, employeeId);
            PayrollRecord rebuilt = computeRecord(run, att, formula, calDays);
            recordRepository.save(rebuilt);
            // before the run's own totals are touched, as in refoldAdjustments: the approval row is taken first
            employeeRepo.findByEmployeeId(employeeId).ifPresent(emp -> reopenSignOffIfFiguresMoved(run, emp, was, rebuilt, cause, actorName));
            run.setTotalGrossPay(Money.of(recordRepository.sumGrossEarningsByRunId(runId)));
            run.setTotalDeductions(Money.of(recordRepository.sumTotalDeductionsByRunId(runId)));
            run.setTotalNetPay(Money.of(recordRepository.sumNetPayByRunId(runId)));
            runRepository.save(run);
        }
        return true;
    }

    // ── Approved entries waiting for this run (compensation queue) ─────────────
    /**
     * Puts every APPROVED bonus / performance allowance / arrears entry for this run's cycle into the run as an adjustment line
     * (the employees it covers only). Returns who got one, for the caller to re-fold.
     */
    private Set<String> materializeQueued(PayrollRun run, List<PayrollAttendanceRecord> attendance, String actorName) {
        Set<String> inRun = new HashSet<>();
        for (PayrollAttendanceRecord a : attendance) {
            if (a.getEmployeeId() != null) inRun.add(a.getEmployeeId());
        }
        Set<String> affected = compensationQueue.materialize(run, inRun, actorName);
        if (!affected.isEmpty()) {
            auditLogService.log(actorName, "COMPENSATION_QUEUE_APPLIED", "PAYROLL",
                    "Approved bonus / allowance / arrears entries added to " + run.getPeriodLabel() + " for "
                            + affected.size() + " employee(s): " + String.join(", ", affected));
        }
        return affected;
    }

    /**
     * Brings an open run up to date with the compensation queue: entries approved for its cycle since it was computed become
     * lines, and the records of exactly the employees they belong to are rebuilt with them folded in. Only COMPUTED and
     * MANAGER_REVIEW runs: before that the compute picks the queue up itself, from APPROVED on the numbers are signed off.
     *
     * @return how many employees' records changed
     */
    @Transactional
    public int applyQueuedAdjustments(UUID runId, String actorName) {
        PayrollRun run = runService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.COMPUTED && run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            return 0;
        }
        Map<String, PayrollAttendanceRecord> attendance = new HashMap<>();
        for (PayrollAttendanceRecord a : attendanceRepo.findByRunIdAndDeletedFalse(runId)) {
            if (a.getEmployeeId() != null) attendance.putIfAbsent(a.getEmployeeId(), a);
        }
        Set<String> affected = materializeQueued(run, new ArrayList<>(attendance.values()), actorName);
        int rebuilt = 0;
        for (String employeeId : affected) {
            // someone whose computation failed has no record to fold into: the line waits and is folded when they are recomputed
            if (recordRepository.findByRunIdAndEmployeeId(runId, employeeId).isEmpty()) continue;
            refoldAdjustments(run, attendance.get(employeeId), employeeId, actorName, "a payment approved in Compensation joined the run");
            rebuilt++;
        }
        return rebuilt;
    }

    // ── Apply a pay adjustment (bonus / incentive / arrears) + recompute one record ──
    // MANAGER_REVIEW only. Each call rebuilds a CLEAN base via computeRecord and re-applies
    // the SUM of ALL this run+employee's adjustments, so repeated calls never double-count.
    // One-time bonus TDS uses the annual-tax DIFF (tax(gross×12 + totalAdj) − tax(gross×12)),
    // NOT the bonus ×12. PT is left unchanged (fixed slab — a bonus can't move a top-band earner).
    @Transactional
    public PayrollRecord applyAdjustments(UUID runId, String employeeId,
                                          PayrollAdjustment.AdjustmentType type,
                                          BigDecimal amount, String reason, String actorName) {
        // 1. Guards
        PayrollRun run = runService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Adjustments allowed only in MANAGER_REVIEW. Current: " + run.getStatus());
        }
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Adjustment amount must be greater than zero.");
        }

        PayrollAttendanceRecord att = attendanceRepo.findByRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attendance record not found for employee: " + employeeId));

        // 2. Persist the adjustment (audit line + source of truth for the re-sum)
        PayrollAdjustment adj = new PayrollAdjustment();
        adj.setRunId(runId);
        adj.setEmployeeId(employeeId);
        adj.setType(type);
        adj.setAmount(Money.of(amount));
        adj.setReason(reason);
        adj.setCreatedBy(actorName);
        adjustmentRepository.save(adj);

        PayrollRecord saved = refoldAdjustments(run, att, employeeId, actorName,
                phrase(type, amount) + " " + (type == PayrollAdjustment.AdjustmentType.ARREARS ? "were" : "was") + " added");
        auditLogService.log(actorName, "PAYROLL_ADJUSTMENT", "PAYROLL",
                type + " of " + Money.of(amount) + " for " + employeeId
                        + " — new net " + saved.getNetPay());
        return saved;
    }

    /**
     * The run the Admin asks a payment from (CompensationRequestService.proposeInRun): it must be in MANAGER_REVIEW and the
     * employee must be on it, the refusals {@link #applyAdjustments} would give, asked before anything is saved.
     */
    public PayrollRun runForManualPayment(UUID runId, String employeeId) {
        PayrollRun run = runService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Adjustments allowed only in MANAGER_REVIEW. Current: " + run.getStatus());
        }
        attendanceRepo.findByRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attendance record not found for employee: " + employeeId));
        return run;
    }

    /** One employee's record in a run, as it stands now. */
    public PayrollRecord recordOf(UUID runId, String employeeId) {
        return recordRepository.findByRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "No payroll record for " + employeeId + " in this run."));
    }

    /**
     * Remove one adjustment and rebuild the employee's record without it.
     *
     * <p>Adjustments could previously only be ADDED. A manager who mistyped a bonus
     * during review had no way back: the amount was folded into gross, TDS and net, and
     * the only escape was reverting the whole run. Because {@link #refoldAdjustments}
     * always rebuilds from a clean base and re-sums whatever rows survive, deleting the
     * row and re-folding is enough to undo it exactly — no compensating entry needed.
     *
     * <p>Same MANAGER_REVIEW-only guard as adding: once the run is approved the numbers
     * are downstream of sign-off and must not move.
     */
    @Transactional
    public PayrollRecord removeAdjustment(UUID runId, Long adjustmentId, String actorName) {
        PayrollRun run = runService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Adjustments can only be removed in MANAGER_REVIEW. Current: " + run.getStatus());
        }

        PayrollAdjustment adj = adjustmentRepository.findById(adjustmentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Adjustment not found: " + adjustmentId));
        if (!runId.equals(adj.getRunId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Adjustment " + adjustmentId + " does not belong to run " + runId);
        }

        String employeeId = adj.getEmployeeId();
        PayrollAttendanceRecord att = attendanceRepo.findByRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attendance record not found for employee: " + employeeId));

        adjustmentRepository.delete(adj);
        // a line that came from an approved request takes the request with it, or the next recompute would pay it again
        Optional<CompensationRequest> origin = compensationQueue.onLineRemoved(adj, actorName);

        PayrollRecord saved = refoldAdjustments(run, att, employeeId, actorName,
                phrase(adj.getType(), adj.getAmount()) + " " + (adj.getType() == PayrollAdjustment.AdjustmentType.ARREARS ? "were" : "was")
                        + " removed");
        auditLogService.log(actorName, "ADJUSTMENT_REMOVED", "PAYROLL",
                "Removed " + adj.getType() + " of " + Money.of(adj.getAmount()) + " for " + employeeId
                        + " (was: " + adj.getReason() + ")"
                        + origin.map(r -> "; request #" + r.getId() + " withdrawn with it").orElse("")
                        + " — new net " + saved.getNetPay());
        return saved;
    }

    /**
     * Rebuild one employee's record from a clean base and re-fold every adjustment that
     * currently exists for them. Shared by add and remove so the two can never drift:
     * the record is always a pure function of the surviving adjustment rows, which is
     * also why repeated calls cannot double-count.
     */
    private PayrollRecord refoldAdjustments(PayrollRun run, PayrollAttendanceRecord att,
                                            String employeeId, String actorName, String cause) {
        UUID runId = run.getId();

        // 3. Sum ALL adjustments for (run, employee) by type
        AdjustmentTotals totals = AdjustmentTotals.of(adjustmentRepository.findByRunIdAndEmployeeId(runId, employeeId));

        // 4. CLEAN base — rebuild from scratch so repeated calls don't double-count
        int calDays = (int) ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1;
        String formula = lopCalculator.configuredFormula();
        Figures was = Figures.of(recordRepository.findByRunIdAndEmployeeId(runId, employeeId).orElse(null));
        deleteRecordNow(runId, employeeId);
        PayrollRecord rec = computeRecord(run, att, formula, calDays);

        // 5-7. Fold the summed adjustments onto the fresh base (one-time-TDS diff, new
        //      gross/deductions/net, bonus/incentive/arrears + status="Modified").
        Employee emp = employeeRepo.findByEmployeeId(employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Employee not found: " + employeeId));
        foldAdjustmentsOntoBase(run, emp, rec, totals.bonus(), totals.incentive(), totals.arrears());
        rec.setModifiedBy(actorName);
        rec.setModifiedAt(LocalDateTime.now());
        PayrollRecord saved = recordRepository.save(rec);

        // Before the run's own totals are touched: this takes the department's approval row, and a manager approving that
        // department takes the approval row and then the run row, so both must reach for them in that order.
        reopenSignOffIfFiguresMoved(run, emp, was, rec, cause, actorName);

        // 8. Refresh run aggregates (same pattern as recomputeEmployee)
        BigDecimal totalGross = Money.of(recordRepository.sumGrossEarningsByRunId(runId));
        BigDecimal totalDed   = Money.of(recordRepository.sumTotalDeductionsByRunId(runId));
        BigDecimal totalNet   = Money.of(recordRepository.sumNetPayByRunId(runId));
        run.setTotalGrossPay(totalGross);
        run.setTotalDeductions(totalDed);
        run.setTotalNetPay(totalNet);
        runRepository.save(run);

        return saved;
    }

    /** The three figures a manager signs off on one person, kept to notice that a rebuild moved them. */
    private record Figures(BigDecimal gross, BigDecimal deductions, BigDecimal net) {
        /** Null when there was no record. */
        static Figures of(PayrollRecord r) {
            return r == null ? null : new Figures(Money.nz(r.getGrossEarnings()), Money.nz(r.getTotalDeductions()), Money.nz(r.getNetPay()));
        }

        boolean sameAs(Figures other) {
            return other != null && gross.compareTo(other.gross) == 0 && deductions.compareTo(other.deductions) == 0
                    && net.compareTo(other.net) == 0;
        }
    }

    /**
     * A record in a run in review was rebuilt. If its figures moved and the person's Reporting Manager had already signed it off,
     * that sign-off was for numbers that no longer exist: their approval goes back to PENDING ({@link
     * PayrollApprovalService#reopenIfSignedOff}). A rebuild that changed nothing (a raise for a later month) leaves the sign-off alone.
     */
    private void reopenSignOffIfFiguresMoved(PayrollRun run, Employee emp, Figures was, PayrollRecord now, String cause, String actorName) {
        Figures is = Figures.of(now);
        if (is == null || is.sameAs(was)) return;
        approvalService.reopenIfSignedOff(run.getId(), emp.getEmployeeId(),
                new PayrollApprovalService.FigureChange(emp.getEmployeeId(), emp.getName(), was == null ? null : was.net(), is.net(), cause),
                actorName);
    }

    /** "a bonus of ₹5,000", "a performance allowance of ₹2,000", "arrears of ₹3,000": an adjustment in a sentence. */
    private static String phrase(PayrollAdjustment.AdjustmentType type, BigDecimal amount) {
        String of = " of ₹" + Money.inr(amount);
        return switch (type) {
            case BONUS -> "a bonus" + of;
            case INCENTIVE -> "a performance allowance" + of;
            case ARREARS -> "arrears" + of;
        };
    }

    // ── Shared: fold summed adjustments onto a freshly-computed base record ────
    // Literal extraction of applyAdjustments steps 4-7 (minus the base rebuild). Mutates
    // and RETURNS `base` WITHOUT saving. One-time taxable TDS = tax(annualGross + totalAdj)
    // − tax(annualGross), floored at 0 (adjustment added to annual income ONCE, not ×12);
    // PT is left unchanged (fixed slab). Reused by applyAdjustments and the correction engine.
    private PayrollRecord foldAdjustmentsOntoBase(PayrollRun run, Employee emp, PayrollRecord base,
                                                  BigDecimal totalBonus, BigDecimal totalIncentive,
                                                  BigDecimal totalArrears) {
        BigDecimal totalAdj = Money.add(Money.add(totalBonus, totalIncentive), totalArrears);

        int monthNumber = java.time.Month.valueOf(run.getMonth().toUpperCase()).getValue();
        String regime = emp.getTaxRegime() != null ? emp.getTaxRegime() : "NEW_REGIME";
        String fy = financialYearOf(monthNumber, run.getYear());
        TaxDeclaration decl = taxDeclarationRepository
                .findByEmployeeIdAndFinancialYear(emp.getEmployeeId(), fy).orElse(null);

        double annualGross = Money.dbl(base.getGrossEarnings()) * 12;
        double annualBasic = Money.dbl(base.getBasic()) * 12;
        double annualHRA   = Money.dbl(base.getHra()) * 12;
        com.ofps.dto.TaxCalculationResult baseTax =
                taxCalculationService.calculate(annualGross, regime, decl, annualBasic, annualHRA);
        com.ofps.dto.TaxCalculationResult withAdjTax = taxCalculationService.calculate(
                annualGross + Money.dbl(totalAdj), regime, decl, annualBasic, annualHRA);
        BigDecimal adjTds = Money.sub(Money.nz(withAdjTax.getAnnualTax()), Money.nz(baseTax.getAnnualTax()));
        if (adjTds.signum() < 0) adjTds = Money.zero();
        BigDecimal newTds = Money.add(Money.nz(base.getTds()), adjTds);

        BigDecimal newGross = Money.add(base.getGrossEarnings(), totalAdj);
        BigDecimal newTotalDed = Money.add(Money.sub(base.getTotalDeductions(), Money.nz(base.getTds())), newTds);
        BigDecimal newNet = payrollService.calculateNetSalary(newGross, newTotalDed);

        base.setBonus(totalBonus);
        base.setPerformanceAllowance(totalIncentive);
        base.setArrears(totalArrears);
        base.setGrossEarnings(newGross);
        base.setTds(newTds);
        base.setTotalDeductions(newTotalDed);
        base.setNetPay(newNet);
        base.setStatus("Modified");
        return base;
    }

    /** One employee's adjustment rows in a run, summed by type: the three figures {@link #foldAdjustmentsOntoBase} takes. */
    private record AdjustmentTotals(BigDecimal bonus, BigDecimal incentive, BigDecimal arrears) {
        static AdjustmentTotals of(List<PayrollAdjustment> rows) {
            BigDecimal bonus = Money.zero(), incentive = Money.zero(), arrears = Money.zero();
            for (PayrollAdjustment a : rows) {
                switch (a.getType()) {
                    case BONUS     -> bonus     = Money.add(bonus, a.getAmount());
                    case INCENTIVE -> incentive = Money.add(incentive, a.getAmount());
                    case ARREARS   -> arrears   = Money.add(arrears, a.getAmount());
                }
            }
            return new AdjustmentTotals(bonus, incentive, arrears);
        }
    }

    /** Every adjustment the run holds, grouped by employee: one query for a whole-run rebuild instead of one per employee. */
    private Map<String, List<PayrollAdjustment>> heldAdjustmentsByEmployee(UUID runId) {
        return adjustmentRepository.findByRunId(runId).stream()
                .collect(java.util.stream.Collectors.groupingBy(PayrollAdjustment::getEmployeeId));
    }

    /**
     * {@link #computeRecord} with whatever adjustments the run already holds for the employee folded back in. Every whole-run
     * rebuild goes through here (computeAll, its self-verification retry, the in-place recompute of a PAID run): a rebuild
     * that skipped the adjustment rows left them listed as applied, with an Undo button, while the record, the payslip and the
     * bank file no longer carried them. The single-employee paths ({@link #refoldAdjustments}, {@link #correctAndRecompute})
     * already re-fold; this is the same fold for the bulk path, so there is still one implementation of it.
     */
    private PayrollRecord computeRecordKeepingAdjustments(PayrollRun run, PayrollAttendanceRecord att, String formula, int calDays,
                                                          Map<String, List<PayrollAdjustment>> held) {
        PayrollRecord rec = computeRecord(run, att, formula, calDays);
        List<PayrollAdjustment> rows = held.get(att.getEmployeeId());
        if (rows == null || rows.isEmpty()) return rec;
        Employee emp = employeeRepo.findByEmployeeId(att.getEmployeeId())
                .orElseThrow(() -> new RuntimeException("Employee not found: " + att.getEmployeeId()));
        AdjustmentTotals totals = AdjustmentTotals.of(rows);
        return foldAdjustmentsOntoBase(run, emp, rec, totals.bonus(), totals.incentive(), totals.arrears());
    }

    /** Apr–Mar financial year label (e.g. "2025-26") for the given pay month/year. */
    private String financialYearOf(int monthNumber, int year) {
        return (monthNumber >= 4)
                ? year + "-" + String.valueOf(year + 1).substring(2)
                : (year - 1) + "-" + String.valueOf(year).substring(2);
    }

    // ── Targeted correction + recompute for an employee whose pay was rejected ──
    // MANAGER_REVIEW only, and ONLY for an employee whose Reporting Manager's approval
    // is REJECTED. Fixes the LOP and/or applies a one-run monthly CTC override, then
    // rebuilds the record from a clean base (re-folding existing adjustments + the
    // override). Does NOT reset the department — HR resets it explicitly via
    // markDepartmentCorrected once satisfied with the fix.
    @Transactional
    public PayrollRecord correctAndRecompute(UUID runId, String employeeId,
                                             Double correctedLopDays, BigDecimal ctcOverrideMonthly,
                                             String source, String actorName) {
        // 1. Guard: MANAGER_REVIEW only.
        PayrollRun run = runService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Corrections allowed only in MANAGER_REVIEW. Current: " + run.getStatus());
        }

        // 2. Look up attendance + employee; resolve department.
        PayrollAttendanceRecord att = attendanceRepo.findByRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attendance record not found for employee: " + employeeId));
        Employee emp = employeeRepo.findByEmployeeId(employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Employee not found: " + employeeId));
        String department = (emp.getDepartment() != null && !emp.getDepartment().isBlank())
                ? emp.getDepartment().trim() : "General";

        // 3. Guard: corrections apply ONLY to pay the person's Reporting Manager rejected.
        String teamKey = approvalService.teamKeyOf(emp);
        PayrollApproval approval = approvalRepository.findByRunIdAndDepartmentName(runId, teamKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "No approval for " + approvalService.teamLabel(teamKey) + " in this run — cannot correct."));
        if (approval.getStatus() != PayrollApproval.ApprovalStatus.REJECTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    approvalService.teamLabel(teamKey) + " is " + approval.getStatus()
                    + ", not REJECTED — corrections apply only to pay a Reporting Manager rejected.");
        }

        // 4. Require at least one actual correction. A non-positive override is an
        //    explicit 400, not a silent ignore — otherwise a mistyped "-45000" beside a
        //    LOP correction would be accepted-and-dropped without the caller knowing.
        if (ctcOverrideMonthly != null && ctcOverrideMonthly.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "ctcOverrideMonthly must be a positive amount.");
        }
        boolean hasLop = correctedLopDays != null;
        boolean hasOverride = ctcOverrideMonthly != null;
        if (!hasLop && !hasOverride) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Provide at least one of correctedLopDays or a positive ctcOverrideMonthly.");
        }

        // 5. LOP correction → validate + write onto the attendance record.
        if (hasLop) {
            if (correctedLopDays < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "LOP days cannot be negative.");
            }
            double present = att.getPresentDays() != null ? att.getPresentDays() : 0;
            int working = att.getTotalWorkingDays() != null ? att.getTotalWorkingDays() : 26;
            if ((present + correctedLopDays) > working) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "presentDays(" + present + ") + correctedLopDays(" + correctedLopDays + ") = "
                        + (present + correctedLopDays) + " exceeds workingDays(" + working + ")");
            }
            att.setLopDays(correctedLopDays);
            att.setEdited(true);
            att.setEditedBy(actorName);
            att.setEditedAt(LocalDateTime.now());
            attendanceRepo.save(att);
        }

        // 6. Effective override: the supplied value wins; otherwise keep whatever is
        //    already persisted on the record (so a LOP-only correction preserves it).
        PayrollRecord existing = recordRepository.findByRunIdAndEmployeeId(runId, employeeId).orElse(null);
        BigDecimal effectiveOverride = hasOverride
                ? ctcOverrideMonthly
                : (existing != null ? existing.getCtcOverrideMonthly() : null);

        // 7. Sum existing adjustments by type so the rebuild re-folds them.
        AdjustmentTotals totals = AdjustmentTotals.of(adjustmentRepository.findByRunIdAndEmployeeId(runId, employeeId));

        // 8. Delete + rebuild clean base (with override) + re-fold adjustments.
        if (existing != null) { recordRepository.delete(existing); recordRepository.flush(); }
        int calDays = (int) ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1;
        String formula = lopCalculator.configuredFormula();
        PayrollRecord base = computeRecord(run, att, formula, calDays, effectiveOverride);
        foldAdjustmentsOntoBase(run, emp, base, totals.bonus(), totals.incentive(), totals.arrears());
        base.setCtcOverrideMonthly(effectiveOverride);
        base.setModifiedBy(actorName);
        base.setModifiedAt(LocalDateTime.now());
        PayrollRecord saved = recordRepository.save(base);

        // 9. Audit + run-aggregate refresh.
        auditLogService.log(actorName, "PAYROLL_CORRECTION", "PAYROLL",
                "Correction (" + source + ") for " + employeeId + " in dept '" + department + "'"
                        + (hasLop ? " — LOP→" + correctedLopDays : "")
                        + (effectiveOverride != null ? " — CTC override(monthly) " + effectiveOverride : "")
                        + " — new net " + saved.getNetPay());

        BigDecimal totalGross = Money.of(recordRepository.sumGrossEarningsByRunId(runId));
        BigDecimal totalDed   = Money.of(recordRepository.sumTotalDeductionsByRunId(runId));
        BigDecimal totalNet   = Money.of(recordRepository.sumNetPayByRunId(runId));
        run.setTotalGrossPay(totalGross);
        run.setTotalDeductions(totalDed);
        run.setTotalNetPay(totalNet);
        runRepository.save(run);

        return saved;
    }

    // ── Explicit "department fixed" reset — NOT called automatically by a correction.
    // HR/Admin invokes this after verifying the fix; it clears the REJECTED flag back
    // to PENDING so the manager can re-approve (delegates to the approval service).
    @Transactional
    public ApprovalStatusDTO markDepartmentCorrected(UUID runId, String departmentName,
                                                     String actorName, String actorRole, String note) {
        return approvalService.resetDepartmentToPending(runId, departmentName, actorName, actorRole, note);
    }

    public ComputationSummaryDTO getComputationSummary(UUID runId) {
        PayrollRun run = runService.getActiveRun(runId);
        List<PayrollRecord> records = recordRepository.findByRunId(runId);

        long computed = records.stream()
                .filter(r -> "COMPUTED".equals(r.getComputationStatus())).count();
        long failed = records.stream()
                .filter(r -> "FAILED".equals(r.getComputationStatus())).count();

        ComputationSummaryDTO dto = new ComputationSummaryDTO();
        dto.setRunId(runId);
        dto.setRunStatus(run.getStatus().name());
        dto.setTotalRecords(records.size());
        dto.setComputedCount(computed);
        dto.setFailedCount(failed);
        dto.setTotalGrossEarnings(sum(records, PayrollRecord::getGrossEarnings));
        dto.setTotalDeductions(sum(records, PayrollRecord::getTotalDeductions));
        dto.setTotalNetPay(sum(records, PayrollRecord::getNetPay));
        BigDecimal totalPayable = Money.zero();
        for (PayrollRecord r : records) {
            totalPayable = Money.add(totalPayable, Money.nz(r.getNetPay()));
        }
        dto.setTotalPayable(totalPayable);
        dto.setTotalEmployerPf(sum(records, PayrollRecord::getEmployerPf));
        dto.setTotalEmployerEsi(sum(records, PayrollRecord::getEmployerEsi));
        if (run.getMonth() != null && run.getYear() != null) {
            java.util.Set<String> inRun = records.stream().map(PayrollRecord::getEmployeeId).filter(Objects::nonNull)
                    .map(id -> id.trim().toUpperCase()).collect(java.util.stream.Collectors.toSet());
            dto.setPayslipsGenerated(payslipRepository.findByMonthIgnoreCaseAndYear(run.getMonth(), run.getYear()).stream()
                    .map(com.ofps.model.Payslip::getEmployeeId).filter(Objects::nonNull)
                    .map(id -> id.trim().toUpperCase()).filter(inRun::contains).distinct().count());
        }
        dto.setLopFormulaKey(records.stream().map(PayrollRecord::getLopFormulaKey)
                .filter(Objects::nonNull).findFirst().orElse("CALENDAR_DAYS"));
        return dto;
    }

    public List<PreRunAnomalyDTO> getPreRunAnomalies(UUID runId) {
        PayrollRun run = runService.getActiveRun(runId);
        List<PayrollAttendanceRecord> attendanceRecords =
                attendanceRepo.findByRunIdAndDeletedFalse(runId);

        List<PreRunAnomalyDTO> anomalies = new ArrayList<>();
        for (PayrollAttendanceRecord att : attendanceRecords) {
            Optional<Employee> empOpt = employeeRepo.findByEmployeeId(att.getEmployeeId());
            if (empOpt.isEmpty()) {
                anomalies.add(new PreRunAnomalyDTO(att.getEmployeeId(), att.getEmployeeName(),
                        "MISSING_EMPLOYEE", "Employee record not found in system"));
                continue;
            }
            Employee emp = empOpt.get();
            if (emp.getSalary() == null || emp.getSalary().signum() <= 0) {
                anomalies.add(new PreRunAnomalyDTO(att.getEmployeeId(), att.getEmployeeName(),
                        "MISSING_SALARY", "Employee has no salary configured"));
            }
            if (att.isAnomaly()) {
                anomalies.add(new PreRunAnomalyDTO(att.getEmployeeId(), att.getEmployeeName(),
                        "ATTENDANCE_ANOMALY", att.getAnomalyReason()));
            }
        }
        return anomalies;
    }

    /**
     * TRUE run verification — no drifted formula assumptions. Two layers:
     * <ol>
     *   <li><b>Accounting identities</b> (hold for EVERY record, incl. manager-
     *       adjusted): earnings components sum to gross; deduction components sum
     *       to total deductions; net = gross − deductions (clamped at 0).</li>
     *   <li><b>Engine parity</b> (unadjusted records): recompute the record from
     *       scratch through the live engine and compare gross/PF/PT/TDS/LOP/net —
     *       an idempotency proof, not a parallel formula that can drift.</li>
     * </ol>
     * (The previous check compared Basic/HRA against gross-percentage guesses
     * that no longer matched the CTC cascade — a fake check that could both
     * false-alarm and miss real defects.)
     */
    public MathVerificationResultDTO getMathVerification(UUID runId) {
        PayrollRun run = runService.getActiveRun(runId);
        String formula = lopCalculator.configuredFormula();
        int calDays = (int) ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1;

        List<PayrollRecord> records = recordRepository.findByRunId(runId);
        List<MathVerificationResultDTO.MathMismatchDTO> mismatches = new ArrayList<>();
        Set<String> mismatchedEmployees = new java.util.HashSet<>();

        for (PayrollRecord rec : records) {
            if (!"COMPUTED".equals(rec.getComputationStatus())) continue;
            boolean rowPassed = true;

            // 1. Earnings identity: Σ components (incl. adjustments) == gross
            double compSum = Money.dbl(Money.nz(rec.getBasic())) + Money.dbl(Money.nz(rec.getHra()))
                    + Money.dbl(Money.nz(rec.getDa())) + Money.dbl(Money.nz(rec.getConveyance()))
                    + Money.dbl(Money.nz(rec.getMedical())) + Money.dbl(Money.nz(rec.getSpecialAllowance()))
                    + Money.dbl(Money.nz(rec.getPerformanceAllowance())) + Money.dbl(Money.nz(rec.getArrears()))
                    + Money.dbl(Money.nz(rec.getBonus()));
            rowPassed &= !addMismatch(mismatches, rec, "earnings-sum", rec.getGrossEarnings(), compSum);

            // 2. Deduction identity: PF + ESI + PT + TDS + LOP == total deductions
            double dedSum = Money.dbl(Money.nz(rec.getPf())) + Money.dbl(Money.nz(rec.getEsi()))
                    + Money.dbl(Money.nz(rec.getProfessionalTax())) + Money.dbl(Money.nz(rec.getTds()))
                    + Money.dbl(Money.nz(rec.getLopAmount()));
            rowPassed &= !addMismatch(mismatches, rec, "deductions-sum", rec.getTotalDeductions(), dedSum);

            // 3. Net identity
            double expNet = Math.max(0,
                    Money.dbl(Money.nz(rec.getGrossEarnings())) - Money.dbl(Money.nz(rec.getTotalDeductions())));
            rowPassed &= !addMismatch(mismatches, rec, "net", rec.getNetPay(), expNet);

            // 4. Engine parity — recompute unadjusted records through the live engine
            if (!"Modified".equals(rec.getStatus())) {
                PayrollAttendanceRecord att = attendanceRepo
                        .findByRunIdAndEmployeeId(runId, rec.getEmployeeId()).orElse(null);
                if (att != null) {
                    try {
                        PayrollRecord fresh = computeRecord(run, att, formula, calDays,
                                rec.getCtcOverrideMonthly());
                        rowPassed &= !addMismatch(mismatches, rec, "gross-vs-engine",
                                rec.getGrossEarnings(), Money.dbl(fresh.getGrossEarnings()));
                        rowPassed &= !addMismatch(mismatches, rec, "pf-vs-engine",
                                rec.getPf(), Money.dbl(fresh.getPf()));
                        rowPassed &= !addMismatch(mismatches, rec, "pt-vs-engine",
                                rec.getProfessionalTax(), Money.dbl(fresh.getProfessionalTax()));
                        rowPassed &= !addMismatch(mismatches, rec, "tds-vs-engine",
                                rec.getTds(), Money.dbl(fresh.getTds()));
                        rowPassed &= !addMismatch(mismatches, rec, "lop-vs-engine",
                                rec.getLopAmount(), Money.dbl(fresh.getLopAmount()));
                        rowPassed &= !addMismatch(mismatches, rec, "net-vs-engine",
                                rec.getNetPay(), Money.dbl(fresh.getNetPay()));
                    } catch (Exception e) {
                        MathVerificationResultDTO.MathMismatchDTO m =
                                new MathVerificationResultDTO.MathMismatchDTO();
                        m.setEmployeeId(rec.getEmployeeId());
                        m.setEmployeeName(rec.getEmployeeId());
                        m.setField("engine-recompute-failed: " + e.getMessage());
                        mismatches.add(m);
                        rowPassed = false;
                    }
                }
            }
            if (!rowPassed) mismatchedEmployees.add(rec.getEmployeeId());
        }

        int computed = (int) records.stream().filter(r -> "COMPUTED".equals(r.getComputationStatus())).count();
        MathVerificationResultDTO dto = new MathVerificationResultDTO();
        dto.setRunId(runId);
        dto.setTotalChecked(computed);
        dto.setMismatchCount(mismatchedEmployees.size());
        dto.setPassCount(computed - mismatchedEmployees.size());
        dto.setAllPassed(mismatchedEmployees.isEmpty());
        dto.setMismatches(mismatches);
        return dto;
    }

    public List<PayrollRegisterRowDTO> getPayrollRegister(UUID runId) {
        // findByRunId carries no ORDER BY, so rows came back in whatever order the DB
        // happened to store them (sync/compute insertion order) — different every time
        // a run is (re)synced, so the register's row order drifted from month to month
        // even for the same roster. Sorted here, at read time, so every existing run
        // is fixed immediately with no data migration, and it can never drift again.
        List<PayrollRecord> records = recordRepository.findByRunId(runId).stream()
                .sorted(Comparator.comparing(
                        (PayrollRecord r) -> r.getEmployeeId() != null ? r.getEmployeeId() : ""))
                .toList();
        Map<String, Employee> empCache = employeeRepo.findAll().stream()
                .filter(e -> e.getEmployeeId() != null)
                .collect(java.util.stream.Collectors.toMap(
                        Employee::getEmployeeId, e -> e, (e1, e2) -> e1));

        PayrollRun run = runRepository.findById(runId).orElse(null);

        // Previous-run net pay per employee, so the manager can compare month-on-month.
        Map<String, BigDecimal> prevNetByEmployee = previousRunNetByEmployee(runId);

        List<PayrollRegisterRowDTO> rows = new ArrayList<>();
        for (PayrollRecord rec : records) {
            Employee emp = empCache.get(rec.getEmployeeId());
            if (emp == null) {
                emp = employeeRepo.findByEmployeeId(rec.getEmployeeId()).orElse(null);
            }

            PayrollRegisterRowDTO row = new PayrollRegisterRowDTO();
            row.setId(rec.getId());
            row.setEmployeeId(rec.getEmployeeId());
            row.setEmployeeName(emp != null ? emp.getName() : rec.getEmployeeId());
            row.setDepartment(emp != null ? emp.getDepartment() : "—");
            // Same meaning as the payslip's gross: earnings for the days paid, before deductions. LOP is one of those
            // deductions and was never taken out of grossEarnings, so it must not be added back.
            row.setGrossSalary(Money.nz(rec.getGrossEarnings()));
            row.setMonthlyGross(rec.getFullMonthGross());
            row.setCycleDays(registerCycleDays(rec, run));
            row.setPaidDays(registerPaidDays(rec, run, emp));
            row.setDa(Money.nz(rec.getDa()));
            row.setLopDays(rec.getLopDays() != null ? rec.getLopDays() : 0.0);
            row.setLopAmount(Money.nz(rec.getLopAmount()));
            row.setNetGrossAfterLop(Money.nz(rec.getNetGrossAfterLop()));
            row.setBasic(Money.nz(rec.getBasic()));
            row.setHra(Money.nz(rec.getHra()));
            row.setConveyance(Money.nz(rec.getConveyance()));
            row.setMedical(Money.nz(rec.getMedical()));
            row.setSpecialAllowance(Money.nz(rec.getSpecialAllowance()));
            row.setPerformanceAllowance(Money.nz(rec.getPerformanceAllowance()));
            row.setArrears(Money.nz(rec.getArrears()));
            row.setBonus(Money.nz(rec.getBonus()));
            row.setGrossEarnings(Money.nz(rec.getGrossEarnings()));
            row.setPf(Money.nz(rec.getPf()));
            row.setProfessionalTax(Money.nz(rec.getProfessionalTax()));
            row.setEsi(Money.nz(rec.getEsi()));
            row.setTds(Money.nz(rec.getTds()));
            row.setTotalDeductions(Money.nz(rec.getTotalDeductions()));
            row.setNetPay(Money.nz(rec.getNetPay()));
            row.setEmployerPf(Money.nz(rec.getEmployerPf()));
            row.setEmployerEsi(Money.nz(rec.getEmployerEsi()));
            BigDecimal prevNet = prevNetByEmployee.get(rec.getEmployeeId());
            if (prevNet != null) {
                row.setPreviousNetPay(prevNet);
                row.setNetPayDelta(Money.sub(Money.nz(rec.getNetPay()), prevNet));
            }
            row.setComputationStatus(rec.getComputationStatus());
            row.setFailureReason(rec.getFailureReason());
            rows.add(row);
        }
        markRevisedSalaries(runId, rows);
        markLeaveCountedAsLop(runId, rows);
        return rows;
    }

    /** Carries the "no paid leave" note from attendance to the row, so whoever approves the pay sees why it is LOP. */
    private void markLeaveCountedAsLop(UUID runId, List<PayrollRegisterRowDTO> rows) {
        if (attendanceRepo == null) return;
        Map<String, String> notes = new java.util.HashMap<>();
        for (PayrollAttendanceRecord att : attendanceRepo.findByRunIdAndDeletedFalse(runId)) {
            if (att.getNotes() != null && att.getNotes().startsWith(com.ofps.common.PaidLeaveRule.NOTE_PREFIX)) {
                notes.put(att.getEmployeeId(), att.getNotes());
            }
        }
        rows.forEach(row -> row.setLeaveNote(notes.get(row.getEmployeeId())));
    }

    /** Flags the rows whose month is the first one calculated on a revised salary, for Admin to see at a glance. */
    private void markRevisedSalaries(UUID runId, List<PayrollRegisterRowDTO> rows) {
        if (salaryRevisedMarker == null || rows.isEmpty()) return;
        PayrollRun run = runRepository.findById(runId).orElse(null);
        Map<String, SalaryRevisedMarker.Revised> revised = salaryRevisedMarker.forRun(run,
                rows.stream().map(PayrollRegisterRowDTO::getEmployeeId).filter(java.util.Objects::nonNull).toList());
        rows.forEach(row -> row.setSalaryRevised(revised.get(row.getEmployeeId())));
    }

    /**
     * Computed payroll totals grouped by department for one run — headcount, gross,
     * deductions, net pay and LOP days. Built from {@link #getPayrollRegister(UUID)}
     * (the one source of computed per-employee numbers) rather than re-deriving the
     * math, so this can never drift from what the register/approval screens show.
     */
    public List<DepartmentPayrollSummaryDTO> getDepartmentSummary(UUID runId) {
        return getDepartmentSummary(runId, null);
    }

    /** Same summary limited to the given employees (a manager's direct reports); {@code null} means everyone. */
    public List<DepartmentPayrollSummaryDTO> getDepartmentSummary(UUID runId, java.util.Set<String> onlyEmployeeIds) {
        List<PayrollRegisterRowDTO> rows = getPayrollRegister(runId);
        if (onlyEmployeeIds != null) {
            rows = rows.stream().filter(r -> onlyEmployeeIds.contains(r.getEmployeeId())).collect(java.util.stream.Collectors.toList());
        }
        Map<String, DepartmentPayrollSummaryDTO> byDept = new TreeMap<>();

        for (PayrollRegisterRowDTO row : rows) {
            String dept = row.getDepartment() != null ? row.getDepartment() : "Unassigned";
            DepartmentPayrollSummaryDTO summary = byDept.computeIfAbsent(dept, d -> {
                DepartmentPayrollSummaryDTO s = new DepartmentPayrollSummaryDTO();
                s.setDepartment(d);
                s.setTotalGross(Money.zero());
                s.setTotalDeductions(Money.zero());
                s.setTotalNet(Money.zero());
                s.setTotalLopAmount(Money.zero());
                return s;
            });
            summary.setEmployeeCount(summary.getEmployeeCount() + 1);
            summary.setTotalGross(Money.add(summary.getTotalGross(), row.getGrossEarnings()));
            summary.setTotalDeductions(Money.add(summary.getTotalDeductions(), row.getTotalDeductions()));
            summary.setTotalNet(Money.add(summary.getTotalNet(), row.getNetPay()));
            summary.setTotalLopAmount(Money.add(summary.getTotalLopAmount(), row.getLopAmount()));
            summary.setTotalLopDays(summary.getTotalLopDays() + row.getLopDays());
        }

        return new ArrayList<>(byDept.values());
    }

    /** Net pay per employee from the payroll run immediately preceding {@code runId}
     *  (by cycle start). Empty when this is the first run. Used for the manager's
     *  month-on-month comparison in the approval register. */
    private static Integer registerCycleDays(PayrollRecord rec, PayrollRun run) {
        if (rec.getCycleDays() != null && rec.getCycleDays() > 0) return rec.getCycleDays();
        if (run == null || run.getCycleStart() == null || run.getCycleEnd() == null) return null;
        return com.ofps.common.EmploymentWindow.cycleDays(run.getCycleStart(), run.getCycleEnd());
    }

    /** As the payslip prints it (common/PayslipDays): the days employed in the cycle, less LOP days. */
    private static Double registerPaidDays(PayrollRecord rec, PayrollRun run, Employee emp) {
        Integer days = registerCycleDays(rec, run);
        if (days == null) return null;
        if (emp != null && run != null && run.getCycleStart() != null && run.getCycleEnd() != null) {
            days = Math.min(days, com.ofps.common.EmploymentWindow.employedDays(emp, run.getCycleStart(), run.getCycleEnd()));
        }
        double lop = rec.getLopDays() != null ? rec.getLopDays() : 0.0;
        return Math.max(0.0, days - lop);
    }

    private Map<String, BigDecimal> previousRunNetByEmployee(UUID runId) {
        try {
            PayrollRun current = runService.getActiveRun(runId);
            if (current == null || current.getCycleStart() == null) return Map.of();
            PayrollRun previous = runRepository.findAll().stream()
                    .filter(r -> r.getCycleStart() != null
                            && r.getCycleStart().isBefore(current.getCycleStart())
                            && !r.getId().equals(runId))
                    .max(java.util.Comparator.comparing(PayrollRun::getCycleStart))
                    .orElse(null);
            if (previous == null) return Map.of();
            Map<String, BigDecimal> out = new HashMap<>();
            for (PayrollRecord r : recordRepository.findByRunId(previous.getId())) {
                out.put(r.getEmployeeId(), Money.nz(r.getNetPay()));
            }
            return out;
        } catch (Exception e) {
            return Map.of();   // comparison is informational — never block the register
        }
    }

    /**
     * HR/Admin confirm the computed register: COMPUTED → MANAGER_REVIEW.
     * Creates the department-level payroll_approvals rows (V20) so managers can
     * approve their departments' computed numbers.
     */
    @Transactional
    public PayrollRun confirmCalculations(UUID runId, String actorName, String actorRole) {
        PayrollRun run = runService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.COMPUTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Confirm requires COMPUTED status. Current: " + run.getStatus());
        }
        // anything approved for this cycle after the compute (or while it ran) is in the register before managers review it
        applyQueuedAdjustments(runId, actorName);
        MathVerificationResultDTO verification = getMathVerification(runId);
        if (!verification.isAllPassed()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Math verification failed: " + verification.getMismatchCount()
                            + " mismatch(es). Recompute before confirming.");
        }
        approvalService.submitForApproval(runId, actorName, actorRole);
        return runService.getActiveRun(runId);
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    // Package-private so the engine-parity test can drive the wizard "Run" path
    // directly. ALL math is delegated to PayrollService.computeCore — there is no
    // separate calculation here. The LOP divisor and the ESI policy flag are both
    // resolved inside the engine (REDESIGN.md §3.2–3.3), identical to the
    // AdminPayrollRun path.
    PayrollRecord computeRecord(PayrollRun run, PayrollAttendanceRecord att,
                                String formula, int calDays) {
        return computeRecord(run, att, formula, calDays, null);
    }

    // 5-arg overload: identical computation, but an optional one-run monthly CTC
    // override (correction engine) short-circuits the master-CTC read. A null or
    // ≤0 override falls through to the employee's Monthly Gross.
    PayrollRecord computeRecord(PayrollRun run, PayrollAttendanceRecord att,
                                String formula, int calDays, BigDecimal ctcOverrideMonthly) {
        Employee emp = employeeRepo.findByEmployeeId(att.getEmployeeId())
                .orElseThrow(() -> new RuntimeException("Employee not found: " + att.getEmployeeId()));

        BigDecimal monthlyCtc;
        if (ctcOverrideMonthly != null && ctcOverrideMonthly.signum() > 0) {
            // One-run correction override — use the supplied monthly figure directly
            // (skips the master read and the zero-pay guard).
            monthlyCtc = Money.of(ctcOverrideMonthly);
        } else {
            // Pay is the employee's Monthly Gross, NOT Annual CTC / 12: the CTC may include employer PF and health
            // insurance, which are the company's costs and not salary. It is the figure that applied to THIS cycle,
            // not simply today's: an approved increment changes the employee row at once but only takes effect from
            // its own cycle. CompensationResolver is the one place that rule lives.
            monthlyCtc = compensationResolver.monthlyGrossFor(emp, run.getCycleStart());
            if (monthlyCtc.signum() <= 0) {
                throw new RuntimeException("Employee Monthly Gross is zero or missing");
            }
        }

        double lopDays = att.getLopDays() != null ? att.getLopDays() : 0;
        // a month before their move to Full-Time is computed on the intern's terms (PF)
        emp = compensationResolver.employeeAsOf(emp, run.getCycleStart());

        int monthNumber = java.time.Month.valueOf(run.getMonth().toUpperCase()).getValue();
        int monthCalendarDays = java.time.YearMonth.of(run.getYear(), monthNumber).lengthOfMonth();

        // Joined or left part-way through this cycle (null = on the payroll the whole cycle): they earn only the days
        // of it they were employed, at the same per-day value a loss-of-pay day costs.
        Integer employedDays = com.ofps.common.EmploymentWindow.partialDays(
                emp, run.getCycleStart(), run.getCycleEnd());

        // Safety cap: LOP days cannot exceed the days the employee was actually employed.
        // The xlsx sync already ignores pre-join/post-exit day codes, so this guard is
        // a last-resort check for hand-edited or legacy records.
        if (employedDays != null && lopDays > employedDays) {
            lopDays = employedDays;
        }

        // CTC-driven engine: derive earnings + employer contributions + deductions from CTC.
        PayrollService.CoreComputation core = payrollService.computeCoreFromCtc(
                emp, monthlyCtc, BigDecimal.valueOf(lopDays), employedDays,
                monthCalendarDays, monthNumber, run.getYear());

        BigDecimal netGross = Money.sub(core.grossEarnings, core.lop);
        BigDecimal totalDeductions = core.statutoryDeductions;
        BigDecimal netPay = payrollService.calculateNetSalary(core.grossEarnings, totalDeductions);

        PayrollRecord rec = new PayrollRecord();
        rec.setRunId(run.getId());
        rec.setEmployeeId(att.getEmployeeId());
        rec.setMonth(run.getMonth());
        rec.setYear(run.getYear());
        rec.setPayDate(run.getPayDate());
        rec.setCycleDays(calDays);
        rec.setPresentDays(att.getPresentDays() != null ? att.getPresentDays().doubleValue() : 0.0);
        rec.setLopDays(lopDays);
        rec.setBasic(core.basic);
        rec.setHra(core.hra);
        rec.setDa(core.da);
        rec.setConveyance(core.conveyance);
        rec.setMedical(core.medical);
        rec.setSpecialAllowance(core.specialAllowance);
        rec.setPerformanceAllowance(Money.zero());
        rec.setArrears(Money.zero());
        rec.setBonus(Money.zero());
        rec.setGrossEarnings(core.grossEarnings);
        rec.setFullMonthGross(core.fullMonthGross);
        rec.setPf(core.pf);
        rec.setProfessionalTax(core.professionalTax);
        rec.setEsi(core.esi);
        rec.setTds(core.tds);
        rec.setHealthInsurance(Money.zero());
        // Employer contributions — informational only, never added to totalDeductions/netPay.
        rec.setEmployerPf(Money.nz(core.employerPf));
        rec.setEmployerEsi(Money.nz(core.employerEsi));
        rec.setLopAmount(core.lop);
        rec.setTotalDeductions(totalDeductions);
        rec.setNetPay(netPay);
        rec.setNetGrossAfterLop(netGross);
        rec.setLopFormulaKey(formula);
        rec.setComputationStatus("COMPUTED");
        rec.setComputedAt(LocalDateTime.now());
        rec.setStatus("Calculated");
        rec.setModifiedBy("system");
        rec.setModifiedAt(LocalDateTime.now());
        return rec;
    }

    private boolean addMismatch(List<MathVerificationResultDTO.MathMismatchDTO> list,
                                PayrollRecord rec, String field, BigDecimal stored, double expected) {
        double storedVal = Money.dbl(stored);
        double delta = Math.abs(storedVal - expected);
        if (delta > 1.0) {
            MathVerificationResultDTO.MathMismatchDTO m = new MathVerificationResultDTO.MathMismatchDTO();
            m.setEmployeeId(rec.getEmployeeId());
            m.setEmployeeName(rec.getEmployeeId());
            m.setField(field);
            m.setStored(storedVal);
            m.setExpected(expected);
            m.setDelta(delta);
            list.add(m);
            return true;
        }
        return false;
    }

    /** Sum a money field across records, treating null as zero, at scale 2. */
    private BigDecimal sum(List<PayrollRecord> records,
                           java.util.function.Function<PayrollRecord, BigDecimal> field) {
        BigDecimal total = Money.zero();
        for (PayrollRecord r : records) {
            total = Money.add(total, field.apply(r));
        }
        return total;
    }

    private int monthNumberOrDefault(String monthName) {
        try {
            return java.time.Month.valueOf(monthName.toUpperCase()).getValue();
        } catch (Exception e) {
            return java.time.LocalDate.now().getMonthValue();
        }
    }
}
