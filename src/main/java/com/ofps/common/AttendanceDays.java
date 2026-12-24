package com.ofps.common;

import com.ofps.model.PayrollAttendanceDay;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** Small rules over a person's day-by-day attendance for one pay cycle. */
public final class AttendanceDays {

    private AttendanceDays() {}

    /** The monthly totals the days add up to (present and paid leave in days, halves included). */
    public record Totals(double present, double paidLeave, double lop) {}

    public static Totals totals(List<PayrollAttendanceDay> days) {
        double present = 0, paidLeave = 0, lop = 0;
        for (PayrollAttendanceDay d : days) {
            AttendanceDayCode code = codeOf(d);
            if (code == null) continue;
            present += code.presentDays();
            paidLeave += code.paidLeaveDays();
            lop += code.lopDays();
        }
        return new Totals(present, paidLeave, lop);
    }

    /** The days marked loss of pay (a half day counts) that fall on a day nobody works: a weekend or a holiday. */
    public static List<LocalDate> lopOnNonWorkingDays(List<PayrollAttendanceDay> days, Predicate<LocalDate> isWorkingDay) {
        List<LocalDate> out = new ArrayList<>();
        for (PayrollAttendanceDay d : days) {
            AttendanceDayCode code = codeOf(d);
            if (code != null && code.hasLop() && !isWorkingDay.test(d.getDay())) out.add(d.getDay());
        }
        return out;
    }

    /** "LOP marked on a weekend or holiday: Sat 09 May, Sun 10 May" - for the anomaly note HR sees; null when none. */
    public static String lopOnNonWorkingNote(List<LocalDate> dates) {
        if (dates == null || dates.isEmpty()) return null;
        DateTimeFormatter f = DateTimeFormatter.ofPattern("EEE dd MMM", Locale.ENGLISH);
        StringBuilder sb = new StringBuilder("LOP marked on a weekend or holiday: ");
        for (int i = 0; i < dates.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(dates.get(i).format(f));
        }
        return sb.toString();
    }

    public static AttendanceDayCode codeOf(PayrollAttendanceDay d) {
        return d == null ? null : AttendanceDayCode.fromSheetCell(d.getCode());
    }
}
