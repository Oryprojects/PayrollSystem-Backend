package com.ofps.service;

/**
 * The pay cycles a company can choose. The attendance cutoff is always the cycle's last day, so this one choice sets both
 * (owner, 2026-12-15).
 */
public enum PayCycleRule {
    /** 21st of the previous month to the 20th of the pay month (the default). */
    DAY_20,
    /** 26th of the previous month to the 25th of the pay month. */
    DAY_25,
    /**
     * Ends on the pay month's last working day (Monday to Friday; see {@link PayCycleSchedule}). It starts the day after the
     * previous month's, so that the boundary day is counted (and paid) once.
     */
    LAST_WORKING_DAY
}
