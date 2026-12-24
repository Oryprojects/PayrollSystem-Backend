package com.ofps.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * One pay month of the signed-in employee's attendance, day by day (BUG-008): which days were present, which were paid
 * leave, which were loss of pay - and which days were weekends or holidays, so the employee can check for themselves
 * that none of those was counted as LOP.
 *
 * <p>Shown only for a month whose attendance HR has locked (same rule as the monthly figures). When the month has no
 * day-by-day data (it was recorded as totals only, or synced before days were kept) {@code available} is false and
 * {@code reason} says why; nothing is invented.
 */
@Data
public class EmployeeAttendanceDaysDTO {

    /** Nothing day-wise exists for this month (totals only, or no attendance at all). */
    public static final String NOT_RECORDED = "NOT_RECORDED";
    /** The month's attendance is still being reviewed by HR, so the employee does not see it yet. */
    public static final String UNDER_REVIEW = "UNDER_REVIEW";

    private boolean available;
    /** {@link #NOT_RECORDED} or {@link #UNDER_REVIEW} when {@code available} is false. */
    private String reason;

    private String month;
    private Integer year;
    private LocalDate cycleStart;
    private LocalDate cycleEnd;

    /** Where the days came from, as stored: HRMS, STUB, EXCEL_UPLOAD. */
    private String source;

    /** Every calendar day of the cycle, in order. */
    private List<Day> days;

    /** The monthly totals the days add up to. */
    private Totals fromDays;
    /** The monthly totals on the attendance record (what pay is worked out from). */
    private Totals recorded;
    /** True when the two agree. When false the monthly totals are the ones that count. */
    private boolean matchesTotals;
    /** True when HR changed the monthly totals after the days were loaded. */
    private boolean adjustedByHr;

    /**
     * True when the days were worked out from the monthly totals instead of being loaded day by day. That is only ever done for
     * a month with no loss of pay, no paid leave and every working day present - where the totals leave no choice about any
     * day - and {@link #note} says so.
     */
    private boolean derived;

    /**
     * True when only the monthly totals exist and they include leave or loss of pay: the calendar shows weekends, holidays and
     * employment dates, and leaves every working day blank (no date is guessed). {@link #note} says so.
     */
    private boolean partial;
    private String note;

    /** True when some day with loss of pay is a weekend or a holiday (HR is warned of this when the sheet is loaded). */
    private boolean lopOnNonWorkingDay;

    @Data
    public static class Day {
        private LocalDate date;
        /** ISO day of week: 1 = Monday ... 7 = Sunday. */
        private int dayOfWeek;
        /** P, A, HL, HP, LOP, WO or PH; null when nothing was recorded for the day. */
        private String code;
        private String label;
        /** Days of loss of pay this day carries: 0, 0.5 (half day) or 1. */
        private double lop;
        private boolean weekend;
        /** Name of the company holiday on this day, or null. */
        private String holiday;
        /** Monday to Friday and not a company holiday. */
        private boolean working;
        /** False before the employee joined or after their last working day. */
        private boolean employed;
    }

    @Data
    public static class Totals {
        private double present;
        private double paidLeave;
        private double lop;

        public Totals() {}

        public Totals(double present, double paidLeave, double lop) {
            this.present = present;
            this.paidLeave = paidLeave;
            this.lop = lop;
        }
    }

    public static EmployeeAttendanceDaysDTO unavailable(String reason, String month, Integer year) {
        EmployeeAttendanceDaysDTO dto = new EmployeeAttendanceDaysDTO();
        dto.setAvailable(false);
        dto.setReason(reason);
        dto.setMonth(month);
        dto.setYear(year);
        return dto;
    }
}
