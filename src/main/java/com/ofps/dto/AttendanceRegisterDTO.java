package com.ofps.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * HR's whole-company view of one pay month: a register (employees down, cycle days across) and the exceptions behind it
 * (every loss-of-pay / leave / half day, and the rows that need a second look). Built only from what was recorded - a day
 * nobody recorded is an empty cell, never a guess.
 */
@Data
public class AttendanceRegisterDTO {

    private String month;
    private Integer year;
    private LocalDate cycleStart;
    private LocalDate cycleEnd;

    /** Column headers: every day of the cycle. */
    private List<Column> columns;
    private List<Row> rows;
    /** Every day that is not a plain present day: LOP, paid leave, half days. Newest-first is up to the screen. */
    private List<Exception> exceptions;
    /** Rows that need checking: totals disagree, LOP on a weekend/holiday, dates missing for a month with leave or LOP. */
    private List<Warning> warnings;

    public static final String DAYS = "DAYS";
    public static final String DERIVED = "DERIVED";
    public static final String NOT_RECORDED = "NOT_RECORDED";
    /** Monthly totals only, with leave/LOP whose dates were not kept: weekends/holidays shown, working days blank. */
    public static final String TOTALS_ONLY = "TOTALS_ONLY";

    public static final String LOP = "LOP";
    public static final String HALF_DAY_LOP = "HALF_DAY_LOP";
    public static final String HALF_DAY_PAID = "HALF_DAY_PAID";
    public static final String PAID_LEAVE = "PAID_LEAVE";

    public static final String LOP_ON_NON_WORKING_DAY = "LOP_ON_NON_WORKING_DAY";
    public static final String TOTALS_MISMATCH = "TOTALS_MISMATCH";
    public static final String DATES_NOT_RECORDED = "DATES_NOT_RECORDED";

    @Data
    public static class Column {
        private LocalDate date;
        private int dayOfWeek;
        private boolean weekend;
        private String holiday;
    }

    @Data
    public static class Row {
        private String employeeId;
        private String name;
        /** {@link #DAYS}, {@link #DERIVED}, {@link #TOTALS_ONLY} or {@link #NOT_RECORDED}. */
        private String basis;
        /** One entry per column; null where nothing is recorded or the employee was not employed. */
        private List<String> codes;
        private double present;
        private double paidLeave;
        private double lop;
        private boolean matchesTotals;
        private boolean adjustedByHr;
    }

    @Data
    public static class Exception {
        private String employeeId;
        private String name;
        private LocalDate date;
        private String type;
        private String label;
        private double lop;
    }

    @Data
    public static class Warning {
        private String employeeId;
        private String name;
        private String type;
        private String detail;
    }
}
