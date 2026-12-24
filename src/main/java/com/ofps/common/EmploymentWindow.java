package com.ofps.common;

import com.ofps.model.Employee;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The part of a pay cycle an employee is actually on the payroll: from the later of the cycle start and their
 * join date, to the earlier of the cycle end and their last working day, both days included.
 *
 * <p>Uses the same join and exit dates as {@link ActiveRoster} (which decides who belongs to a cycle at all), so
 * "is in this cycle's roster" and "is paid for these days of it" can never disagree.
 *
 * <p>A joiner whose cycle began before they joined (Manisha: joined 01-Aug-2026, the August cycle began 21-Jul)
 * earns only the days from the join date on; a leaver earns only up to the last working day. The pay run turns
 * that into {@code employedDays ÷ cycle span} of the monthly gross, the same per-day value a loss-of-pay day costs.
 */
public final class EmploymentWindow {

    private EmploymentWindow() {
    }

    /** True if the employee was employed on {@code day}: not before the join date, not after the last working day. */
    public static boolean employedOn(Employee e, LocalDate day) {
        if (day == null) return true;
        LocalDate join = e.getJoinDate();
        if (join != null && day.isBefore(join)) return false;
        LocalDate exit = ActiveRoster.exitDate(e);
        return exit == null || !day.isAfter(exit);
    }

    /** First day of {@code [cycleStart, cycleEnd]} the employee is employed: the cycle start, or the join date if later. */
    public static LocalDate firstDay(Employee e, LocalDate cycleStart) {
        LocalDate join = e.getJoinDate();
        return join != null && join.isAfter(cycleStart) ? join : cycleStart;
    }

    /** Last day of {@code [cycleStart, cycleEnd]} the employee is employed: the cycle end, or the last working day if earlier. */
    public static LocalDate lastDay(Employee e, LocalDate cycleEnd) {
        LocalDate exit = ActiveRoster.exitDate(e);
        return exit != null && exit.isBefore(cycleEnd) ? exit : cycleEnd;
    }

    /**
     * Calendar days of {@code [cycleStart, cycleEnd]} (both included) on which the employee is employed; 0 when
     * they joined after the cycle ended or left before it began. Both bounds must be non-null.
     */
    public static int employedDays(Employee e, LocalDate cycleStart, LocalDate cycleEnd) {
        long days = ChronoUnit.DAYS.between(firstDay(e, cycleStart), lastDay(e, cycleEnd)) + 1;
        return (int) Math.max(0, days);
    }

    /** Calendar days in {@code [cycleStart, cycleEnd]}, both included. */
    public static int cycleDays(LocalDate cycleStart, LocalDate cycleEnd) {
        return (int) (ChronoUnit.DAYS.between(cycleStart, cycleEnd) + 1);
    }

    /**
     * The days of the cycle to pay for when the employee joined or left part-way through it, or {@code null} when
     * they are employed for the whole cycle (or no cycle dates are known) and there is nothing to pro-rate.
     */
    public static Integer partialDays(Employee e, LocalDate cycleStart, LocalDate cycleEnd) {
        if (cycleStart == null || cycleEnd == null) return null;
        int employed = employedDays(e, cycleStart, cycleEnd);
        return employed < cycleDays(cycleStart, cycleEnd) ? employed : null;
    }
}
