package com.ofps.common;

/**
 * Reads the free-text status of one day from the HRMS (or the stub provider): "Present", "Week Off", "Half Day (Paid)",
 * "LOP"... The monthly totals and the day-by-day record are both built from this one reading, so they cannot disagree
 * about what a status meant. (Confirm the real HRMS status values and tighten this if they differ.)
 */
public final class HrmsDayStatus {

    private HrmsDayStatus() {}

    /** What a status counts as. WFH, LEAVE and ABSENT keep their own counters in the monthly record. */
    public enum Kind {
        PUBLIC_HOLIDAY(AttendanceDayCode.PH),
        WEEK_OFF(AttendanceDayCode.WO),
        WFH(AttendanceDayCode.P),
        PAID_HALF(AttendanceDayCode.HP),
        HALF(AttendanceDayCode.HL),
        LOP(AttendanceDayCode.LOP),
        LEAVE(AttendanceDayCode.A),
        ABSENT(AttendanceDayCode.A),
        PRESENT(AttendanceDayCode.P);

        private final AttendanceDayCode code;

        Kind(AttendanceDayCode code) {
            this.code = code;
        }

        /** The sheet code this kind is shown as. */
        public AttendanceDayCode code() {
            return code;
        }
    }

    public static Kind classify(String status) {
        String s = status != null ? status.toLowerCase() : "";
        if (s.contains("holiday") || s.equals("ph") || s.equals("h")) return Kind.PUBLIC_HOLIDAY;     // no pay impact
        if (s.contains("week") || s.contains("off") || s.equals("wo") || s.equals("wh")) return Kind.WEEK_OFF; // no pay impact
        if (s.contains("wfh")) return Kind.WFH;
        if (s.contains("half")) {
            // Only a status that EXPLICITLY says "paid" (and not "unpaid" / "lop" / "loss") is a paid half-day: the
            // other half is paid leave, no deduction. Anything else - including a bare "half day" - stays what it always
            // was, other half LOP, so a deduction is never skipped by guessing at the HRMS wording.
            if (s.contains("paid") && !s.contains("unpaid") && !s.contains("lop") && !s.contains("loss")) return Kind.PAID_HALF;
            return Kind.HALF;
        }
        // Real loss of pay. "Unpaid leave" / "leave without pay" / "LWP" are this too: they used to fall through to the
        // "leave" line below and be paid as if they were an approved paid leave.
        if (s.contains("lop") || s.contains("loss") || s.contains("unpaid") || s.contains("without pay") || s.equals("lwp")) return Kind.LOP;
        if (s.contains("leave")) return Kind.LEAVE;                         // paid leave
        if (s.contains("absent")) return Kind.ABSENT;                       // 'A' = paid leave per the contract
        return Kind.PRESENT;
    }
}
