package com.ofps.common;

/**
 * The codes of the day-wise attendance sheet, and what each one means for the monthly totals. One definition, used when
 * the sheet is read, when the HRMS statuses are read, and when the employee is shown which day was what.
 */
public enum AttendanceDayCode {
    /** Present (working from home counts as present). */
    P("Present"),
    /** Allocated paid leave ('A'): never reduces pay. */
    A("Paid leave"),
    /** Half day - the other half is loss of pay. */
    HL("Half day (other half LOP)"),
    /** Half day - the other half is paid leave. */
    HP("Half day (other half paid)"),
    /** Loss of pay. */
    LOP("Loss of pay"),
    /** Weekly off: no pay impact. */
    WO("Week off"),
    /** Public holiday: no pay impact. */
    PH("Public holiday");

    private final String label;

    AttendanceDayCode(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Days of present this day adds to the monthly total. */
    public double presentDays() {
        return switch (this) { case P -> 1.0; case HL, HP -> 0.5; default -> 0.0; };
    }

    /** Days of paid leave this day adds ('A', and the paid half of an HP day). */
    public double paidLeaveDays() {
        return switch (this) { case A -> 1.0; case HP -> 0.5; default -> 0.0; };
    }

    /** Days of loss of pay this day adds (LOP, and the unpaid half of an HL day). */
    public double lopDays() {
        return switch (this) { case LOP -> 1.0; case HL -> 0.5; default -> 0.0; };
    }

    /** True when the day, or half of it, is loss of pay. */
    public boolean hasLop() {
        return lopDays() > 0;
    }

    /**
     * The code for one cell of the sheet: P, A, HL, HP, LOP, WO (or WH), PH (or H), case-insensitive. Null for a blank
     * cell or a value that is not a code (the importer reports those itself).
     */
    public static AttendanceDayCode fromSheetCell(String cell) {
        if (cell == null) return null;
        return switch (cell.trim().toUpperCase()) {
            case "P" -> P;
            case "A" -> A;
            case "HL" -> HL;
            case "HP" -> HP;
            case "LOP" -> LOP;
            case "WO", "WH" -> WO;
            case "PH", "H" -> PH;
            default -> null;
        };
    }
}
