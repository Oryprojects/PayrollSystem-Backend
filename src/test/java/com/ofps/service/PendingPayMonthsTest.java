package com.ofps.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/** The pay months payroll is behind on, which the employee dashboard names beside its "Next Salary Day". */
class PendingPayMonthsTest {

    /** Pay day = the last day of the pay month, as at this company. */
    private static final Function<YearMonth, LocalDate> LAST_DAY = YearMonth::atEndOfMonth;

    private static YearMonth ym(int year, int month) {
        return YearMonth.of(year, month);
    }

    @Test
    @DisplayName("September was the last paid month and it is 3 Dec: October and November are owed, December's pay day has not come")
    void octoberAndNovemberAreOwed() {
        List<YearMonth> owed = PendingPayMonths.of(Set.of(ym(2026, 8), ym(2026, 9)), LocalDate.of(2026, 12, 3), LAST_DAY);

        assertThat(owed).containsExactly(ym(2026, 10), ym(2026, 11));
    }

    @Test
    @DisplayName("payroll that is up to date, or whose next pay day has not come, owes nothing")
    void upToDate() {
        assertThat(PendingPayMonths.of(Set.of(ym(2026, 9)), LocalDate.of(2026, 10, 15), LAST_DAY)).isEmpty();
        assertThat(PendingPayMonths.of(Set.of(ym(2026, 11)), LocalDate.of(2026, 12, 3), LAST_DAY)).isEmpty();
    }

    @Test
    @DisplayName("on the pay day itself it is not late yet; the day after it is")
    void theDayOfAndTheDayAfter() {
        Set<YearMonth> paid = Set.of(ym(2026, 9));

        assertThat(PendingPayMonths.of(paid, LocalDate.of(2026, 10, 31), LAST_DAY)).isEmpty();
        assertThat(PendingPayMonths.of(paid, LocalDate.of(2026, 11, 1), LAST_DAY)).containsExactly(ym(2026, 10));
    }

    @Test
    @DisplayName("nothing paid at all means nothing to be behind from")
    void nothingEverPaid() {
        assertThat(PendingPayMonths.of(Set.of(), LocalDate.of(2026, 12, 3), LAST_DAY)).isEmpty();
        assertThat(PendingPayMonths.of(null, LocalDate.of(2026, 12, 3), LAST_DAY)).isEmpty();
    }

    @Test
    @DisplayName("a month before the latest paid one is not listed, even if it was skipped: it is not what is owed next")
    void earlierSkippedMonthIsNotListed() {
        List<YearMonth> owed = PendingPayMonths.of(Set.of(ym(2026, 7), ym(2026, 9)), LocalDate.of(2026, 12, 3), LAST_DAY);

        assertThat(owed).containsExactly(ym(2026, 10), ym(2026, 11));
    }

    @Test
    @DisplayName("it crosses a year end, and stops at twelve months")
    void yearEndAndTheLimit() {
        assertThat(PendingPayMonths.of(Set.of(ym(2026, 11)), LocalDate.of(2027, 2, 15), LAST_DAY))
                .containsExactly(ym(2026, 12), ym(2027, 1));
        assertThat(PendingPayMonths.of(Set.of(ym(2020, 1)), LocalDate.of(2026, 12, 3), LAST_DAY)).hasSize(12);
    }

    @Test
    @DisplayName("the label is the three letters of the month and the year")
    void label() {
        assertThat(PendingPayMonths.label(ym(2026, 10))).isEqualTo("OCT 2026");
        assertThat(PendingPayMonths.label(ym(2027, 1))).isEqualTo("JAN 2027");
    }
}
