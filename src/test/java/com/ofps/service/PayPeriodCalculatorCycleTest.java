package com.ofps.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The pay cycle is a fixed rule: it opens on the 21st of the month BEFORE the pay month and closes on the 20th of the pay month.
 * These are the lookups an increment needs: which cycle holds a date, and which pay month a cycle belongs to.
 */
class PayPeriodCalculatorCycleTest {

    private final PayPeriodCalculator calc = new PayPeriodCalculator();    // cycle arithmetic only: no repositories involved

    @Test
    @DisplayName("a date belongs to the cycle that opened on the 21st on or before it")
    void cycleContaining() {
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2026, 10, 20))).isEqualTo(LocalDate.of(2026, 9, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2026, 10, 21))).isEqualTo(LocalDate.of(2026, 10, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2026, 10, 31))).isEqualTo(LocalDate.of(2026, 10, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2026, 11, 1))).isEqualTo(LocalDate.of(2026, 10, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2026, 11, 20))).isEqualTo(LocalDate.of(2026, 10, 21));
    }

    @Test
    @DisplayName("across a year end, and in February")
    void yearEndAndFebruary() {
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2026, 12, 25))).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2027, 1, 5))).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2027, 1, 20))).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2027, 1, 21))).isEqualTo(LocalDate.of(2027, 1, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2027, 2, 20))).isEqualTo(LocalDate.of(2027, 1, 21));
        assertThat(calc.getPayPeriodStartContaining(LocalDate.of(2027, 3, 1))).isEqualTo(LocalDate.of(2027, 2, 21));
    }

    @Test
    @DisplayName("every date falls inside the cycle it is given, and cycles tile with no gap")
    void everyDateIsInsideItsCycle() {
        for (LocalDate d = LocalDate.of(2026, 1, 1); d.isBefore(LocalDate.of(2027, 3, 1)); d = d.plusDays(1)) {
            LocalDate start = calc.getPayPeriodStartContaining(d);
            YearMonth pm = PayPeriodCalculator.payMonthOfCycleStart(start);
            LocalDate end = calc.getPayPeriodEnd(pm.getMonthValue(), pm.getYear());
            assertThat(start).as("start for %s", d).isEqualTo(calc.getPayPeriodStart(pm.getMonthValue(), pm.getYear()));
            assertThat(d).as("%s inside %s..%s", d, start, end).isBetween(start, end);
        }
    }

    @Test
    @DisplayName("the pay month of a cycle is the month AFTER the one it opens in")
    void payMonthOfCycleStart() {
        assertThat(PayPeriodCalculator.payMonthOfCycleStart(LocalDate.of(2026, 10, 21))).isEqualTo(YearMonth.of(2026, 11));
        assertThat(PayPeriodCalculator.payMonthOfCycleStart(LocalDate.of(2026, 12, 21))).isEqualTo(YearMonth.of(2027, 1));
        assertThat(PayPeriodCalculator.payMonthOfCycleStart(LocalDate.of(2027, 1, 21))).isEqualTo(YearMonth.of(2027, 2));
    }

    @Test
    @DisplayName("the label is the one a pay run carries")
    void label() {
        assertThat(PayPeriodCalculator.payMonthLabel(LocalDate.of(2026, 10, 21))).isEqualTo("NOV 2026");
        assertThat(PayPeriodCalculator.payMonthLabel(LocalDate.of(2026, 12, 21))).isEqualTo("JAN 2027");
        assertThat(PayPeriodCalculator.payMonthLabel(LocalDate.of(2026, 7, 21))).isEqualTo("AUG 2026");
    }
}
