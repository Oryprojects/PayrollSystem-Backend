package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.dto.TaxCalculationResult;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.TaxDeclaration;
import com.ofps.model.AttendanceRecord;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.model.SalaryComponent;
import com.ofps.repository.SalaryComponentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.util.Map;
import java.util.stream.Collectors;

import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PayrollService {

    @Autowired
    private PayslipRepository payslipRepository;
    @Autowired
    private EmployeeRepository employeeRepository;
    @Autowired
    private AttendanceRecordRepository attendanceRecordRepository;
    @Autowired
    private PayPeriodCalculator payPeriodCalculator;
    @Autowired
    private CompanySettingsRepository companySettingsRepository;
    @Autowired
    private CycleCalculatorService cycleCalculatorService;
    @Autowired
    private SalaryDayCalculator salaryDayCalculator;
    @Autowired
    private SalaryComponentRepository salaryComponentRepository;
    @Autowired
    private PtSlabService ptSlabService;
    @Autowired
    private TaxCalculationService taxCalculationService;
    @Autowired
    private TaxDeclarationRepository taxDeclarationRepository;
    @Autowired
    private com.ofps.service.calc.LopCalculator lopCalculator;
    @Autowired(required = false)
    private com.ofps.repository.PayrollRunRepository payrollRunRepository;
    @Autowired(required = false)
    private com.ofps.repository.PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;

    // ─── Main Payslip Generator ───────────────────────────────────────────────

    /**
     * Generates (or regenerates) a payslip for one employee.
     * Each call runs in its own transaction (REQUIRES_NEW) so a failure for
     * one employee never rolls back payslips already saved for others.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Payslip generatePayslipForEmployee(
            String employeeId, String monthName, int year,
            int ignoredDays, int ignoredAbsent) {

        // ── 1. Get employee ──────────────────────────────────────────────────
        Employee employee = employeeRepository.findByEmployeeId(employeeId)
                .orElseThrow(() -> new RuntimeException(
                        "Employee not found with ID: " + employeeId));

        // ── 2. LOP formula: always CALENDAR_DAYS — single LopCalculator ─────────

        // ── 3. Resolve pay period dates ──────────────────────────────────────
        int monthNumber = Month.valueOf(monthName.toUpperCase()).getValue();

        LocalDate periodStart = payPeriodCalculator.getPayPeriodStart(monthNumber, year);
        LocalDate periodEnd = payPeriodCalculator.getPayPeriodEnd(monthNumber, year);

        // ── 4. Compute dynamic cycle day counts via CycleCalculatorService ───
        // cycle_working_days (Sundays excluded) is the authoritative display value
        int cycleDays = cycleCalculatorService.calculateCycleDays(monthNumber, year);
        int totalWorkingDays = cycleCalculatorService.calculateWorkingDays(monthNumber, year, Collections.emptyList());
        // NOTE (2026-09-02): despite the variable name, this is NOT the actual LOP
        // divisor any more — LopCalculator.divisor() is the single source of truth
        // and now returns the attendance CYCLE span (prev month 21st → this month
        // 20th), not this month's own calendar length. `monthCalendarDays` here is
        // kept only for the new-joiner pro-rata divisor and the LOP data-corruption
        // safety cap below, and as the null-calculator fallback in computeCore().
        int monthCalendarDays = YearMonth.of(year, monthNumber).lengthOfMonth();

        // ── 5. Employee actual days (new joiners + resigned employees) ──────
        LocalDate joinDate = employee.getJoinDate();

        int employeeWorkingDays = payPeriodCalculator.getActualWorkingDays(monthNumber, year, joinDate);

        // ── 6. Gross salary & zero guard ────────────────────────────────────
        BigDecimal grossSalary = Money.nz(employee.getSalary());

        // Pay date = last working day of the pay month, preponed over weekends/holidays
        // (PayPeriodCalculator.getSalaryDay is company_holidays-aware; the legacy
        // SalaryDayCalculator was called with an empty holiday list).
        LocalDate salaryDay = payPeriodCalculator.getSalaryDay(monthNumber, year);

        if (grossSalary.signum() <= 0) {
            return saveZeroPayslip(employee, monthName, year,
                    totalWorkingDays, salaryDay,
                    totalWorkingDays, cycleDays, employeeWorkingDays);
        }

        // ── 7. Smart pro-rata gross ──────────────────────────────────────────
        // Rule: proRataGross = grossSalary × employedDays ÷ cycleDays (cycle span).
        // The divisor is ALWAYS the attendance cycle span (prev-month 21st → this-month 20th),
        // identical to the LOP divisor and the FSM computeRecord path — so a day before joining
        // and a loss-of-pay day cost exactly the same (TC-PAY-11 requirement).
        // Previously used monthCalendarDays for current-month joiners, which diverged from the
        // FSM/LopCalculator divisor and produced wrong pay (e.g. Sep joiner: 15000×20÷30=10,000
        // instead of 15,000×20÷31=9,677). Fixed to use cycleDays in all cases.
        // The numerator uses EmploymentWindow.partialDays (calendar days employed in this cycle)
        // so pre-employment days are never counted as worked OR as lost pay.
        Integer partialDays = com.ofps.common.EmploymentWindow.partialDays(
                employee, periodStart, periodEnd);
        BigDecimal proRataGross = grossSalary;
        boolean needsProRata = partialDays != null; // null = on the payroll the whole cycle
        if (needsProRata) {
            int proRataDivisor = cycleDays > 0 ? cycleDays : monthCalendarDays; // safety fallback
            proRataGross = Money.of(grossSalary
                    .multiply(BigDecimal.valueOf(partialDays), Money.MC)
                    .divide(BigDecimal.valueOf(proRataDivisor), Money.MC));
        }

        // ── 8. Attendance: resolve LOP days ─────────────────────────────────────
        double lopDays = 0.0;

        // Priority 0: the FSM run's locked attendance for this month/year.
        // This is the data HR reviewed/locked and the manager APPROVED — the payslip
        // MUST mirror it, or employees see different numbers than were approved.
        // (Found live: register said LOP 0 / net 73,000 while the payslip said
        // LOP 3 / net 63,500, because generation re-resolved from the legacy
        // attendance tables below.)
        Double runLopDays = resolveRunLopDays(employeeId, monthName, year);

        if (runLopDays != null) {
            lopDays = runLopDays;
        } else {
            // Priority 1 (legacy path): approved cycle-level aggregate for this month/year
            Optional<AttendanceRecord> cycleRecordOpt = attendanceRecordRepository
                    .findByEmployeeId(employeeId).stream()
                    .filter(r -> "Approved".equalsIgnoreCase(r.getStatus())
                            && r.getLopDays() != null
                            && r.getCycle() != null
                            && monthName.equalsIgnoreCase(r.getCycle().getMonth())
                            && r.getCycle().getYear() != null
                            && r.getCycle().getYear() == year)
                    .findFirst();

            if (cycleRecordOpt.isPresent()) {
                lopDays = cycleRecordOpt.get().getLopDays();
            } else {
                // Priority 2 (legacy path): count Absent daily records in the pay period.
                // Only count WORKING DAYS — weekend/holiday absences are not LOP.
                long absentCount = attendanceRecordRepository
                        .findByEmployeeIdAndAttendanceDateBetween(employeeId, periodStart, periodEnd)
                        .stream()
                        .filter(r -> "Absent".equalsIgnoreCase(r.getStatus()))
                        .filter(r -> payPeriodCalculator.isWorkingDay(r.getAttendanceDate()))
                        .count();
                lopDays = (double) absentCount;
            }
        }

        // Guard: cap LOP days to the month's calendar days (corrupted data safety net)
        lopDays = Math.min(lopDays, monthCalendarDays);

        // ── 9. Single engine: earnings split + all statutory deductions ─────────
        // Components are split from proRataGross; the LOP per-day rate uses the FULL
        // grossSalary over the admin-configured divisor (REDESIGN.md §3.3).
        CoreComputation core = computeCore(
                employee, proRataGross, grossSalary, BigDecimal.valueOf(lopDays),
                monthCalendarDays, monthNumber, year);

        BigDecimal lopPerDayRate = (lopDays > 0 && core.lopDivisor > 0)
                ? Money.of(grossSalary.divide(BigDecimal.valueOf(core.lopDivisor), Money.MC))
                : Money.zero();
        TaxCalculationResult taxResult = core.taxResult;

        BigDecimal performanceAllowance = Money.zero(); // admin override field — default 0
        BigDecimal bonus = Money.zero(); // includes festival bonus + incentives
        BigDecimal arrears = Money.zero();

        BigDecimal totalEarnings = Money.add(core.grossEarnings,
                Money.add(Money.add(performanceAllowance, bonus), arrears));

        BigDecimal totalDeductions = core.statutoryDeductions;
        BigDecimal netSalary = calculateNetSalary(totalEarnings, totalDeductions);

        // ── 13. Build / update payslip ─────────────────────────────────────────
        Optional<Payslip> existing = payslipRepository.findByEmployeeIdAndMonthAndYear(
                employeeId, monthName, year);
        Payslip payslip = existing.orElse(new Payslip());

        payslip.setEmployeeId(employee.getEmployeeId());
        payslip.setEmployeeName(employee.getName());
        payslip.setMonth(monthName);
        payslip.setYear(year);
        payslip.setPayDate(salaryDay);

        // Working-days fields (keeps workingDays as employee actual days for display)
        // Fractional — a half-day LOP is exactly 0.5, never rounded to a whole day.
        payslip.setLopDays(lopDays);

        // ─ LOP transparency ─
        payslip.setLopCalculationMethod(core.lopFormula);
        payslip.setLopPerDayRate(lopPerDayRate);
        payslip.setTotalWorkingDaysInPeriod(totalWorkingDays);
        payslip.setTotalCalendarDaysInPeriod(cycleDays); // cycle display days (Oct26→Nov25)
        payslip.setEmployeeWorkingDays(employeeWorkingDays);

        // ─ Earnings (FIX 2: workingDays shown = totalWorkingDays for cycle, not
        // calendar days) ─
        // FIX 2: Display cycle_working_days on payslip (e.g. Jan 2026 = 26, not 31)
        payslip.setWorkingDays(totalWorkingDays);

        payslip.setBasicSalary(core.basic);
        payslip.setHra(core.hra);
        payslip.setDa(core.da);
        payslip.setConvenienceAllowance(core.conveyance);
        payslip.setMedicalAllowance(core.medical);
        payslip.setSpecialAllowance(core.specialAllowance);
        payslip.setPerformanceAllowance(performanceAllowance);
        payslip.setArrears(arrears);
        payslip.setBonus(bonus);
        payslip.setOtherAllowances(Money.zero()); // OT permanently removed
        payslip.setGrossSalary(totalEarnings);

        // ─ Deductions ─
        payslip.setPf(core.pf);
        payslip.setEsi(core.esi);
        payslip.setProfessionalTax(core.professionalTax);
        payslip.setTds(core.tds);
        payslip.setLop(core.lop);
        payslip.setTotalDeductions(totalDeductions);
        payslip.setNetSalary(netSalary);
        payslip.setStatus("Generated");

        // ─ Tax regime transparency ─
        payslip.setTaxRegime(taxResult.getRegime());
        payslip.setAnnualTaxableIncome(Money.of(taxResult.getAnnualTaxableIncome()));
        payslip.setAnnualTax(Money.of(taxResult.getAnnualTax()));

        return payslipRepository.save(payslip);
    }

    // ─── Zero Salary Payslip ──────────────────────────────────────────────────

    private Payslip saveZeroPayslip(
            Employee employee, String monthName, int year,
            int workingDays, LocalDate salaryDay,
            int totalWorkingDays, int totalCalendarDays, int employeeWorkingDays) {

        BigDecimal z = Money.zero();
        Optional<Payslip> existing = payslipRepository.findByEmployeeIdAndMonthAndYear(
                employee.getEmployeeId(), monthName, year);
        Payslip payslip = existing.orElse(new Payslip());
        payslip.setEmployeeId(employee.getEmployeeId());
        payslip.setEmployeeName(employee.getName());
        payslip.setMonth(monthName);
        payslip.setYear(year);
        payslip.setPayDate(salaryDay);
        payslip.setWorkingDays(workingDays);
        payslip.setLopDays(0.0);
        payslip.setLopCalculationMethod("CALENDAR_DAYS");
        payslip.setLopPerDayRate(z);
        payslip.setTotalWorkingDaysInPeriod(totalWorkingDays);
        payslip.setTotalCalendarDaysInPeriod(totalCalendarDays);
        payslip.setEmployeeWorkingDays(employeeWorkingDays);
        payslip.setBasicSalary(z);
        payslip.setHra(z);
        payslip.setDa(z);
        payslip.setMedicalAllowance(z);
        payslip.setConvenienceAllowance(z);
        payslip.setSpecialAllowance(z);
        payslip.setPerformanceAllowance(z);
        payslip.setArrears(z);
        payslip.setBonus(z);
        payslip.setOtherAllowances(z);
        payslip.setGrossSalary(z);
        payslip.setPf(z);
        payslip.setEsi(z);
        payslip.setProfessionalTax(z);
        payslip.setTds(z);
        payslip.setLop(z);
        payslip.setTotalDeductions(z);
        payslip.setNetSalary(z);
        payslip.setStatus("Invalid - No Salary Configured");
        return payslipRepository.save(payslip);
    }

    // ─── Earnings Helpers ─────────────────────────────────────────────────────

    /**
     * Loads active salary-component percentages from the DB.
     * Falls back to hardcoded defaults if the table is empty.
     * Keys: BASIC, HRA, CONV, MEDICAL (all uppercase, matches SalaryComponent.code)
     */
    private Map<String, Double> loadComponentPercentages() {
        return com.ofps.common.ConfigScope.memo("payroll.componentPct", this::readComponentPercentages);
    }

    private Map<String, Double> readComponentPercentages() {
        return salaryComponentRepository.findAll().stream()
                .filter(SalaryComponent::isActive)
                .collect(Collectors.toMap(
                        sc -> sc.getCode().toUpperCase(),
                        sc -> sc.getPercentage() != null
                                ? sc.getPercentage().doubleValue()
                                : 0.0,
                        (a, b) -> a));
    }

    /**
     * {@code base × pct%}, evaluated at full precision then stored at scale 2
     * (HALF_UP).
     */
    private BigDecimal pctOf(BigDecimal base, double pct) {
        return Money.of(Money.nz(base)
                .multiply(BigDecimal.valueOf(pct), Money.MC)
                .divide(Money.of("100"), Money.MC));
    }

    /**
     * The monthly gross the pay run works from for this employee, in whole rupees:
     * their Monthly Gross (annual CTC ÷ 12 only when
     * there is none). Zero when there is no pay on record. The Tax Declaration screen
     * measures its salary-based ceilings against this, so what
     * it says an employee may declare is judged on the same pay the pay run uses.
     */
    public BigDecimal monthlyGrossFor(Employee employee) {
        BigDecimal monthly = CompensationResolver.currentMonthlyGross(employee);
        return monthly.signum() <= 0 ? Money.zero() : Money.wholeRupee(monthly);
    }

    /** {@link #monthlyGrossFor} × 12; zero when there is no pay on record. */
    public BigDecimal annualGrossFor(Employee employee) {
        return monthlyGrossFor(employee).multiply(BigDecimal.valueOf(12));
    }

    /**
     * The annual basic salary the pay run works out for this employee - what the
     * tax engine measures employer NPS against - from
     * the same inputs: {@link #monthlyGrossFor the monthly gross} and the
     * configured BASIC share of it (40% unless the salary
     * structure says otherwise). Zero when there is no pay on record.
     */
    public BigDecimal annualBasicFor(Employee employee) {
        BigDecimal monthly = monthlyGrossFor(employee);
        if (monthly.signum() <= 0)
            return Money.zero();
        BigDecimal basic = pctOf(monthly, loadComponentPercentages().getOrDefault("BASIC", 40.0));
        return basic.multiply(BigDecimal.valueOf(12));
    }

    // ─── Deduction Components ─────────────────────────────────────────────────

    /**
     * Provident Fund (employee share) — REDESIGN.md §3.2: PF = min(12% × Basic,
     * ₹1,800).
     * <p>
     * Implemented as 12% × (Basic + DA) with the PF-eligible wage capped at the
     * statutory ₹15,000 base when {@code pf_apply_statutory_ceiling} is TRUE —
     * which is
     * the company-policy default. DA is part of the base even though it is
     * currently 0.
     */
    public BigDecimal calculatePF(BigDecimal basic, BigDecimal da, boolean applyStatutoryCeiling) {
        BigDecimal pfBase = Money.add(basic, da);
        if (applyStatutoryCeiling && pfBase.compareTo(Money.of(15000)) > 0) {
            pfBase = Money.of(15000);
        }
        // PF → nearest rupee (HALF_UP)
        return Money.nearestRupee(pfBase.multiply(new BigDecimal("0.12"), Money.MC));
    }

    /**
     * The employee's declaration for the year; inside a ConfigScope it is read once
     * (see {@link #preloadTaxDeclarations}).
     */
    private TaxDeclaration declarationFor(String employeeId, String financialYear) {
        return com.ofps.common.ConfigScope.memo("taxDecl." + financialYear + "." + employeeId,
                () -> taxDeclarationRepository.findByEmployeeIdAndFinancialYear(employeeId, financialYear)
                        .orElse(null));
    }

    /**
     * Load the tax declarations of a whole batch of employees in ONE query, so
     * computing a run (or a forecast)
     * does not query once per employee. Only does anything inside a
     * {@link com.ofps.common.ConfigScope}.
     */
    public void preloadTaxDeclarations(java.util.Collection<String> employeeIds, int monthNumber, int year) {
        if (!com.ofps.common.ConfigScope.active() || employeeIds == null || employeeIds.isEmpty())
            return;
        String fy = getFinancialYear(monthNumber, year);
        Map<String, TaxDeclaration> found = new java.util.HashMap<>();
        for (TaxDeclaration d : taxDeclarationRepository.findByFinancialYearAndEmployeeIdIn(fy, employeeIds)) {
            if (d.getEmployeeId() != null)
                found.putIfAbsent(d.getEmployeeId(), d);
        }
        for (String id : employeeIds) {
            TaxDeclaration d = found.get(id); // null (no declaration) is remembered too
            com.ofps.common.ConfigScope.memo("taxDecl." + fy + "." + id, () -> d);
        }
    }

    /**
     * The company settings row, read once per request/payroll computation instead
     * of once per flag per employee.
     */
    private java.util.Optional<com.ofps.model.CompanySettings> firstSettingsRow() {
        return com.ofps.common.ConfigScope.memo("payroll.settings.first",
                () -> companySettingsRepository.findAll().stream().findFirst());
    }

    /**
     * Reads the {@code pf_apply_statutory_ceiling} flag (default TRUE — REDESIGN.md
     * §3.2) from settings.
     */
    public boolean isPfStatutoryCeilingEnabled() {
        return firstSettingsRow()
                .map(s -> Boolean.TRUE.equals(s.getPfApplyStatutoryCeiling()))
                .orElse(true);
    }

    public boolean isPfDuringProbationEnabled() {
        return firstSettingsRow()
                .map(s -> Boolean.TRUE.equals(s.getPfDuringProbation()))
                .orElse(false);
    }

    /**
     * Reads {@code pf_for_interns} (default FALSE — Settings › Attendance ›
     * Probation Policy).
     */
    public boolean isPfForInternsEnabled() {
        return firstSettingsRow()
                .map(s -> Boolean.TRUE.equals(s.getPfForInterns()))
                .orElse(false);
    }

    /**
     * PF applies to an Intern only when the company has opted interns in; every
     * other employment type is unaffected.
     * Who counts as an intern is {@link com.ofps.common.EmployeeStatuses#isIntern}:
     * the employment type, and for the
     * default "Full-Time" (or none) the designation, so an employee titled "Intern"
     * is not charged PF just because
     * their type was never changed from the default (BuG-003).
     */
    public boolean isPfApplicable(Employee employee) {
        String designation = employee.getDesignation() != null ? employee.getDesignation() : employee.getRole();
        return !com.ofps.common.EmployeeStatuses.isIntern(employee.getEmploymentType(), designation)
                || isPfForInternsEnabled();
    }

    /**
     * Whether PF applies to an employee for a specific pay period.
     * Evaluates both employment-type / intern policy and probation policy.
     */
    public boolean isPfDeductible(Employee employee, int monthNumber, int year) {
        if (employee == null)
            return false;
        return isPfApplicable(employee) && (!inProbation(employee, monthNumber, year) || isPfDuringProbationEnabled());
    }

    /**
     * Whether a pay month falls in someone's probation, for the PF and PT policy. The end date decides: a person whose
     * confirmation still waits for HR stays on the Probation status past it, and their deductions must not wait with it.
     * The status decides only when no end date is recorded.
     */
    private static boolean inProbation(Employee employee, int monthNumber, int year) {
        java.time.LocalDate end = employee.getProbationEndDate();
        if (end != null) return !end.isBefore(java.time.LocalDate.of(year, monthNumber, 1));
        return "Probation".equalsIgnoreCase(employee.getStatus());
    }

    /**
     * Reads {@code pt_during_probation} (default TRUE — Settings › Attendance ›
     * Probation Policy).
     */
    public boolean isPtDuringProbationEnabled() {
        return firstSettingsRow()
                .map(s -> !Boolean.FALSE.equals(s.getPtDuringProbation()))
                .orElse(true);
    }

    /**
     * ESI is ₹0 by company policy (company_settings.esi_enabled = false by default
     * —
     * REDESIGN.md §3.2). The ≤₹21,000 threshold logic is kept for when the policy
     * flag
     * is ever enabled. Payslips still show the ESI row with ₹0.00.
     */
    public BigDecimal calculateESI(BigDecimal grossSalary) {
        return calculateESI(grossSalary, isEsiEnabled());
    }

    /**
     * Pure variant for tests: 0.75% of gross when gross ≤ ₹21,000 (round UP), gated
     * by the policy flag.
     */
    public BigDecimal calculateESI(BigDecimal grossSalary, boolean esiEnabled) {
        if (!esiEnabled)
            return Money.zero();
        BigDecimal gross = Money.nz(grossSalary);
        if (gross.compareTo(Money.of(21000)) <= 0) {
            // ESI → round UP to next rupee (CEILING)
            return Money.ceilRupee(gross.multiply(new BigDecimal("0.0075"), Money.MC));
        }
        return Money.zero();
    }

    /**
     * ESI (employer share) — informational only, never subtracted from gross/net.
     * Gated
     * by the same policy flag as the employee share (₹0 while ESI is disabled by
     * company
     * policy — REDESIGN.md §3.2); rate is 3.25% of gross per the Settings statutory
     * reference, vs. the employee's 0.75%.
     */
    public BigDecimal calculateEmployerEsi(BigDecimal grossSalary) {
        return calculateEmployerEsi(grossSalary, isEsiEnabled());
    }

    /** Pure variant for tests. */
    public BigDecimal calculateEmployerEsi(BigDecimal grossSalary, boolean esiEnabled) {
        if (!esiEnabled)
            return Money.zero();
        BigDecimal gross = Money.nz(grossSalary);
        if (gross.compareTo(Money.of(21000)) <= 0) {
            return Money.ceilRupee(gross.multiply(new BigDecimal("0.0325"), Money.MC));
        }
        return Money.zero();
    }

    private boolean isEsiEnabled() {
        try {
            if (companySettingsRepository == null)
                return false;
            return com.ofps.common.ConfigScope.memo("payroll.settings.latest",
                    () -> companySettingsRepository.findFirstByOrderByIdDesc())
                    .map(s -> Boolean.TRUE.equals(s.getEsiEnabled()))
                    .orElse(false);
        } catch (Exception e) {
            return false; // zero by policy unless explicitly enabled
        }
    }

    /**
     * Professional Tax — slab value from pt_slabs (already whole rupees), computed
     * on gross.
     */
    public BigDecimal calculateProfessionalTax(BigDecimal grossSalary) {
        BigDecimal gross = Money.nz(grossSalary);
        BigDecimal pt = ptSlabService.computePtForSalary(gross);
        if (pt != null && pt.compareTo(BigDecimal.ZERO) > 0) {
            return Money.of(pt);
        }
        // Hardcoded fallback (AP state 2025-26)
        if (gross.compareTo(Money.of(15000)) <= 0)
            return Money.zero();
        if (gross.compareTo(Money.of(20000)) <= 0)
            return Money.of(150);
        return Money.of(200);
    }

    /**
     * Loss of Pay — the single, authoritative formula (REDESIGN.md §3.3):
     * {@code LOP = gross ÷ divisor × lop days}, at scale 2 (HALF_UP).
     * The divisor is always the attendance cycle span (prev month 21st →
     * this month 20th), via {@link com.ofps.service.calc.LopCalculator#divisor}.
     * Callers must not hardcode a divisor.
     */
    public BigDecimal calculateLop(BigDecimal gross, int lopDivisor, BigDecimal lopDays) {
        return Money.lop(gross, lopDivisor, lopDays);
    }

    /**
     * Net = gross − totalDeductions, at scale 2. There is NO independent
     * whole-rupee
     * rounding — net inherits exactly the paise of its inputs, so the payslip
     * reconciles
     * by construction (gross − deductions == net to the paise). Negative nets clamp
     * to 0.
     */
    public BigDecimal calculateNetSalary(BigDecimal totalEarnings, BigDecimal totalDeductions) {
        BigDecimal net = Money.sub(totalEarnings, totalDeductions);
        return net.signum() < 0 ? Money.zero() : net;
    }

    // ─── Single payroll engine ────────────────────────────────────────────────

    /**
     * Earnings split + ALL statutory deductions for one employee, in ONE place.
     * Both payroll entry points delegate here so they can never diverge:
     * • {@link #generatePayslipForEmployee} (AdminPayrollRun path), and
     * • {@code PayrollComputationService.computeRecord} (8-step wizard "Run").
     *
     * @param componentGross gross used to split earnings (pro-rata gross for
     *                       joiners)
     * @param lopGross       FULL monthly gross used for the LOP per-day rate
     */
    public CoreComputation computeCore(Employee employee,
            BigDecimal componentGross,
            BigDecimal lopGross,
            BigDecimal lopDays,
            int monthCalendarDays,
            int monthNumber,
            int year) {
        return computeCore(employee, componentGross, lopGross, lopDays, null, monthCalendarDays, monthNumber, year);
    }

    /**
     * Same engine, for an employee who joined or left part-way through the pay
     * cycle.
     *
     * @param employedDays calendar days of the cycle the employee is on the payroll
     *                     ({@code null} = the whole
     *                     cycle). The earnings are cut to
     *                     {@code employedDays ÷ LOP divisor} of
     *                     {@code componentGross}, so a day before joining or after
     *                     leaving is worth exactly what
     *                     a loss-of-pay day costs. The LOP rate and the tax
     *                     projection still use the FULL monthly
     *                     gross. Callers that already pro-rate
     *                     {@code componentGross} themselves (the legacy
     *                     payslip path) pass {@code null}.
     */
    public CoreComputation computeCore(Employee employee,
            BigDecimal componentGross,
            BigDecimal lopGross,
            BigDecimal lopDays,
            Integer employedDays,
            int monthCalendarDays,
            int monthNumber,
            int year) {
        Map<String, Double> compPct = loadComponentPercentages();

        // LOP divisor is always CALENDAR_DAYS (REDESIGN.md §3.3) — as of 2026-09-02
        // that formula name resolves
        // to the attendance CYCLE span (prev month 21st → this month 20th), not the pay
        // month's own calendar
        // length; see LopCalculator's class javadoc for the full history. The
        // joiner/leaver pro-rata below uses
        // the SAME divisor, so a day not employed and a LOP day are always worth the
        // same.
        // Null calculator (bare instance in unit tests) falls back to
        // monthCalendarDays.
        String lopFormula = lopCalculator != null
                ? lopCalculator.configuredFormula()
                : com.ofps.service.calc.LopCalculator.CALENDAR_DAYS;
        int lopDivisor = lopCalculator != null
                ? lopCalculator.divisor(lopFormula, monthNumber, year)
                : monthCalendarDays;
        if (lopDivisor <= 0)
            lopDivisor = monthCalendarDays; // safety net

        // Whole-rupee payslip: the gross and every earning line are whole rupees
        // (special is the balancing
        // figure, so the lines still add up to the gross exactly).
        componentGross = Money.wholeRupee(componentGross);
        lopGross = Money.wholeRupee(lopGross);
        BigDecimal fullMonthGross = lopGross;
        if (employedDays != null && employedDays < lopDivisor) {
            componentGross = Money.wholeRupee(componentGross
                    .multiply(BigDecimal.valueOf(Math.max(employedDays, 0)), Money.MC)
                    .divide(BigDecimal.valueOf(lopDivisor), Money.MC));
        }

        BigDecimal basic = Money.wholeRupee(pctOf(componentGross, compPct.getOrDefault("BASIC", 40.0)));
        BigDecimal hra = Money.wholeRupee(pctOf(componentGross, compPct.getOrDefault("HRA", 20.0)));
        BigDecimal conv = Money.wholeRupee(pctOf(componentGross, compPct.getOrDefault("CONV", 11.25)));
        BigDecimal medical = Money.wholeRupee(pctOf(componentGross, compPct.getOrDefault("MEDICAL", 6.25)));
        BigDecimal da = Money.zero(); // DA is in the PF base but not yet a configured component
        // Special allowance is the balancing figure so the components sum back to gross
        // exactly.
        BigDecimal special = Money.sub(componentGross,
                Money.add(Money.add(basic, hra), Money.add(conv, medical)));
        BigDecimal grossEarnings = Money.add(
                Money.add(Money.add(basic, hra), Money.add(conv, medical)),
                Money.add(da, special));

        BigDecimal pf;
        boolean isProbation = inProbation(employee, monthNumber, year);
        if (!isPfDeductible(employee, monthNumber, year)) {
            pf = Money.zero();
        } else {
            pf = calculatePF(basic, da, isPfStatutoryCeilingEnabled());
        }
        BigDecimal esi = calculateESI(grossEarnings);
        BigDecimal pt = (isProbation && !isPtDuringProbationEnabled())
                ? Money.zero()
                : calculateProfessionalTax(grossEarnings);

        BigDecimal lop = calculateLop(lopGross, lopDivisor, lopDays);

        String regime = employee.getTaxRegime() != null ? employee.getTaxRegime() : "NEW_REGIME";
        String financialYear = getFinancialYear(monthNumber, year);
        TaxDeclaration declaration = declarationFor(employee.getEmployeeId(), financialYear);

        // Project annual income using full monthly gross (lopGross) rather than
        // pro-rated (grossEarnings).
        BigDecimal fullBasic = pctOf(lopGross, compPct.getOrDefault("BASIC", 40.0));
        BigDecimal fullHra = pctOf(lopGross, compPct.getOrDefault("HRA", 20.0));

        TaxCalculationResult taxResult = taxCalculationService.calculate(
                lopGross.multiply(BigDecimal.valueOf(12)).doubleValue(), regime, declaration,
                fullBasic.multiply(BigDecimal.valueOf(12)).doubleValue(),
                fullHra.multiply(BigDecimal.valueOf(12)).doubleValue());
        // TDS → nearest rupee (TaxCalculationService already returns whole rupees)
        BigDecimal tds = Money.nearestRupee(taxResult.getMonthlyTds());

        CoreComputation c = new CoreComputation();
        c.basic = basic;
        c.hra = hra;
        c.conveyance = conv;
        c.medical = medical;
        c.da = da;
        c.specialAllowance = special;
        c.grossEarnings = grossEarnings;
        c.fullMonthGross = fullMonthGross;
        c.pf = pf;
        c.esi = esi;
        c.professionalTax = pt;
        c.tds = tds;
        c.lop = lop;
        c.statutoryDeductions = Money.add(Money.add(Money.add(pf, esi), Money.add(pt, lop)), tds);
        c.taxResult = taxResult;
        c.lopFormula = lopFormula;
        c.lopDivisor = lopDivisor;
        return c;
    }

    /** Immutable bundle of one employee's computed line items (statutory only). */
    public static class CoreComputation {
        public BigDecimal basic, hra, conveyance, medical, da, specialAllowance, grossEarnings;
        /** The whole month's gross, before any joining or leaving cut. */
        public BigDecimal fullMonthGross;
        public BigDecimal pf, esi, professionalTax, tds, lop, statutoryDeductions;
        public TaxCalculationResult taxResult;
        public String lopFormula;
        public int lopDivisor;
        // CTC-cascade outputs (Indian standard): employer-side amounts that, with the
        // monthly gross, reconstruct the CTC. null on the legacy gross-split path.
        public BigDecimal employerPf, employerEsi, monthlyCtc, monthlyGross;
    }

    /**
     * Wizard-engine wrapper around {@link #computeCore} — the fixed %-of-gross
     * split
     * (REDESIGN.md §3.1: Basic 40% / HRA 20% / Conv 11.25% / Medical 6.25% /
     * Special
     * balancing, all of monthly gross) — so the 8-step wizard "Run" path
     * ({@code PayrollComputationService.computeRecord}) and the AdminPayrollRun
     * path
     * ({@link #generatePayslipForEmployee}) can never diverge.
     * <p>
     * Previously this method treated the stored figure as an employer-inclusive CTC
     * and
     * carved out Employer PF + a fabricated gratuity accrual before splitting, with
     * HRA/Conveyance/Medical as %-of-Basic instead of %-of-gross — a second,
     * different
     * engine (QA bug RUN-012: PF/PT/TDS/HRA didn't match the configured salary
     * structure).
     * In fact the employee master's {@code annualCtc} is captured as
     * {@code monthlyGross × 12} (see AddEmployeeWizard — "Auto-calculated (12×
     * gross)"),
     * never an employer-inclusive CTC, so {@code monthlyCtc} here already IS the
     * monthly
     * gross. Employer PF is kept as an informational-only output (never subtracted
     * from
     * gross/net — nothing downstream persists or displays it). Gratuity is not part
     * of
     * Ory Folks' CTC structure at all (confirmed against the actual company salary
     * structure: CTC = Total Salary + Health Insurance + PF, no gratuity line) —
     * the old
     * 4.81%-of-Basic gratuity accrual was a fabricated component that existed only
     * to be
     * wrongly subtracted from CTC by the retired engine above; removed rather than
     * kept
     * informational-only, since it doesn't correspond to anything real.
     */
    public CoreComputation computeCoreFromCtc(Employee employee,
            BigDecimal monthlyCtc,
            BigDecimal lopDays,
            int monthCalendarDays,
            int monthNumber,
            int year) {
        return computeCoreFromCtc(employee, monthlyCtc, lopDays, null, monthCalendarDays, monthNumber, year);
    }

    /**
     * Same as above for an employee who joined or left part-way through the cycle:
     * {@code employedDays} is how
     * many days of the cycle they are on the payroll ({@code null} = all of it);
     * see
     * {@link #computeCore(Employee, BigDecimal, BigDecimal, BigDecimal, Integer, int, int, int)}.
     */
    public CoreComputation computeCoreFromCtc(Employee employee,
            BigDecimal monthlyCtc,
            BigDecimal lopDays,
            Integer employedDays,
            int monthCalendarDays,
            int monthNumber,
            int year) {
        CoreComputation c = computeCore(employee, monthlyCtc, monthlyCtc, lopDays, employedDays,
                monthCalendarDays, monthNumber, year);
        c.employerPf = (c.pf != null && c.pf.signum() > 0 && isPfDeductible(employee, monthNumber, year))
                ? calculatePF(c.basic, c.da, isPfStatutoryCeilingEnabled())
                : Money.zero();
        c.employerEsi = calculateEmployerEsi(c.grossEarnings);
        c.monthlyCtc = monthlyCtc;
        c.monthlyGross = c.grossEarnings;
        return c;
    }

    /**
     * How many days of the pay cycle for {@code (monthNumber, year)} the employee
     * is on the payroll, or
     * {@code null} when it is the whole cycle. For callers that have no payroll run
     * (the forecast); a run's own
     * cycle dates go to {@link com.ofps.common.EmploymentWindow#partialDays}
     * directly.
     */
    public Integer employedDaysInCycle(Employee employee, int monthNumber, int year) {
        if (payPeriodCalculator == null)
            return null;
        return com.ofps.common.EmploymentWindow.partialDays(employee,
                payPeriodCalculator.getPayPeriodStart(monthNumber, year),
                payPeriodCalculator.getPayPeriodEnd(monthNumber, year));
    }

    // ── Run-attendance lookup ─────────────────────────────────────────────────

    /**
     * LOP days from the FSM run's locked attendance for (month, year), or null when
     * no locked run attendance exists (legacy AdminPayrollRun path / unit tests).
     * Only runs at/after ATTENDANCE_LOCKED count — DRAFT attendance is still
     * editable
     * and must not leak into payslips.
     */
    private Double resolveRunLopDays(String employeeId, String monthName, int year) {
        if (payrollRunRepository == null || payrollAttendanceRecordRepository == null)
            return null;
        try {
            return payrollRunRepository
                    .findFirstByMonthAndYearOrderByCreatedAtDesc(monthName, year)
                    .filter(run -> run.getStatus() != null
                            && run.getStatus().ordinal() >= com.ofps.model.PayrollRunStatus.ATTENDANCE_LOCKED.ordinal())
                    .flatMap(run -> payrollAttendanceRecordRepository
                            .findByRunIdAndEmployeeId(run.getId(), employeeId))
                    .filter(rec -> !rec.isDeleted() && rec.getLopDays() != null)
                    .map(rec -> rec.getLopDays().doubleValue())
                    .orElse(null);
        } catch (Exception e) {
            return null; // never block payslip generation on the lookup
        }
    }

    // ── Financial Year helper ─────────────────────────────────────────────────

    public String getFinancialYear(int monthNumber, int year) {
        if (monthNumber >= 4) { // Apr–Dec
            return year + "-" + String.valueOf(year + 1).substring(2);
        }
        return (year - 1) + "-" + String.valueOf(year).substring(2); // Jan–Mar
    }
}
