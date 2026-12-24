package com.ofps.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** BUG-004: months must be stored as "January"…"December"; imports used to keep the sheet's spelling. */
class CanonicalMonthNameTest {

    @Test
    @DisplayName("every accepted spelling maps to the canonical month name")
    void mapsAllSpellings() {
        assertThat(PayPeriodCalculator.canonicalMonthName("January")).isEqualTo("January");
        assertThat(PayPeriodCalculator.canonicalMonthName("JANUARY")).isEqualTo("January");
        assertThat(PayPeriodCalculator.canonicalMonthName("  january ")).isEqualTo("January");
        assertThat(PayPeriodCalculator.canonicalMonthName("Jan")).isEqualTo("January");
        assertThat(PayPeriodCalculator.canonicalMonthName("Sept")).isEqualTo("September");
        assertThat(PayPeriodCalculator.canonicalMonthName("5")).isEqualTo("May");
        assertThat(PayPeriodCalculator.canonicalMonthName("12")).isEqualTo("December");
    }

    @Test
    @DisplayName("non-months come back null so the import's own row error still fires")
    void rejectsNonMonths() {
        assertThat(PayPeriodCalculator.canonicalMonthName(null)).isNull();
        assertThat(PayPeriodCalculator.canonicalMonthName("")).isNull();
        assertThat(PayPeriodCalculator.canonicalMonthName("Ju")).isNull();
        assertThat(PayPeriodCalculator.canonicalMonthName("0")).isNull();
        assertThat(PayPeriodCalculator.canonicalMonthName("13")).isNull();
        assertThat(PayPeriodCalculator.canonicalMonthName("Smarch")).isNull();
    }
}
