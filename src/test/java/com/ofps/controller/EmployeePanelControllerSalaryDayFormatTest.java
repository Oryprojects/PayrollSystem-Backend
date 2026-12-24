package com.ofps.controller;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Employee dashboard's "Next Salary Day" card printed "31 Dec 2027" for a pay date of 31 Dec 2026.
 * The format pattern used upper-case {@code YYYY}, the week-based year, which belongs to the following year for the
 * last days of December (and to the previous year for the first days of January). These tests pin the calendar year.
 */
class EmployeePanelControllerSalaryDayFormatTest {

    private Locale original;

    @BeforeEach
    void remember() {
        original = Locale.getDefault();
    }

    @AfterEach
    void restore() {
        Locale.setDefault(original);
    }

    @Test
    @DisplayName("31 December keeps its own year, not the week-based year of the next one")
    void lastDayOfYearKeepsItsYear() {
        assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2026, 12, 31))).isEqualTo("31 Dec 2026");
    }

    @Test
    @DisplayName("the days around a year end, in several years, all print the calendar year")
    void daysAroundYearEnd() {
        assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2024, 12, 30))).isEqualTo("30 Dec 2024");
        assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2025, 12, 29))).isEqualTo("29 Dec 2025");
        assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2026, 12, 28))).isEqualTo("28 Dec 2026");
        assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2027, 1, 1))).isEqualTo("01 Jan 2027");
        assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2021, 1, 3))).isEqualTo("03 Jan 2021");
    }

    @Test
    @DisplayName("an ordinary month end is unchanged")
    void ordinaryMonthEnd() {
        assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2026, 11, 30))).isEqualTo("30 Nov 2026");
        assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2026, 10, 30))).isEqualTo("30 Oct 2026");
    }

    @Test
    @DisplayName("the result does not depend on the server's default locale (week rules and month names differ by locale)")
    void sameInEveryDefaultLocale() {
        for (Locale l : new Locale[] {Locale.US, Locale.UK, Locale.FRANCE, Locale.GERMANY, new Locale("en", "IN")}) {
            Locale.setDefault(l);
            assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2026, 12, 31)))
                    .as("default locale %s", l).isEqualTo("31 Dec 2026");
            assertThat(EmployeePanelController.formatSalaryDay(LocalDate.of(2025, 12, 29)))
                    .as("default locale %s", l).isEqualTo("29 Dec 2025");
        }
    }

    @Test
    @DisplayName("a payroll run's month, as the dashboard reads it to know which months were paid: a name, a short name, or nothing")
    void monthOfARun() {
        assertThat(EmployeePanelController.monthOf("September")).isEqualTo(9);
        assertThat(EmployeePanelController.monthOf("SEP")).isEqualTo(9);
        assertThat(EmployeePanelController.monthOf(" october ")).isEqualTo(10);
        assertThat(EmployeePanelController.monthOf("Jan")).isEqualTo(1);
        assertThat(EmployeePanelController.monthOf("Sept")).isEqualTo(0);
        assertThat(EmployeePanelController.monthOf("")).isEqualTo(0);
        assertThat(EmployeePanelController.monthOf(null)).isEqualTo(0);
    }
}
