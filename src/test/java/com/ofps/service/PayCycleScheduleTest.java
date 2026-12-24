package com.ofps.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The three pay cycles a company can choose, and changing from one to another (owner, 2026-12-15). */
class PayCycleScheduleTest {

    private static final YearMonth JAN = YearMonth.of(2027, 1);

    @AfterEach
    void backToDefault() {
        PayPeriodCalculator.useSchedule(PayCycleSchedule.DEFAULT);
    }

    private static PayCycleSchedule of(Map<YearMonth, PayCycleRule> changes) {
        return new PayCycleSchedule(changes);
    }

    private static void assertCycle(PayCycleSchedule s, YearMonth month, String start, String end) {
        assertThat(s.start(month)).isEqualTo(LocalDate.parse(start));
        assertThat(s.end(month)).isEqualTo(LocalDate.parse(end));
    }

    @Test
    @DisplayName("Nothing chosen: the 21st to the 20th, as before")
    void defaultCycle() {
        assertCycle(PayCycleSchedule.DEFAULT, JAN, "2026-12-21", "2027-01-20");
        assertThat(PayPeriodCalculator.cycleSpanDays(1, 2027)).isEqualTo(31);
    }

    @Test
    @DisplayName("26th to 25th: the first month keeps the old start, so no day is lost; earlier months are unchanged")
    void toThe25th() {
        PayCycleSchedule s = of(Map.of(JAN, PayCycleRule.DAY_25));
        assertCycle(s, YearMonth.of(2026, 12), "2026-11-21", "2026-12-20");
        assertCycle(s, JAN, "2026-12-21", "2027-01-25");
        assertCycle(s, YearMonth.of(2027, 2), "2027-01-26", "2027-02-25");
    }

    @Test
    @DisplayName("Back to the 20th: a short first month, no day paid twice")
    void backToThe20th() {
        PayCycleSchedule s = of(Map.of(JAN, PayCycleRule.DAY_25, YearMonth.of(2027, 3), PayCycleRule.DAY_20));
        assertCycle(s, YearMonth.of(2027, 3), "2027-02-26", "2027-03-20");
    }

    @Test
    @DisplayName("Last working day: ends on it, and the next cycle starts the day after")
    void lastWorkingDay() {
        PayCycleSchedule s = of(Map.of(JAN, PayCycleRule.LAST_WORKING_DAY));
        assertCycle(s, JAN, "2026-12-21", "2027-01-29");                       // 30 and 31 January are a weekend
        assertCycle(s, YearMonth.of(2027, 2), "2027-01-30", "2027-02-26");
        assertCycle(s, YearMonth.of(2027, 4), "2027-04-01", "2027-04-30");     // March ends on a Wednesday
    }

    @Test
    @DisplayName("Whatever is chosen, cycles follow on without gap or overlap, and every start names its pay month")
    void contiguousAndReversible() {
        for (PayCycleRule first : PayCycleRule.values()) {
            for (PayCycleRule later : PayCycleRule.values()) {
                PayCycleSchedule s = of(Map.of(JAN, first, YearMonth.of(2027, 7), later));
                PayPeriodCalculator.useSchedule(s);
                for (YearMonth m = YearMonth.of(2026, 10); m.isBefore(YearMonth.of(2029, 1)); m = m.plusMonths(1)) {
                    assertThat(s.start(m.plusMonths(1))).isEqualTo(s.end(m).plusDays(1));
                    assertThat(s.start(m)).isBefore(s.end(m));
                    assertThat(PayPeriodCalculator.payMonthOfCycleStart(s.start(m))).isEqualTo(m);
                    assertThat(PayPeriodCalculator.shiftCycle(s.start(m), 1)).isEqualTo(s.start(m.plusMonths(1)));
                    assertThat(PayPeriodCalculator.payMonthContaining(s.start(m))).isEqualTo(m);
                    assertThat(PayPeriodCalculator.payMonthContaining(s.end(m))).isEqualTo(m);
                }
            }
        }
    }

    @Test
    @DisplayName("The first month after a change is longer, and its days (the LOP divisor) say so")
    void longFirstMonthSpan() {
        PayPeriodCalculator.useSchedule(of(Map.of(JAN, PayCycleRule.DAY_25)));
        assertThat(PayPeriodCalculator.cycleSpanDays(1, 2027)).isEqualTo(36);
        assertThat(PayPeriodCalculator.cycleSpanDays(12, 2026)).isEqualTo(30);
    }

    @Test
    @DisplayName("HR review is due that many working days after the cutoff; none means the cutoff day")
    void hrReviewDue() {
        PayPeriodCalculator c = new PayPeriodCalculator();
        // November 2026: the 20th is a Friday, so the review runs over the weekend
        assertThat(c.getHrReviewDueDate(11, 2026, 0)).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(c.getHrReviewDueDate(11, 2026, 1)).isEqualTo(LocalDate.of(2026, 11, 23));
        assertThat(c.getHrReviewDueDate(11, 2026, 2)).isEqualTo(LocalDate.of(2026, 11, 24));
    }
}
