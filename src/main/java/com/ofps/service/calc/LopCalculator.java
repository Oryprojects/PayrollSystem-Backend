package com.ofps.service.calc;

import com.ofps.repository.CompanyHolidayRepository;
import com.ofps.repository.CompanySettingsRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * The SINGLE authoritative LOP calculator (REDESIGN.md §3.3).
 *
 * <p>Formula: {@code LOP = gross / divisor × lopDays}, where the divisor is
 * the number of days in the attendance cycle — the **previous month's 21st
 * through the current (pay) month's 20th**, inclusive
 * ({@code company_settings.lop_formula = CALENDAR_DAYS}, the config value name
 * kept as-is; only what it computes changed). **Superseded 2026-09-02 by
 * explicit manager instruction**, reversing the 2026-07-22 decision that this
 * class previously documented (divisor = calendar days of the pay month
 * itself, e.g. `YearMonth.lengthOfMonth()`). Reason given: HR needs the full
 * ~10 extra days after the 20th to fill timesheets and check for LOP errors
 * before the run is finalized, so the divisor must track the actual
 * attendance/cycle window HR reviewed, not the pay month's own calendar
 * length. The earlier {@code WORKING_DAYS} / {@code FIXED_30} divisor options
 * remain retired project-wide; only the CALENDAR_DAYS formula itself changed
 * shape.
 *
 * <p>All other LOP implementations (PayrollComputationService.computeRecord,
 * PayrollService.generatePayslipForEmployee, the old PayrollService.calculateLOP)
 * have been replaced by calls to this class. Do not add another one.
 */
@Service
public class LopCalculator {

    public static final String CALENDAR_DAYS = "CALENDAR_DAYS";

    private final CompanySettingsRepository settingsRepository;
    private final CompanyHolidayRepository holidayRepository;

    public LopCalculator(CompanySettingsRepository settingsRepository,
                         CompanyHolidayRepository holidayRepository) {
        this.settingsRepository = settingsRepository;
        this.holidayRepository = holidayRepository;
    }

    // ── Formula resolution ────────────────────────────────────────────────────

    public String configuredFormula() {
        return CALENDAR_DAYS;
    }

    /** Map any unknown / blank / legacy value to CALENDAR_DAYS. */
    public String normalize(String formula) {
        return CALENDAR_DAYS;
    }

    // ── Divisor selection ─────────────────────────────────────────────────────

    /**
     * Divisor for the configured pay month — days in the attendance cycle that
     * feeds it, both ends included. On the default cycle, pay month August →
     * Jul 21–Aug 20 → 31 days and July → Jun 21–Jul 20 → 30 days.
     */
    public int divisor(String formula, int payMonth, int payYear) {
        return cycleSpanDays(payMonth, payYear);
    }

    /** Overload kept for callers that pass an explicit holiday list; unused now
     *  that the divisor is always the cycle span, but harmless to keep pure. */
    public int divisor(String formula, int payMonth, int payYear, List<LocalDate> holidays) {
        return cycleSpanDays(payMonth, payYear);
    }

    private int cycleSpanDays(int payMonth, int payYear) {
        return com.ofps.service.PayPeriodCalculator.cycleSpanDays(payMonth, payYear);
    }

    // ── LOP computation ───────────────────────────────────────────────────────

    /** LOP using the admin-configured formula. */
    public double calculate(double monthlyGross, double lopDays, int payMonth, int payYear) {
        return calculate(monthlyGross, lopDays, configuredFormula(), payMonth, payYear);
    }

    /** LOP using an explicit formula (resolved once per run for consistency). */
    public double calculate(double monthlyGross, double lopDays, String formula,
                            int payMonth, int payYear) {
        return compute(monthlyGross, lopDays, divisor(formula, payMonth, payYear));
    }

    /**
     * Pure core: {@code gross / divisor × lopDays} at scale 2 (HALF_UP), with guard
     * clauses. Delegates to {@link com.ofps.common.Money#lop} so this class and the
     * payroll engine share ONE rounding rule — a whole-rupee LOP here would diverge
     * from the payslip's 2dp figure (QA zero-tolerance criterion, test plan §7.2).
     */
    public double compute(double monthlyGross, double lopDays, int divisor) {
        if (lopDays <= 0 || divisor <= 0 || monthlyGross <= 0) return 0.0;
        return com.ofps.common.Money.lop(
                java.math.BigDecimal.valueOf(monthlyGross), divisor,
                java.math.BigDecimal.valueOf(lopDays)).doubleValue();
    }

    /** Per-day LOP rate for payslip transparency (0 when divisor invalid). */
    public double perDayRate(double monthlyGross, String formula, int payMonth, int payYear) {
        int div = divisor(formula, payMonth, payYear);
        if (div <= 0 || monthlyGross <= 0) return 0.0;
        return monthlyGross / div;
    }
}
