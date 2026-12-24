package com.ofps.common;

import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.service.PayPeriodCalculator;

/**
 * The day counts a payslip prints, worked out one way (BUG-008).
 *
 * <p>Paid Days = the calendar days of the pay cycle (21st to 20th) minus the LOP days: weekends, public holidays,
 * paid leave and present days are all paid, and only LOP reduces pay. That is also the divisor of the LOP deduction
 * (gross / cycle days x LOP days), so "Paid Days + LOP Days" always equals the cycle's length.
 *
 * <p>Which cycle length? The span stored when the payslip was generated. Rows without one are the seeded historical
 * months (status PAID), whose {@code working_days} holds the length of the pay MONTH, not of its cycle - May's 31
 * instead of 30, February's 28 instead of 31 - so Paid Days printed there did not add up with the LOP row. Those take
 * the cycle's length from the month. A row imported from a sheet keeps the "Total Days" HR typed.
 */
public final class PayslipDays {

    private PayslipDays() {}

    /** Calendar days of the cycle this payslip covers, or null when nothing says. */
    public static Integer cycleDays(Payslip p) {
        if (p == null) return null;
        if (p.getTotalCalendarDaysInPeriod() != null && p.getTotalCalendarDaysInPeriod() > 0) {
            return p.getTotalCalendarDaysInPeriod();
        }
        if ("PAID".equalsIgnoreCase(p.getStatus())) {
            String month = p.getMonth() == null ? null : PayPeriodCalculator.canonicalMonthName(p.getMonth());
            if (month != null && p.getYear() != null) {
                return PayPeriodCalculator.cycleSpanDays(
                        java.time.Month.valueOf(month.toUpperCase(java.util.Locale.ENGLISH)).getValue(), p.getYear());
            }
        }
        return p.getWorkingDays();
    }

    /** Cycle days minus LOP days (never below zero), or null when the cycle length is unknown. */
    public static Double paidDays(Payslip p) {
        return paidDays(p, null);
    }

    /**
     * Paid Days for this employee: the days of the cycle they were employed (from the joining date, to the last working day for
     * someone who left) minus the LOP days. Weekends, holidays and paid leave after joining are paid; the days before joining,
     * their weekends and holidays included, are not, as the pay itself is Monthly Gross / cycle days x these days (owner's rule,
     * 2026-12-10). Without {@code employee}, or for a whole cycle, it is the cycle's length minus LOP as before.
     */
    public static Double paidDays(Payslip p, Employee employee) {
        Integer cycle = cycleDays(p);
        if (cycle == null) return null;
        int days = cycle;
        Integer employed = employedDays(p, employee);
        if (employed != null) days = Math.min(days, employed);
        double lop = p.getLopDays() != null ? p.getLopDays() : 0.0;
        return Math.max(0.0, days - lop);
    }

    /** Days of the payslip's cycle the employee was employed, or null when that cannot be told (no employee or no month). */
    static Integer employedDays(Payslip p, Employee employee) {
        if (p == null || employee == null || p.getYear() == null) return null;
        String month = p.getMonth() == null ? null : PayPeriodCalculator.canonicalMonthName(p.getMonth());
        if (month == null) return null;
        int payMonth = java.time.Month.valueOf(month.toUpperCase(java.util.Locale.ENGLISH)).getValue();
        return EmploymentWindow.employedDays(employee, PayPeriodCalculator.cycleStartOf(payMonth, p.getYear()),
                PayPeriodCalculator.cycleEndOf(payMonth, p.getYear()));
    }

    /** "28" for a whole number of days, "27.5" for a half day. */
    public static String text(double days) {
        return days == Math.rint(days) ? String.valueOf((long) days) : String.valueOf(days);
    }
}
