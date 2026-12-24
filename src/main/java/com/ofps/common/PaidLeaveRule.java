package com.ofps.common;

import com.ofps.model.Employee;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Paid leave is not open to interns, or to anyone still in probation (owner, 2026-12-22): whatever leave they take is
 * loss of pay. Judged day by day against the internship and probation end dates on the employee's record, so a leave
 * after probation ends is paid even in the month it ends.
 */
public final class PaidLeaveRule {

    /** How the note kept on an attendance row starts; screens show a note beginning this way as a warning. */
    public static final String NOTE_PREFIX = "No paid leave";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM", Locale.ENGLISH);
    private static final DateTimeFormatter UNTIL = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    private static final int NOTE_LIMIT = 500;   // payroll_attendance_records.notes

    private PaidLeaveRule() {}

    /** Why this person has no paid leave on that day ("in probation until 26 Apr 2027"); null when they do. */
    public static String reason(Employee e, LocalDate day) {
        if (e == null || day == null) return null;
        LocalDate internship = e.getInternshipEndDate();
        if (internship != null) {
            if (!day.isAfter(internship)) return "an intern until " + UNTIL.format(internship);
        } else if (EmployeeStatuses.isIntern(e.getEmploymentType(), e.getDesignation() != null ? e.getDesignation() : e.getRole())) {
            return "an intern";
        }
        // The end date decides, as it does for PF and PT; the status only when no date is recorded.
        LocalDate probation = e.getProbationEndDate();
        if (probation != null) return day.isAfter(probation) ? null : "in probation until " + UNTIL.format(probation);
        return "Probation".equalsIgnoreCase(e.getStatus()) ? "in probation" : null;
    }

    /** What a sheet code becomes for this person on this day: paid leave is loss of pay, a paid half-day a LOP half-day. */
    public static AttendanceDayCode allowed(Employee e, LocalDate day, AttendanceDayCode code) {
        if (code != AttendanceDayCode.A && code != AttendanceDayCode.HP) return code;
        if (reason(e, day) == null) return code;
        return code == AttendanceDayCode.A ? AttendanceDayCode.LOP : AttendanceDayCode.HL;
    }

    /**
     * The most paid leave this person can be given in a cycle when only monthly totals are known: no limit for someone
     * free to take it from the first day, otherwise the working days left after probation or internship ends.
     */
    public static double paidLeaveAllowed(Employee e, LocalDate from, LocalDate to, Predicate<LocalDate> workingDay) {
        if (from == null || to == null || reason(e, from) == null) return Double.MAX_VALUE;
        int free = 0;
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            if (reason(e, day) == null && workingDay.test(day)) free++;
        }
        return free;
    }

    /** The note for days the sheet gave as leave and payroll counts as LOP; null when there are none. */
    public static String note(Employee e, List<LocalDate> fullDays, List<LocalDate> halfDays) {
        List<String> days = new ArrayList<>();
        fullDays.forEach(d -> days.add(DAY.format(d)));
        halfDays.forEach(d -> days.add(DAY.format(d) + " (half day)"));
        if (days.isEmpty()) return null;
        LocalDate latest = java.util.stream.Stream.concat(fullDays.stream(), halfDays.stream()).max(LocalDate::compareTo).orElseThrow();
        return limit(NOTE_PREFIX + " (" + reason(e, latest) + "): " + String.join(", ", days) + " marked as leave, counted as LOP.");
    }

    /** The note when only a number of days is known. */
    public static String note(Employee e, LocalDate from, double days) {
        String count = days == Math.rint(days) ? String.valueOf((long) days) : String.valueOf(days);
        return limit(NOTE_PREFIX + " (" + reason(e, from) + "): " + count + " day(s) of paid leave counted as LOP.");
    }

    private static String limit(String note) {
        return note.length() <= NOTE_LIMIT ? note : note.substring(0, NOTE_LIMIT - 1) + "…";
    }
}
