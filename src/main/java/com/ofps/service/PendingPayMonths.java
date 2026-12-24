package com.ofps.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

/**
 * The pay months payroll is behind on, for the employee dashboard. The dashboard's "Next Salary Day" follows the calendar (the pay
 * cycle today falls in), and its cards show the employee's latest payslip. When payroll has not been run for the months in between,
 * the two disagree (latest payslip SEP, next salary day 31 Dec) with nothing to say why. These are those months: after the latest
 * month a run was paid for, up to the last one whose pay day has already passed.
 */
public final class PendingPayMonths {

    private PendingPayMonths() {}

    /** The most it will list: a year behind is already a different problem from "late". */
    private static final int LIMIT = 12;

    /**
     * @param paid      the pay months some payroll run was PAID for
     * @param today     now
     * @param salaryDay a pay month's pay day
     * @return the months after the latest paid one whose pay day is before {@code today}, oldest first; empty when nothing was ever
     *         paid (nothing to be behind from) or payroll is up to date
     */
    public static List<YearMonth> of(Collection<YearMonth> paid, LocalDate today, Function<YearMonth, LocalDate> salaryDay) {
        if (paid == null || paid.isEmpty()) return List.of();
        List<YearMonth> out = new ArrayList<>();
        for (YearMonth month = Collections.max(paid).plusMonths(1); out.size() < LIMIT; month = month.plusMonths(1)) {
            if (!salaryDay.apply(month).isBefore(today)) break;      // its pay day has not come yet: not late
            out.add(month);
        }
        return out;
    }

    /** "OCT 2026". */
    public static String label(YearMonth month) {
        return month.getMonth().name().substring(0, 3) + " " + month.getYear();
    }
}
