package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.dto.payroll.PayslipBatchResultDTO;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Batch-generates the IMMUTABLE Payslip snapshot for every employee in a run by
 * COPYING the run's approved register ({@code payroll_records}) field-for-field.
 *
 * <p>The register is the single source of truth: it already carries the CTC-derived
 * earnings, the reviewed/corrected LOP, manager adjustments (bonus / incentive /
 * arrears), one-run CTC overrides, and the recomputed TDS. The previous
 * implementation RE-COMPUTED payslips through the legacy single-employee engine,
 * silently discarding all of those workflow results — payslips (and everything fed
 * by them: employee self-service, manager views, PF/PT/TDS reports) diverged from
 * the approved register.
 *
 * Rules:
 *   • Generate ONLY for a run that is APPROVED or beyond (never DRAFT/in-progress).
 *   • Idempotent: re-running refreshes an unlocked run's snapshots; a LOCKED
 *     (PAYMENT_INITIATED/PAID) run's existing snapshots are NEVER altered.
 */
@Service
public class PayrollPayslipBatchService {

    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayrollRecordRepository recordRepository;
    @Autowired private PayslipRepository payslipRepository;
    @Autowired private EmployeeRepository employeeRepository;

    @Transactional
    public PayslipBatchResultDTO generateForRun(UUID runId, String actor) {
        return generateForRun(runId, actor, true);
    }

    /**
     * 2026-09-02 LOP-divisor correction: refresh a LOCKED run's payslip snapshots
     * from its already-recomputed {@code payroll_records}, instead of leaving them
     * stale. Never used for normal payslip generation — {@code respectLock} exists
     * ONLY for this one-time, audited, in-place correction path (see
     * PayrollComputationService#recomputeInPlacePreservingAttendance). Attendance
     * and payslip status (e.g. "Locked") are untouched; only the money fields are
     * re-copied from the register via {@link #snapshotFromRecord}.
     */
    @Transactional
    public PayslipBatchResultDTO refreshLockedRunSnapshots(UUID runId, String actor) {
        return generateForRun(runId, actor, false);
    }

    private PayslipBatchResultDTO generateForRun(UUID runId, String actor, boolean respectLock) {
        PayrollRun run = runRepository.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "PayrollRun not found: " + runId));

        // Guard: only an approved (or later/locked) run may produce payslips.
        if (run.getStatus().ordinal() < PayrollRunStatus.APPROVED.ordinal()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Payslips can only be generated for an APPROVED or LOCKED run. Current status: "
                            + run.getStatus());
        }

        boolean locked = respectLock && run.getStatus().ordinal() >= PayrollRunStatus.PAYMENT_INITIATED.ordinal();
        String monthName = run.getMonth();
        int year = run.getYear();

        List<PayrollRecord> records = recordRepository.findByRunId(runId);
        List<PayslipBatchResultDTO.EmployeeStatus> statuses = new ArrayList<>();
        int generated = 0, skipped = 0, failed = 0;

        List<String> empIds = records.stream()
                .map(PayrollRecord::getEmployeeId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();

        java.util.Map<String, Employee> employeeMap = new java.util.HashMap<>();
        for (Employee e : employeeRepository.findByEmployeeIdIn(empIds)) {
            if (e.getEmployeeId() != null) {
                employeeMap.put(e.getEmployeeId().trim().toUpperCase(), e);
            }
        }

        java.util.Map<String, Payslip> existingMap = new java.util.HashMap<>();
        for (Payslip p : payslipRepository.findByMonthIgnoreCaseAndYear(monthName, year)) {
            if (p.getEmployeeId() != null) {
                existingMap.put(p.getEmployeeId().trim().toUpperCase(), p);
            }
        }

        List<Payslip> toSave = new ArrayList<>();

        for (PayrollRecord rec : records) {
            String empId = rec.getEmployeeId();
            try {
                String normEmpId = empId != null ? empId.trim().toUpperCase() : "";
                Payslip existing = existingMap.get(normEmpId);

                // Never alter a locked run's existing snapshot.
                if (locked && existing != null) {
                    skipped++;
                    statuses.add(new PayslipBatchResultDTO.EmployeeStatus(
                            empId, "SKIPPED_LOCKED", null, "Locked run — snapshot left unchanged", "Locked"));
                    continue;
                }

                Employee emp = employeeMap.get(normEmpId);
                Payslip slip = snapshotFromRecord(existing, rec, run, emp);
                toSave.add(slip);
                generated++;
                statuses.add(new PayslipBatchResultDTO.EmployeeStatus(
                        empId, "GENERATED", slip.getNetSalary(), null, slip.getStatus()));
            } catch (Exception ex) {
                failed++;
                statuses.add(new PayslipBatchResultDTO.EmployeeStatus(
                        empId, "FAILED", null, ex.getMessage(), null));
            }
        }

        if (!toSave.isEmpty()) {
            payslipRepository.saveAll(toSave);
        }

        PayslipBatchResultDTO dto = new PayslipBatchResultDTO();
        dto.setRunId(runId);
        dto.setRunStatus(run.getStatus().name());
        dto.setTotal(records.size());
        dto.setGenerated(generated);
        dto.setSkippedLocked(skipped);
        dto.setFailed(failed);
        // Lock status: explicit string ("LOCKED" / "UNLOCKED") and booleans (locked / isLocked / payslipsLocked)
        dto.setLockStatus(locked ? "LOCKED" : "UNLOCKED");
        dto.setPayslipLockStatus(locked ? "LOCKED" : "UNLOCKED");
        dto.setLocked(locked);
        dto.setPayslipsLocked(locked);
        dto.setGeneratedAt(java.time.Instant.now());
        dto.setStatuses(statuses);
        return dto;
    }

    /**
     * Lock every payslip belonging to the run (status → "Locked") so employee
     * self-service — which shows ONLY Locked payslips — starts serving them.
     * Called from the PAID-side cascade. Idempotent.
     *
     * @return number of payslips locked in this call
     */
    @Transactional
    public int lockForRun(UUID runId) {
        PayrollRun run = runRepository.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "PayrollRun not found: " + runId));
        return payslipRepository.lockAllForMonthAndYear(run.getMonth(), run.getYear());
    }

    // ── Field-for-field snapshot of the approved register row ─────────────────
    // Updates `existing` in place when present (unique employee+month+year row),
    // otherwise creates a fresh Payslip.
    private Payslip snapshotFromRecord(Payslip existing, PayrollRecord rec, PayrollRun run) {
        Employee emp = employeeRepository.findByEmployeeId(rec.getEmployeeId()).orElse(null);
        return snapshotFromRecord(existing, rec, run, emp);
    }

    private Payslip snapshotFromRecord(Payslip existing, PayrollRecord rec, PayrollRun run, Employee emp) {
        Payslip slip = existing != null ? existing : new Payslip();
        slip.setEmployeeId(rec.getEmployeeId());
        slip.setEmployeeName(emp != null ? emp.getName() : rec.getEmployeeId());
        slip.setMonth(run.getMonth());
        slip.setYear(run.getYear());
        slip.setPayDate(rec.getPayDate() != null ? rec.getPayDate() : run.getPayDate());

        // `workingDays` is read everywhere else (HrAttendanceReview.jsx's payDaysOf,
        // HRController/ManagerController/EmployeePanelController's attendance-history
        // fallbacks, PayrollComputationService) as the PRE-LOP total working days in the
        // cycle — present days are always derived downstream as workingDays − lopDays.
        // rec.getCycleDays() is the raw CALENDAR span of the cycle (e.g. 31), a different
        // unit entirely, and never had LOP subtracted either — storing it here made the
        // payslip's "Paid Days" both wrong (didn't reflect LOP) and inconsistent with
        // every other payslip-generation path (legacy PayrollService.generatePayslipForEmployee
        // stores the weekday-based total). Reconstruct the same weekday-based total from
        // the real reviewed attendance (presentDays + lopDays) so "Paid Days" means the
        // same thing regardless of which path generated the payslip.
        Double presentDays = rec.getPresentDays();
        Double lopDaysForRecon = rec.getLopDays();
        // Both branches are Integer on purpose: mixing a primitive int with the (nullable) Integer
        // cycleDays made Java unbox a null -> NullPointerException, so a register row without
        // attendance figures failed its whole payslip instead of just leaving workingDays null.
        slip.setWorkingDays(presentDays != null && lopDaysForRecon != null
                ? Integer.valueOf((int) Math.round(presentDays + lopDaysForRecon))
                : rec.getCycleDays());
        // Fractional — a half-day LOP is exactly 0.5, never rounded to a whole day.
        slip.setLopDays(rec.getLopDays() != null ? rec.getLopDays() : 0.0);
        slip.setLopCalculationMethod(rec.getLopFormulaKey());
        slip.setTotalCalendarDaysInPeriod(rec.getCycleDays());
        slip.setEmployeeWorkingDays(rec.getPresentDays() != null
                ? (int) Math.round(rec.getPresentDays()) : null);

        // Earnings — exactly the approved register (adjustments/corrections included)
        slip.setBasicSalary(Money.nz(rec.getBasic()));
        slip.setHra(Money.nz(rec.getHra()));
        slip.setDa(Money.nz(rec.getDa()));
        slip.setMedicalAllowance(Money.nz(rec.getMedical()));
        slip.setConvenienceAllowance(Money.nz(rec.getConveyance()));
        slip.setSpecialAllowance(Money.nz(rec.getSpecialAllowance()));
        slip.setPerformanceAllowance(Money.nz(rec.getPerformanceAllowance()));
        slip.setArrears(Money.nz(rec.getArrears()));
        slip.setBonus(Money.nz(rec.getBonus()));
        slip.setOtherAllowances(Money.zero());
        slip.setGrossSalary(Money.nz(rec.getGrossEarnings()));

        // Deductions — statutory from the register.
        slip.setPf(Money.nz(rec.getPf()));
        slip.setEsi(Money.nz(rec.getEsi()));
        // Employer contributions — informational only, not part of totalDeductions/netPay.
        slip.setPfEmployer(Money.nz(rec.getEmployerPf()));
        slip.setEsiEmployer(Money.nz(rec.getEmployerEsi()));
        slip.setProfessionalTax(Money.nz(rec.getProfessionalTax()));
        slip.setTds(Money.nz(rec.getTds()));
        slip.setLop(Money.nz(rec.getLopAmount()));
        slip.setTotalDeductions(Money.nz(rec.getTotalDeductions()));
        slip.setNetSalary(Money.nz(rec.getNetPay()));

        if (emp != null && emp.getTaxRegime() != null) slip.setTaxRegime(TaxRegimeService.effectiveRegime(emp.getTaxRegime()));
        if (existing == null || existing.getStatus() == null) slip.setStatus("Generated");
        return slip;
    }
}
