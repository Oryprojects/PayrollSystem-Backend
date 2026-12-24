package com.ofps.service;

import com.ofps.model.AttendancePeriod;
import com.ofps.model.Employee;
import com.ofps.model.TaxDeclaration;
import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.TaxDeclarationRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Month;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Phase 0 pre-flight checks before payroll can be processed.
 *
 * Checks are split into two tiers:
 *   BLOCKER  — payroll cannot be processed until resolved
 *   WARNING  — payroll can proceed but admin should acknowledge
 *
 * Each check returns a list of per-employee issues so the UI can
 * link directly to the fix location (employee profile, settings, etc.)
 */
@Service
public class PayrollPreflightService {

    // IFSC: 4 alpha (bank) + 0 (fixed) + 6 alphanumeric (branch)
    private static final Pattern IFSC_PATTERN   = Pattern.compile("^[A-Z]{4}0[A-Z0-9]{6}$");
    // Account number: 9–18 digits
    private static final Pattern ACCT_PATTERN   = Pattern.compile("^[0-9]{9,18}$");
    // PAN: 5 alpha + 4 digit + 1 alpha
    private static final Pattern PAN_PATTERN    = Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]$");

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private TaxDeclarationRepository taxDeclarationRepository;
    @Autowired private AttendancePeriodRepository attendancePeriodRepository;

    public Map<String, Object> runPreflight(String monthName, int year) {

        int payMonth = Month.valueOf(monthName.toUpperCase()).getValue();
        List<Employee> active = employeeRepository.findByStatus("Active")
                .stream().filter(e -> !Boolean.TRUE.equals(e.getIsDeleted()))
                // the checks are for this month's payroll: whoever joins after its cycle is not on it
                .filter(e -> com.ofps.common.ActiveRoster.employedDuringCycle(e,
                        PayPeriodCalculator.cycleStartOf(payMonth, year), PayPeriodCalculator.cycleEndOf(payMonth, year)))
                .toList();

        List<Map<String, Object>> blockers = new ArrayList<>();
        List<Map<String, Object>> warnings = new ArrayList<>();

        // ── Check 1: Salary not configured ───────────────────────────────────
        for (Employee emp : active) {
            if (emp.getSalary() == null || emp.getSalary().signum() <= 0) {
                blockers.add(issue(emp, "NO_SALARY",
                        "Salary is ₹0 or not configured. Payroll cannot be computed.",
                        "/employees/" + emp.getId()));
            }
        }

        // ── Check 2: Bank account number missing or invalid ───────────────────
        for (Employee emp : active) {
            String acct = emp.getBankAccountNumber();
            if (acct == null || acct.isBlank()) {
                blockers.add(issue(emp, "MISSING_BANK_ACCOUNT",
                        "Bank account number is missing.",
                        "/employees/" + emp.getId() + "?tab=bank"));
            } else if (!ACCT_PATTERN.matcher(acct.trim()).matches()) {
                blockers.add(issue(emp, "INVALID_BANK_ACCOUNT",
                        "Bank account number '" + acct + "' is invalid (must be 9–18 digits).",
                        "/employees/" + emp.getId() + "?tab=bank"));
            }
        }

        // ── Check 3: IFSC code missing or invalid ─────────────────────────────
        for (Employee emp : active) {
            String ifsc = emp.getIfscCode();
            if (ifsc == null || ifsc.isBlank()) {
                blockers.add(issue(emp, "MISSING_IFSC",
                        "IFSC code is missing.",
                        "/employees/" + emp.getId() + "?tab=bank"));
            } else if (!IFSC_PATTERN.matcher(ifsc.trim().toUpperCase()).matches()) {
                blockers.add(issue(emp, "INVALID_IFSC",
                        "IFSC code '" + ifsc + "' is invalid (format: XXXX0XXXXXX).",
                        "/employees/" + emp.getId() + "?tab=bank"));
            }
        }

        // ── Check 4: Attendance not approved ─────────────────────────────────
        Optional<AttendancePeriod> period =
                attendancePeriodRepository.findByPayMonthAndPayYear(monthName, year);
        String attStatus = period.map(AttendancePeriod::getStatus).orElse("NOT_FOUND");
        boolean attApproved = "APPROVED".equals(attStatus) || "LOCKED".equals(attStatus);
        if (!attApproved) {
            blockers.add(systemIssue("ATTENDANCE_NOT_APPROVED",
                    "Attendance for " + monthName + " " + year + " is not approved (status: " + attStatus + "). " +
                    "HR must approve attendance before payroll can run.",
                    "/hr/attendance"));
        }

        // ── Check 5: Tax regime not declared (PAN-bearing employees) ─────────
        String financialYear = getFinancialYear(monthName, year);
        for (Employee emp : active) {
            if (emp.getTaxRegime() == null || emp.getTaxRegime().isBlank()) {
                // If no declaration exists either, warn — system will default to NEW_REGIME
                Optional<TaxDeclaration> decl = taxDeclarationRepository
                        .findByEmployeeIdAndFinancialYear(emp.getEmployeeId(), financialYear);
                if (decl.isEmpty()) {
                    warnings.add(issue(emp, "TAX_REGIME_NOT_DECLARED",
                            "Tax regime not declared. System will default to NEW_REGIME for FY " + financialYear + ".",
                            "/employees/" + emp.getId() + "?tab=tax"));
                }
            }
        }

        // ── Check 5b: a regime on file that payroll does not recognise ───────
        // A legacy "Old" typed on the employee form is neither OLD_REGIME nor NEW_REGIME, so payroll applies the New
        // Regime to it. Changing how those rows are read would silently change TDS, so say so here and let HR correct
        // them with a regime change (which also records who changed it and when).
        for (Employee emp : active) {
            if (TaxRegimeService.isUnrecognised(emp.getTaxRegime())) {
                warnings.add(issue(emp, "TAX_REGIME_UNRECOGNISED",
                        "Tax regime '" + emp.getTaxRegime() + "' on file is not recognised, so payroll applies the New "
                                + "Regime. If the Old Regime is intended, record a regime change for this employee.",
                        "/employees/" + emp.getId() + "?tab=tax"));
            }
        }

        // ── Check 6: PAN missing (TDS compliance) ────────────────────────────
        for (Employee emp : active) {
            if (emp.getPanNumber() == null || emp.getPanNumber().isBlank()) {
                warnings.add(issue(emp, "MISSING_PAN",
                        "PAN not on file. TDS will be deducted at maximum rate (20%) per Income Tax Act Sec 206AA.",
                        "/employees/" + emp.getId() + "?tab=identity"));
            } else if (!PAN_PATTERN.matcher(emp.getPanNumber().trim().toUpperCase()).matches()) {
                warnings.add(issue(emp, "INVALID_PAN",
                        "PAN '" + emp.getPanNumber() + "' format is invalid.",
                        "/employees/" + emp.getId() + "?tab=identity"));
            }
        }

        // ── Check 7: UAN missing (PF compliance) ─────────────────────────────
        for (Employee emp : active) {
            if (emp.getSalary() != null && emp.getSalary().signum() > 0) {
                if (emp.getUan() == null || emp.getUan().isBlank()) {
                    warnings.add(issue(emp, "MISSING_UAN",
                            "UAN (Universal Account Number) not on file. Required for PF ECR challan filing.",
                            "/employees/" + emp.getId() + "?tab=statutory"));
                }
            }
        }

        // ── Check 8: ESI number missing for eligible employees ────────────────
        for (Employee emp : active) {
            if (emp.getSalary() != null && emp.getSalary().compareTo(BigDecimal.valueOf(21000)) <= 0) {
                if (emp.getEsiNumber() == null || emp.getEsiNumber().isBlank()) {
                    warnings.add(issue(emp, "MISSING_ESI_NUMBER",
                            "ESI number missing. Employee's gross ≤₹21,000 — ESI eligible but no registration number on file.",
                            "/employees/" + emp.getId() + "?tab=statutory"));
                }
            }
        }

        // ── Summary ───────────────────────────────────────────────────────────
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("canProcess", blockers.isEmpty());
        result.put("blockerCount", blockers.size());
        result.put("warningCount", warnings.size());
        result.put("activeEmployeeCount", active.size());
        result.put("attendanceStatus", attStatus);
        result.put("month", monthName);
        result.put("year", year);
        result.put("financialYear", financialYear);
        result.put("blockers", blockers);
        result.put("warnings", warnings);
        return result;
    }

    private Map<String, Object> issue(Employee emp, String code, String message, String fixUrl) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("employeeId", emp.getEmployeeId());
        m.put("employeeName", emp.getName());
        m.put("message", message);
        m.put("fixUrl", fixUrl);
        return m;
    }

    private Map<String, Object> systemIssue(String code, String message, String fixUrl) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("employeeId", null);
        m.put("employeeName", "System");
        m.put("message", message);
        m.put("fixUrl", fixUrl);
        return m;
    }

    private String getFinancialYear(String monthName, int year) {
        try {
            int m = Month.valueOf(monthName.toUpperCase()).getValue();
            if (m >= 4) return year + "-" + String.valueOf(year + 1).substring(2);
            return (year - 1) + "-" + String.valueOf(year).substring(2);
        } catch (Exception e) {
            return year + "-" + String.valueOf(year + 1).substring(2);
        }
    }
}
