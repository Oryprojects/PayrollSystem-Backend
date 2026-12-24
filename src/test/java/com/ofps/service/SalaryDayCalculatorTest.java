package com.ofps.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pay date = LAST WORKING DAY (Mon–Fri) of the pay month, stepping backwards
 * over weekends and company holidays (REDESIGN.md §3.4).
 *
 * Pure — uses the explicit-holiday overload, no Spring/DB.
 */
class SalaryDayCalculatorTest {

    private final SalaryDayCalculator calc = new SalaryDayCalculator();

    @Test
    @DisplayName("Month ending on a weekday: pay date is the calendar last day")
    void monthEndingOnWeekday() {
        // 30 Jun 2026 is a Tuesday
        assertThat(calc.calculateSalaryDay(6, 2026, List.of()))
                .isEqualTo(LocalDate.of(2026, 6, 30));
    }

    @Test
    @DisplayName("Month ending on a weekend: steps back to Friday (May 2026 → Fri 29th)")
    void monthEndingOnWeekend() {
        // 31 May 2026 is a Sunday, 30th a Saturday → Fri 29 May
        assertThat(calc.calculateSalaryDay(5, 2026, List.of()))
                .isEqualTo(LocalDate.of(2026, 5, 29));
        // 31 Jan 2027 is a Sunday → Fri 29 Jan
        assertThat(calc.calculateSalaryDay(1, 2027, List.of()))
                .isEqualTo(LocalDate.of(2027, 1, 29));
    }

    @Test
    @DisplayName("Company holiday on the last working day: steps back over it")
    void holidayOnLastWorkingDay() {
        // 30 Nov 2026 is a Monday; declared holiday → Fri 27 Nov
        assertThat(calc.calculateSalaryDay(11, 2026, List.of(LocalDate.of(2026, 11, 30))))
                .isEqualTo(LocalDate.of(2026, 11, 27));
    }

    @Test
    @DisplayName("Weekend + holiday combination: steps back over both")
    void weekendPlusHoliday() {
        // 31 May 2026 Sun, 30 Sat, holiday on Fri 29 → Thu 28 May
        assertThat(calc.calculateSalaryDay(5, 2026, List.of(LocalDate.of(2026, 5, 29))))
                .isEqualTo(LocalDate.of(2026, 5, 28));
    }

    @Test
    @DisplayName("Null holiday list is tolerated (treated as no holidays)")
    void nullHolidayList() {
        assertThat(calc.calculateSalaryDay(6, 2026, null))
                .isEqualTo(LocalDate.of(2026, 6, 30));
    }
}
