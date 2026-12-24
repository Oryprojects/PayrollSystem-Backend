package com.ofps.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collections;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Which pay cycle rule each pay month follows. A change takes effect from a pay month and leaves every earlier month as it was.
 * A cycle starts the day after the previous month's cycle ended, so the first month under a new rule is longer or shorter and no
 * day is left out of pay or counted twice.
 */
public final class PayCycleSchedule {

    /** The 21st to the 20th for every month: what applies when nothing has been changed. */
    public static final PayCycleSchedule DEFAULT = new PayCycleSchedule(Map.of());

    private final NavigableMap<YearMonth, PayCycleRule> changes;

    public PayCycleSchedule(Map<YearMonth, PayCycleRule> changes) {
        this.changes = Collections.unmodifiableNavigableMap(new TreeMap<>(changes));
    }

    public PayCycleRule ruleFor(YearMonth payMonth) {
        Map.Entry<YearMonth, PayCycleRule> change = changes.floorEntry(payMonth);
        return change == null ? PayCycleRule.DAY_20 : change.getValue();
    }

    /** The rule of the newest change, whether or not it has started. This is what the settings screen shows as chosen. */
    public PayCycleRule latestRule() {
        return changes.isEmpty() ? PayCycleRule.DAY_20 : changes.lastEntry().getValue();
    }

    public NavigableMap<YearMonth, PayCycleRule> changes() {
        return changes;
    }

    /** The last day of the pay month's cycle, which is also its attendance cutoff. */
    public LocalDate end(YearMonth payMonth) {
        return switch (ruleFor(payMonth)) {
            case DAY_20 -> payMonth.atDay(20);
            case DAY_25 -> payMonth.atDay(25);
            case LAST_WORKING_DAY -> lastWeekday(payMonth);
        };
    }

    public LocalDate start(YearMonth payMonth) {
        return end(payMonth.minusMonths(1)).plusDays(1);
    }

    /**
     * The month's last Monday to Friday. Holidays deliberately do not count: cycle dates must not move when somebody edits the
     * holiday list after a month was paid. A holiday on this day moves the attendance cutoff back, as it does for the 20th.
     */
    private static LocalDate lastWeekday(YearMonth month) {
        LocalDate day = month.atEndOfMonth();
        while (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) day = day.minusDays(1);
        return day;
    }
}
