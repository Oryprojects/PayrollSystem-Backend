package com.ofps.service.calc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link LopCalculator} — the SINGLE LOP entry point
 * (REDESIGN.md §3.3): {@code LOP = gross / divisor × lopDays}. The divisor is
 * the days in the attendance CYCLE — previous month's 21st through the pay
 * month's 20th, inclusive — which, arithmetically, always equals the
 * PREVIOUS calendar month's own day count. **Superseded 2026-09-02** by
 * explicit manager instruction, reversing the 2026-07-22 decision this class
 * previously documented (divisor = calendar days of the pay month itself).
 * WORKING_DAYS/FIXED_30 remain retired project-wide — only what CALENDAR_DAYS
 * computes changed.
 *
 * Pure methods — no Spring, no DB (repositories null).
 */
class LopCalculatorTest {

    private final LopCalculator calc = new LopCalculator(null, null);

    // ── CALENDAR_DAYS (the only formula) ────────────────────────────────────────

    @Test
    @DisplayName("divisor = days in the PREVIOUS month (Jan pay month -> Dec's 31, Feb pay month -> Jan's 31, Mar pay month -> Feb's 28/29)")
    void cycleDays_divisors() {
        assertThat(calc.divisor("CALENDAR_DAYS", 1, 2026)).isEqualTo(31);  // cycle Dec21'25-Jan20'26, Dec has 31
        assertThat(calc.divisor("CALENDAR_DAYS", 2, 2026)).isEqualTo(31);  // cycle Jan21-Feb20, Jan has 31
        assertThat(calc.divisor("CALENDAR_DAYS", 11, 2026)).isEqualTo(31); // cycle Oct21-Nov20, Oct has 31
        assertThat(calc.divisor("CALENDAR_DAYS", 3, 2026)).isEqualTo(28);  // cycle Feb21-Mar20, non-leap Feb
        assertThat(calc.divisor("CALENDAR_DAYS", 3, 2028)).isEqualTo(29); // cycle Feb21-Mar20, leap Feb 2028
    }

    @Test
    @DisplayName("golden values: gross / cycleDays × lopDays, whole rupee")
    void cycleDays_goldenNumbers() {
        assertThat(calc.calculate(900_000, 1, "CALENDAR_DAYS", 1, 2026)).isEqualTo(29_032.0); // /31 (Dec'25)
        assertThat(calc.calculate(900_000, 2, "CALENDAR_DAYS", 11, 2026)).isEqualTo(58_065.0); // /31 (Oct'26)
        assertThat(calc.calculate(50_000, 1, "CALENDAR_DAYS", 2, 2026)).isEqualTo(1_613.0);   // /31 (Jan'26)
        assertThat(calc.calculate(75_000, 0.5, "CALENDAR_DAYS", 1, 2026)).isEqualTo(1_210.0); // half-day, /31 (Dec'25)
    }

    // ── QA bug B2: gross ₹71,757, 2 LOP days. Reported actual was ₹6,239.74
    //    (= 71757/23×2, the retired WORKING_DAYS divisor) instead of the
    //    correct calendar-days figure. Originally pinned against the 30-day
    //    pay-month-length divisor (Nov 2026 has 30 days); updated 2026-09-02
    //    for the cycle-days divisor (Nov 2026's cycle divisor is Oct's 31
    //    days), still proving the retired WORKING_DAYS figure can't reappear. ──
    @Test
    @DisplayName("B2: ₹71,757 gross / 2 LOP days / cycle-days divisor != the retired WORKING_DAYS ₹6,239.74")
    void b2_regressionGoldenCase() {
        assertThat(calc.divisor("CALENDAR_DAYS", 11, 2026)).isEqualTo(31); // Nov 2026 cycle divisor = Oct's 31 days
        double lop = calc.calculate(71_757, 2, "CALENDAR_DAYS", 11, 2026);
        assertThat(lop).isEqualTo(4_629.0);
        assertThat(lop).isNotEqualTo(6_239.74); // the old WORKING_DAYS-divisor (23) result
    }

    // ── BUG-008 (owner confirmation 2026-10-01): the divisor is the cycle span, which always equals the
    //    number of days in the PREVIOUS month. May pay run -> Apr 21 .. May 20 -> April's 30 days, NOT May's 31.
    @Test
    @DisplayName("BUG-008: May 2026 pay month divides by April's 30 days (cycle Apr21-May20), not May's 31")
    void may2026_usesAprilsThirtyDays() {
        assertThat(calc.divisor("CALENDAR_DAYS", 5, 2026)).isEqualTo(30);
        // Thanusha's gross 71,757 x 2 LOP days: /30 = 4,783.80 -> 4,784 whole rupee (the migration-seeded 4,629 used /31)
        assertThat(calc.calculate(71_757, 2, "CALENDAR_DAYS", 5, 2026)).isEqualTo(4_784.0);
        assertThat(calc.calculate(71_757, 2, "CALENDAR_DAYS", 5, 2026)).isNotEqualTo(4_629.48);
    }

    @Test
    @DisplayName("BUG-008: Jan-Aug 2026 divisors are the previous month's length: 31, 31, 28, 31, 30, 31, 30, 31")
    void jan_to_aug_2026_divisors() {
        int[] expected = {31, 31, 28, 31, 30, 31, 30, 31};
        for (int month = 1; month <= 8; month++) {
            assertThat(calc.divisor("CALENDAR_DAYS", month, 2026))
                    .as("pay month %d/2026", month).isEqualTo(expected[month - 1]);
        }
    }

    @Test
    @DisplayName("For every pay month 2025-2030 the divisor equals the length of the previous month")
    void divisorIsAlwaysThePreviousMonthsLength() {
        for (int year = 2025; year <= 2030; year++) {
            for (int month = 1; month <= 12; month++) {
                int previous = java.time.YearMonth.of(year, month).minusMonths(1).lengthOfMonth();
                assertThat(calc.divisor("CALENDAR_DAYS", month, year))
                        .as("pay month %d/%d", month, year).isEqualTo(previous);
            }
        }
    }

    // ── Normalization / defaults ──────────────────────────────────────────────

    @Test
    @DisplayName("Any formula string (including retired WORKING_DAYS/FIXED_30) normalizes to CALENDAR_DAYS")
    void normalization_andDefault() {
        assertThat(calc.normalize(null)).isEqualTo("CALENDAR_DAYS");
        assertThat(calc.normalize("WORKING_DAYS")).isEqualTo("CALENDAR_DAYS");
        assertThat(calc.normalize("FIXED_30")).isEqualTo("CALENDAR_DAYS");
        assertThat(calc.normalize("SOMETHING_ELSE")).isEqualTo("CALENDAR_DAYS");
        assertThat(calc.configuredFormula()).isEqualTo("CALENDAR_DAYS"); // no settings repo
    }

    @Test
    @DisplayName("A formula param of WORKING_DAYS/FIXED_30 no longer changes the divisor")
    void formulaParamIsVestigial() {
        // Jan 2026 pay month's cycle divisor (Dec'25 = 31 days) — same regardless of what's passed.
        assertThat(calc.divisor("WORKING_DAYS", 1, 2026)).isEqualTo(31);
        assertThat(calc.divisor("FIXED_30", 1, 2026)).isEqualTo(31);
        assertThat(calc.divisor("CALENDAR_DAYS", 1, 2026)).isEqualTo(31);
    }

    // ── Guard clauses ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("LOP is zero for zero/negative lopDays, divisor or gross")
    void guardClauses() {
        assertThat(calc.compute(900_000, 0, 31)).isEqualTo(0.0);
        assertThat(calc.compute(900_000, -1, 31)).isEqualTo(0.0);
        assertThat(calc.compute(900_000, 2, 0)).isEqualTo(0.0);
        assertThat(calc.compute(900_000, 2, -5)).isEqualTo(0.0);
        assertThat(calc.compute(0, 2, 31)).isEqualTo(0.0);
    }
}
