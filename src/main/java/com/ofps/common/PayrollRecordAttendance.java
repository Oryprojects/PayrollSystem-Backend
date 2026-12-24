package com.ofps.common;

/**
 * "Present days" taken from a payroll record, expressed on the same working-day basis as everything else.
 *
 * <p>A payroll record's present_days is not always a working-day count. Computed runs store the attendance rows'
 * present days (never more than the working days), but the migration-seeded months store "days paid", a calendar-day
 * figure (30 or 31 in a cycle with 21 working days). Showing that beside "Working Days: 21" is impossible
 * (HR-ATT-002: "31 present of 21 working days", and 31 / 30 cycle days = 103%).
 *
 * <p>Rule: present days can never exceed the working days. When the stored figure does, the employee was present on
 * every working day except the LOP ones, so the working-day figure is {@code workingDays - lopDays} (floored at 0).
 * Paid leave is not recorded on a payroll record, so it stays in "present" here; callers show it as unknown.
 */
public final class PayrollRecordAttendance {

    private PayrollRecordAttendance() {}

    public static double presentWithinWorkingDays(Double storedPresent, Double lopDays, int workingDays) {
        double present = storedPresent != null ? storedPresent : 0.0;
        double lop     = lopDays != null ? lopDays : 0.0;
        if (workingDays <= 0 || present <= workingDays) return present;
        return Math.max(0.0, workingDays - lop);
    }
}
