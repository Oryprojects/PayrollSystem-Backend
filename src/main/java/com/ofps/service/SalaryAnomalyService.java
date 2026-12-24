package com.ofps.service;

import com.ofps.common.ActiveRoster;
import com.ofps.common.Money;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.model.Payslip;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.YearMonth;
import java.math.BigDecimal;
import java.util.*;

@Service
public class SalaryAnomalyService {

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private PayslipRepository payslipRepository;

    @Autowired
    private PayrollRunRepository payrollRunRepository;

    @Autowired
    private com.ofps.repository.PayrollRecordRepository recordRepository;

    public Map<String, Object> fetchAnomalies(String month, int year) {
        List<Map<String, Object>> anomalies = new ArrayList<>();
        int criticalCount = 0;
        int warningCount = 0;

        Month currentMonthEnum = Month.valueOf(month.toUpperCase());
        YearMonth currentYm = YearMonth.of(year, currentMonthEnum.getValue());
        YearMonth prevYm = currentYm.minusMonths(1);
        String prevMonthStr = prevYm.getMonth().toString();
        prevMonthStr = prevMonthStr.substring(0, 1).toUpperCase() + prevMonthStr.substring(1).toLowerCase();
        int prevYear = prevYm.getYear();

        List<Employee> activeEmployees = employeeRepository.findByStatus("Active");
        List<Payslip> currentPayslips = payslipRepository.findByMonthAndYear(month, year);
        List<Payslip> previousPayslips = payslipRepository.findByMonthAndYear(prevMonthStr, prevYear);

        // No fallback to "the latest run overall" here: this used to borrow an unrelated
        // month's run (e.g. last month's PAID run) whenever the requested month/year had no
        // run yet, which made payrollFinalized/payrollComputed true for a period that hasn't
        // even started — flooding every active employee with a false "Missing Payslip"
        // warning before that month's payroll had even been initiated. If no run exists for
        // the requested period, there is nothing to be "missing" against yet.
        Optional<PayrollRun> run = payrollRunRepository.findByMonthAndYear(month, year);

        boolean payrollFinalized = run.isPresent() && run.get().getStatus() == com.ofps.model.PayrollRunStatus.PAID;
        boolean payrollComputed = run.isPresent() && run.get().getStatus() != null 
                && run.get().getStatus().ordinal() >= com.ofps.model.PayrollRunStatus.COMPUTED.ordinal();

        Set<String> computedEmpIds = new HashSet<>();
        if (run.isPresent() && payrollComputed) {
            List<com.ofps.model.PayrollRecord> records = recordRepository.findByRunId(run.get().getId());
            for (com.ofps.model.PayrollRecord r : records) {
                if (r.getEmployeeId() != null) computedEmpIds.add(r.getEmployeeId());
            }
        }

        // This month's people only: whoever joined later is not missing from it.
        Set<String> paid = new HashSet<>(computedEmpIds);
        for (Payslip p : currentPayslips) if (p.getEmployeeId() != null) paid.add(p.getEmployeeId());
        activeEmployees = ActiveRoster.forMonth(activeEmployees, paid, ActiveRoster.isClosed(run.orElse(null)),
                PayPeriodCalculator.cycleStartOf(currentMonthEnum.getValue(), year),
                PayPeriodCalculator.cycleEndOf(currentMonthEnum.getValue(), year));

        Map<String, List<Payslip>> currentSlipMap = new HashMap<>();
        for (Payslip p : currentPayslips) {
            currentSlipMap.computeIfAbsent(p.getEmployeeId(), k -> new ArrayList<>()).add(p);
        }

        Map<String, Payslip> prevSlipMap = new HashMap<>();
        for (Payslip p : previousPayslips) {
            prevSlipMap.put(p.getEmployeeId(), p);
        }

        for (Employee emp : activeEmployees) {
            String empId = emp.getEmployeeId();
            List<Payslip> slips = currentSlipMap.getOrDefault(empId, Collections.emptyList());

            // ── CRITICAL: Duplicate payslip ───────────────────────────────────
            if (slips.size() > 1) {
                anomalies.add(createAnomaly(emp, "Duplicate Payslip", "CRITICAL",
                        "Employee has " + slips.size() + " payslips for the same month. " +
                        "Only one payslip per employee per period is valid.",
                        "1", String.valueOf(slips.size())));
                criticalCount++;
            }

            // ── WARNING: Missing payslip after finalized run or missing computation ──────
            boolean isMissingRecord = payrollComputed && !computedEmpIds.contains(empId);
            boolean isMissingPayslip = payrollFinalized && slips.isEmpty();

            if (isMissingRecord) {
                anomalies.add(createAnomaly(emp, "Missing Payroll Record", "WARNING",
                        "Payroll run is COMPUTED but this active employee is missing from the payroll run calculations. " +
                        "Re-run payroll to include this employee.",
                        "Expected", "Missing"));
                warningCount++;
            } else if (isMissingPayslip) {
                anomalies.add(createAnomaly(emp, "Missing Payslip", "WARNING",
                        "Payroll run is PAID but this active employee has no generated payslip. " +
                        "Generate payslips or re-run payroll.",
                        "Expected", "Missing"));
                warningCount++;
            }

            if (!slips.isEmpty()) {
                Payslip slip = slips.get(0);

                double gross  = Money.dbl(slip.getGrossSalary());
                double net    = Money.dbl(slip.getNetSalary());
                double tds    = Money.dbl(slip.getTds());
                double pf     = Money.dbl(slip.getPf());
                double esi    = Money.dbl(slip.getEsi());
                double lopDays = slip.getLopDays() != null ? slip.getLopDays() : 0;
                String regime = slip.getTaxRegime() != null ? slip.getTaxRegime() : "NEW_REGIME";
                BigDecimal annualTaxable = slip.getAnnualTaxableIncome();

                // ── CRITICAL: Negative or zero net salary ─────────────────────
                if (net <= 0.0) {
                    anomalies.add(createAnomaly(emp, "Zero / Negative Net Pay", "CRITICAL",
                            "Net salary is ₹" + net + ". Payroll must not be locked with zero pay. " +
                            "Check LOP days, salary configuration, and deductions.",
                            "≥ ₹1", "₹" + net));
                    criticalCount++;
                }

                // ── CRITICAL: TDS = 0 for taxable income ─────────────────────
                if (annualTaxable != null && tds <= 0) {
                    // Must match TaxCalculationService's actual §87A rebate ceilings (FY 2025-26):
                    // old regime ₹5L, new regime ₹12L — this used to be a stale ₹7L for new regime,
                    // falsely flagging legitimate ₹0-TDS employees between ₹7L-₹12L as a Section 192
                    // violation.
                    double rebateLimit = "OLD_REGIME".equals(regime) ? 500_000.0 : 1_200_000.0;
                    if (Money.nz(annualTaxable).compareTo(BigDecimal.valueOf(rebateLimit)) > 0) {
                        anomalies.add(createAnomaly(emp, "Missing TDS", "CRITICAL",
                                String.format("Annual taxable income is ₹%.0f (regime: %s) but TDS deducted is ₹0. " +
                                        "This is a Section 192 violation.", Money.dbl(annualTaxable), regime),
                                "> ₹0", "₹0"));
                        criticalCount++;
                    }
                }

                // ── CRITICAL: ESI deducted above eligibility threshold ────────
                if (esi > 0 && gross > 21_000.0) {
                    anomalies.add(createAnomaly(emp, "ESI Over-Threshold", "CRITICAL",
                            String.format("Gross salary ₹%.0f exceeds ₹21,000 ESI threshold but ESI of ₹%.0f is deducted. " +
                                    "Employees above threshold are ineligible.", gross, esi),
                            "₹0 (ineligible)", "₹" + esi));
                    criticalCount++;
                }

                // ── CRITICAL: PF over-deducted ───────────────────────────────
                if (pf > 1_800.0) {
                    anomalies.add(createAnomaly(emp, "PF Over-Deduction", "CRITICAL",
                            String.format("PF deducted is ₹%.0f which exceeds the statutory cap of ₹1,800/month " +
                                    "(12%% of ₹15,000 basic ceiling).", pf),
                            "≤ ₹1,800", "₹" + pf));
                    criticalCount++;
                }

                // ── WARNING: High LOP (> 10 days) ────────────────────────────
                if (lopDays > 10) {
                    anomalies.add(createAnomaly(emp, "High LOP Days", "WARNING",
                            "Employee has " + lopDays + " LOP days — unusually high (> 10). " +
                            "Verify attendance approval before locking.",
                            "≤ 10", String.valueOf(lopDays)));
                    warningCount++;
                }

                Payslip prevSlip = prevSlipMap.get(empId);
                if (prevSlip != null) {
                    double prevNet = Money.dbl(prevSlip.getNetSalary());

                    // ── CRITICAL: Salary spike > 50% ─────────────────────────
                    if (prevNet > 0 && net > prevNet * 1.50) {
                        double percent = ((net - prevNet) / prevNet) * 100;
                        anomalies.add(createAnomaly(emp, "Extreme Salary Spike", "CRITICAL",
                                String.format("Net salary jumped by %.1f%% vs last month. " +
                                        "Likely a salary revision, bonus, or data error — must be confirmed.", percent),
                                "₹" + prevNet, "₹" + net));
                        criticalCount++;
                    }

                    // ── WARNING: Salary spike 20–50% ─────────────────────────
                    else if (prevNet > 0 && net > prevNet * 1.20) {
                        double percent = ((net - prevNet) / prevNet) * 100;
                        anomalies.add(createAnomaly(emp, "Salary Spike", "WARNING",
                                String.format("Net salary increased by %.1f%% compared to last month.", percent),
                                "₹" + prevNet, "₹" + net));
                        warningCount++;
                    }

                    // ── WARNING: PF suddenly 0 (post-probation) ──────────────
                    double prevPf = Money.dbl(prevSlip.getPf());
                    if (prevPf > 0 && pf <= 0 && emp.getJoinDate() != null) {
                        LocalDate probationEnds = emp.getJoinDate().plusMonths(6);
                        if (!currentYm.atDay(1).isBefore(probationEnds)) {
                            anomalies.add(createAnomaly(emp, "Missing PF Deduction", "WARNING",
                                    "PF was deducted last month but is ₹0 this month. Employee is past probation period.",
                                    "₹" + prevPf, "₹0"));
                            warningCount++;
                        }
                    }

                    // ── WARNING: Salary drop > 20% ────────────────────────────
                    if (prevNet > 0 && net < prevNet * 0.80 && net > 0) {
                        double pctDrop = ((prevNet - net) / prevNet) * 100;
                        anomalies.add(createAnomaly(emp, "Salary Drop", "WARNING",
                                String.format("Net salary dropped by %.1f%% vs last month. " +
                                        "Could be LOP or a data error.", pctDrop),
                                "₹" + prevNet, "₹" + net));
                        warningCount++;
                    }
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalAnomalies", criticalCount + warningCount);
        result.put("criticalCount", criticalCount);
        result.put("warningCount", warningCount);
        // sort: CRITICAL first, then WARNING
        anomalies.sort((a, b) -> {
            String sA = (String) a.get("severity");
            String sB = (String) b.get("severity");
            if (sA.equals(sB)) return 0;
            if ("CRITICAL".equals(sA)) return -1;
            return 1;
        });
        result.put("anomalies", anomalies);

        return result;
    }

    private Map<String, Object> createAnomaly(Employee emp, String type, String severity, String description, String prev, String curr) {
        Map<String, Object> a = new HashMap<>();
        a.put("employeeId", emp.getEmployeeId());
        a.put("employeeName", emp.getName());
        a.put("anomalyType", type);
        a.put("severity", severity);
        a.put("description", description);
        a.put("previousValue", prev);
        a.put("currentValue", curr);
        a.put("detectedAt", LocalDateTime.now().toString());
        return a;
    }

}
