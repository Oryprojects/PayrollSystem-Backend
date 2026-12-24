package com.ofps.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Row validation for the historical payslip Excel import. This importer used to
 * accept ANY numeric cell — a negative LOP, a 40-day month, a negative net pay —
 * and save it onto an employee-visible "Locked" payslip inside a PAID run
 * (same defect class as CALC-UI-001). Every out-of-range row must now be
 * reported as a row error and skipped, never saved.
 */
class PayrollImportValidationTest {

    private final PayrollImportController controller = new PayrollImportController();

    private static final Double[] NO_AMOUNTS = new Double[0];

    @Test
    @DisplayName("negative LOP days in a sheet row is rejected")
    void negativeLopRejected() {
        assertThat(controller.validateRow(30, 28, -1.0, NO_AMOUNTS))
                .isEqualTo("LOP days cannot be negative");
    }

    @Test
    @DisplayName("negative present/total days are rejected")
    void negativeDayCountsRejected() {
        assertThat(controller.validateRow(30, -2, 0.0, NO_AMOUNTS))
                .isEqualTo("Present days cannot be negative");
        assertThat(controller.validateRow(-30, 28, 0.0, NO_AMOUNTS))
                .isEqualTo("Total days cannot be negative");
    }

    @Test
    @DisplayName("a month whose cycle is longer than 31 days (first month after a change of cycle) allows its own length, no more")
    void longCycleAllowsItsOwnLength() {
        com.ofps.service.PayPeriodCalculator.useSchedule(new com.ofps.service.PayCycleSchedule(
                java.util.Map.of(java.time.YearMonth.of(2027, 1), com.ofps.service.PayCycleRule.DAY_25)));
        try {
            assertThat(PayrollImportController.maxDaysOf("January", 2027)).isEqualTo(36);
            assertThat(PayrollImportController.maxDaysOf("Feb", 2027)).isEqualTo(31);
            assertThat(controller.validateRow(36, 30, 0.0, NO_AMOUNTS, 36)).isNull();
            assertThat(controller.validateRow(37, 30, 0.0, NO_AMOUNTS, 36)).isEqualTo("Total days cannot exceed 36");
        } finally {
            com.ofps.service.PayPeriodCalculator.useSchedule(com.ofps.service.PayCycleSchedule.DEFAULT);
        }
    }

    @Test
    @DisplayName("day counts beyond a calendar month (e.g. 40) are rejected")
    void oversizedDayCountsRejected() {
        assertThat(controller.validateRow(40, 28, 0.0, NO_AMOUNTS))
                .isEqualTo("Total days cannot exceed 31");
        assertThat(controller.validateRow(31, 28, 45.0, NO_AMOUNTS))
                .isEqualTo("LOP days cannot exceed 31");
        assertThat(controller.validateRow(31, 99, 0.0, NO_AMOUNTS))
                .isEqualTo("Present days cannot exceed 31");
    }

    @Test
    @DisplayName("any negative amount column (net pay, gross, PF…) is rejected")
    void negativeAmountsRejected() {
        assertThat(controller.validateRow(30, 28, 0.0, new Double[] { 45000.0, -1.0 }))
                .isEqualTo("Amounts cannot be negative");
    }

    @Test
    @DisplayName("control: a normal row passes (null = no error)")
    void validRowPasses() {
        assertThat(controller.validateRow(31, 27, 2.0,
                new Double[] { 45000.0, 0.0, 1800.0, 70705.67 })).isNull();
        // blank cells arrive as nulls — still fine
        assertThat(controller.validateRow(null, null, null, new Double[] { null })).isNull();
    }
}
