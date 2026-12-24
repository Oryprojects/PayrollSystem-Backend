package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.repository.CompanySettingsRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The worked example behind Settings › Statutory › "How net pay is calculated".
 *
 * <p>It does not re-implement any payroll rule: it runs {@link PayrollService#computeCoreFromCtc} - the same call
 * the payroll run makes for every employee - for a hypothetical employee, then lays the result out line by line
 * with the reason for each figure. That way the page can never drift from what a payslip really shows, and
 * switching a policy (PF For Interns, PF During Probation, ESI, the PT ladder, the default tax regime) changes the
 * example immediately.
 *
 * <p>Nothing is read from or written to an employee record, a run or a payslip.
 */
@Service
public class NetPayExplainerService {

    /** Anything above this is a typo, not a salary; the endpoint answers 400 rather than computing it. */
    public static final BigDecimal MAX_MONTHLY_GROSS = new BigDecimal("10000000");

    private static final BigDecimal ESI_LIMIT = new BigDecimal("21000");

    @Autowired private PayrollService payrollService;
    @Autowired private CompanySettingsRepository companySettingsRepository;
    @Autowired private IncomeTaxConfigService incomeTaxConfigService;

    /**
     * @param monthlyGross monthly gross pay (the payroll run's gross is annual CTC ÷ 12)
     * @param intern       employment type Intern (otherwise Full-Time)
     * @param probation    status Probation (otherwise Active)
     * @param lopDays      loss-of-pay days in the cycle (half days allowed)
     * @param today        decides which pay month / cycle the example is for
     */
    public Map<String, Object> explain(BigDecimal monthlyGross, boolean intern, boolean probation,
                                       BigDecimal lopDays, LocalDate today) {
        if (monthlyGross == null || monthlyGross.signum() <= 0 || monthlyGross.compareTo(MAX_MONTHLY_GROSS) > 0) {
            throw new IllegalArgumentException("Monthly gross must be between 1 and " + MAX_MONTHLY_GROSS.toPlainString() + ".");
        }
        BigDecimal lop = lopDays == null ? BigDecimal.ZERO : lopDays;
        if (lop.signum() < 0 || lop.compareTo(BigDecimal.valueOf(31)) > 0) {
            throw new IllegalArgumentException("LOP days must be between 0 and 31.");
        }

        BigDecimal gross = Money.wholeRupee(monthlyGross);
        // The pay month whose cycle contains today.
        YearMonth payMonth = PayPeriodCalculator.payMonthContaining(today);
        LocalDate cycleStart = PayPeriodCalculator.cycleStartOf(payMonth.getMonthValue(), payMonth.getYear());
        LocalDate cycleEnd = PayPeriodCalculator.cycleEndOf(payMonth.getMonthValue(), payMonth.getYear());

        Employee emp = new Employee();
        emp.setEmployeeId("EXAMPLE");             // no tax declaration exists for this code
        emp.setName("Example employee");
        emp.setStatus(probation ? "Probation" : "Active");
        emp.setEmploymentType(intern ? "Intern" : "Full-Time");
        String regimeKey = defaultRegimeKey(today);
        emp.setTaxRegime("OLD".equals(regimeKey) ? "OLD_REGIME" : "NEW_REGIME");

        PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                emp, gross, lop, null, payMonth.lengthOfMonth(), payMonth.getMonthValue(), payMonth.getYear());
        BigDecimal totalDeductions = c.statutoryDeductions;
        BigDecimal net = payrollService.calculateNetSalary(c.grossEarnings, totalDeductions);

        Map<String, Object> out = new LinkedHashMap<>();

        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("monthlyGross", gross);
        inputs.put("employmentType", emp.getEmploymentType());
        inputs.put("status", emp.getStatus());
        inputs.put("lopDays", lop);
        inputs.put("taxRegime", regimeKey);
        inputs.put("payMonth", payMonth.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + payMonth.getYear());
        inputs.put("cycleStart", cycleStart.toString());
        inputs.put("cycleEnd", cycleEnd.toString());
        out.put("inputs", inputs);

        List<Map<String, Object>> earnings = new ArrayList<>();
        earnings.add(line("BASIC", "Basic Salary", c.basic, gross, null));
        earnings.add(line("HRA", "House Rent Allowance", c.hra, gross, null));
        earnings.add(line("CONVEYANCE", "Conveyance Allowance", c.conveyance, gross, null));
        earnings.add(line("MEDICAL", "Medical Allowance", c.medical, gross, null));
        earnings.add(line("SPECIAL", "Special Allowance", c.specialAllowance, gross, "Balancing figure, so the lines add up to the gross"));
        if (c.da != null && c.da.signum() != 0) earnings.add(line("DA", "Dearness Allowance", c.da, gross, null));
        out.put("earnings", earnings);
        out.put("grossPay", c.grossEarnings);

        List<Map<String, Object>> deductions = new ArrayList<>();
        deductions.add(line("PF", "Provident Fund (employee)", c.pf, null, pfRule(emp, probation)));
        deductions.add(line("ESI", "ESI (employee)", c.esi, null, esiRule(c.grossEarnings)));
        deductions.add(line("PT", "Professional Tax", c.professionalTax, null, ptRule(probation, c.professionalTax)));
        deductions.add(line("TDS", "Income Tax (TDS)", c.tds, null, tdsRule(c, regimeKey)));
        deductions.add(line("LOP", "Loss of Pay (LOP)", c.lop, null, lopRule(c, gross, lop)));
        out.put("deductions", deductions);
        out.put("totalDeductions", totalDeductions);
        out.put("netPay", net);

        Map<String, Object> employer = new LinkedHashMap<>();
        employer.put("pf", Money.nz(c.employerPf));
        employer.put("esi", Money.nz(c.employerEsi));
        employer.put("note", "Employer PF and ESI are shown for information. They are not deducted from the employee and are not part of Net Pay.");
        out.put("employer", employer);

        Map<String, Object> lopInfo = new LinkedHashMap<>();
        lopInfo.put("cycleDays", c.lopDivisor);
        lopInfo.put("perDayRate", c.lopDivisor > 0 ? gross.divide(BigDecimal.valueOf(c.lopDivisor), 2, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        out.put("lop", lopInfo);

        // CLAUDE.md 6.4 / Money: every payslip line is a whole rupee, and Net Pay is not rounded separately.
        out.put("rounding", List.of(
                "Every payslip line is a whole rupee: paise from .01 to .50 round down, .51 to .99 round up.",
                "PF and TDS are rounded to the nearest rupee, ESI is rounded up to the next rupee, Professional Tax is a fixed slab amount.",
                "Special Allowance is the balancing figure, so the earning lines add up to the gross exactly.",
                "Net Pay is exactly Gross Pay minus Total Deductions (no separate rounding) and never goes below zero."));
        return out;
    }

    // ── Rules, worded from the same predicates the engine uses ────────────────────────────────────────

    private String pfRule(Employee emp, boolean probation) {
        if (!payrollService.isPfApplicable(emp)) {
            return "Not deducted: interns are PF-exempt (Settings > Attendance > Probation Policy > PF For Interns is OFF)";
        }
        if (probation && !payrollService.isPfDuringProbationEnabled()) {
            return "Not deducted: employee is on probation and PF During Probation is OFF";
        }
        return payrollService.isPfStatutoryCeilingEnabled()
                ? "12% of (Basic + DA); PF wage capped at ₹15,000, so at most ₹1,800 a month"
                : "12% of (Basic + DA); no wage ceiling applied";
    }

    private String esiRule(BigDecimal gross) {
        boolean on = companySettingsRepository.findFirstByOrderByIdDesc()
                .map(CompanySettings::getEsiEnabled).map(Boolean.TRUE::equals).orElse(false);
        if (!on) return "Not deducted: ESI is switched off by company policy";
        if (gross.compareTo(ESI_LIMIT) > 0) return "Not applicable: gross is above the ₹21,000 ESI limit";
        return "0.75% of gross, rounded up to the next rupee";
    }

    private String ptRule(boolean probation, BigDecimal pt) {
        if (probation && !payrollService.isPtDuringProbationEnabled()) {
            return "Not deducted: employee is on probation and PT During Probation is OFF";
        }
        if (pt == null || pt.signum() == 0) return "Gross falls in the ₹0 band of the Professional Tax ladder";
        return "Fixed monthly amount for this gross, from the Andhra Pradesh Professional Tax ladder";
    }

    private String tdsRule(PayrollService.CoreComputation c, String regimeKey) {
        String regime = "OLD".equals(regimeKey) ? "Old" : "New";
        if (c.taxResult == null || c.taxResult.getAnnualTax() == null || c.taxResult.getAnnualTax().signum() == 0) {
            return regime + " regime: no tax, annual income is within the rebate limit";
        }
        return regime + " regime: annual tax ₹" + c.taxResult.getAnnualTax().setScale(0, RoundingMode.HALF_UP).toPlainString()
                + " (including cess) ÷ 12 months";
    }

    private String lopRule(PayrollService.CoreComputation c, BigDecimal gross, BigDecimal lopDays) {
        if (lopDays.signum() == 0) return "No loss-of-pay days in this example";
        return "Gross ÷ " + c.lopDivisor + " cycle days × " + lopDays.stripTrailingZeros().toPlainString() + " LOP day(s)";
    }

    private String defaultRegimeKey(LocalDate today) {
        try {
            String fy = IncomeTaxConfigService.financialYearOf(today);
            return IncomeTaxConfigService.normaliseRegime(
                    incomeTaxConfigService.defaultRegime(incomeTaxConfigService.effectiveYear(fy)));
        } catch (RuntimeException e) {
            return IncomeTaxConfigService.NEW_REGIME;   // no tax configuration readable: the engine's own default
        }
    }

    private static Map<String, Object> line(String code, String label, BigDecimal amount, BigDecimal gross, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("label", label);
        m.put("amount", Money.nz(amount));
        if (gross != null && gross.signum() > 0) {
            m.put("percentOfGross", Money.nz(amount).multiply(BigDecimal.valueOf(100)).divide(gross, 2, RoundingMode.HALF_UP));
        }
        if (note != null) m.put("rule", note);
        return m;
    }
}
