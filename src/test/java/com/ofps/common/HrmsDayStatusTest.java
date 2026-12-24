package com.ofps.common;

import com.ofps.common.HrmsDayStatus.Kind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * How the free-text day status of the HRMS is read. This is the reading the payroll totals have always used (the sync
 * aggregation was moved here unchanged), so these cases pin it: a change to any line is a pay decision and must be a
 * deliberate one.
 */
class HrmsDayStatusTest {

    @ParameterizedTest(name = "[{0}] -> {1} -> {2}")
    @CsvSource({
            // the contract words the HRMS provider maps its codes to (P, A, HD, WO, H)
            "Present,PRESENT,P", "Absent,ABSENT,A", "Half-Day,HALF,HL", "Week Off,WEEK_OFF,WO", "Public Holiday,PUBLIC_HOLIDAY,PH",
            // other wordings and cases
            "present,PRESENT,P", "PRESENT,PRESENT,P", "absent,ABSENT,A", "Late,PRESENT,P", "WFH,WFH,P", "wfh,WFH,P",
            "LOP,LOP,LOP", "lop,LOP,LOP", "Loss of Pay,LOP,LOP",
            "Unpaid Leave,LOP,LOP", "Leave Without Pay,LOP,LOP", "leave without pay,LOP,LOP", "Without Pay,LOP,LOP", "Unpaid,LOP,LOP", "LWP,LOP,LOP", "lwp,LOP,LOP",
            "Leave,LEAVE,A", "Paid Leave,LEAVE,A", "Casual Leave,LEAVE,A",
            "Half Day,HALF,HL", "half day,HALF,HL", "HL,PRESENT,P",
            "Half Day (Paid),PAID_HALF,HP", "half day paid,PAID_HALF,HP", "Paid Half Day,PAID_HALF,HP",
            "Holiday,PUBLIC_HOLIDAY,PH", "PH,PUBLIC_HOLIDAY,PH", "ph,PUBLIC_HOLIDAY,PH", "H,PUBLIC_HOLIDAY,PH", "h,PUBLIC_HOLIDAY,PH",
            "Weekly Off,WEEK_OFF,WO", "WO,WEEK_OFF,WO", "wo,WEEK_OFF,WO", "WH,WEEK_OFF,WO", "Weekend,WEEK_OFF,WO", "Off,WEEK_OFF,WO"
    })
    @DisplayName("each status reads as the kind of day it always did, and is shown under the matching sheet code")
    void classify(String status, Kind kind, AttendanceDayCode code) {
        assertThat(HrmsDayStatus.classify(status)).isEqualTo(kind);
        assertThat(HrmsDayStatus.classify(status).code()).isEqualTo(code);
    }

    @ParameterizedTest(name = "[{0}] -> HALF (the other half stays LOP)")
    @CsvSource({"Half Day Unpaid", "Half Day LOP", "Half Day Paid LOP", "Half Day Loss of Pay", "Half Day Leave", "Half Day Unpaid Paid"})
    @DisplayName("a half day is a PAID half day only when it says paid and nothing says unpaid / LOP / loss - a deduction is never skipped by guessing")
    void halfDayIsPaidOnlyWhenExplicit(String status) {
        assertThat(HrmsDayStatus.classify(status)).isEqualTo(Kind.HALF);
    }

    @ParameterizedTest(name = "[{0}] -> {1}")
    @CsvSource({
            "Holiday Half Day,PUBLIC_HOLIDAY", "Half Day Holiday,PUBLIC_HOLIDAY", "Holiday Leave,PUBLIC_HOLIDAY",
            "Week Off Half,WEEK_OFF", "WFH Half Day,WFH", "Half Day WFH,WFH",
            "Absent - LOP,LOP", "LOP Absent,LOP", "LOP Leave,LOP", "Leave Absent,LEAVE", "Absent Leave,LEAVE",
            "Unpaid Leave Absent,LOP", "Absent Unpaid,LOP", "Paid Leave Absent,LEAVE"
    })
    @DisplayName("when a status mentions two things the first rule that applies wins, in the order holiday, week off, WFH, half, LOP, leave, absent")
    void precedence(String status, Kind kind) {
        assertThat(HrmsDayStatus.classify(status)).isEqualTo(kind);
    }

    @ParameterizedTest(name = "[{0}] -> PRESENT")
    @NullAndEmptySource
    @CsvSource({"XYZ", "Pending", "Not Marked", "'  Present  '"})
    @DisplayName("a missing or unrecognised status reads as present, as it always did")
    void unknownIsPresent(String status) {
        assertThat(HrmsDayStatus.classify(status)).isEqualTo(Kind.PRESENT);
    }

    @Test
    @DisplayName("a known sharp edge of the free-text reading, pinned so that changing it is a decision: anything with 'off' is a week off")
    void knownSharpEdges() {
        assertThat(HrmsDayStatus.classify("Offsite")).isEqualTo(Kind.WEEK_OFF);
        assertThat(HrmsDayStatus.classify("Work From Office")).isEqualTo(Kind.WEEK_OFF);
        // 'Unpaid Leave' and 'Leave Without Pay' used to be pinned here as LEAVE, i.e. paid in full. They can only mean
        // loss of pay, and are read that way now (see the LOP rows of classify()).
    }

    @Test
    @DisplayName("only LOP and a plain half day carry loss of pay; leave, absent, holiday and week off never do")
    void onlyLopAndHalfDaysCostPay() {
        for (Kind kind : Kind.values()) {
            boolean costsPay = kind == Kind.LOP || kind == Kind.HALF;
            assertThat(kind.code().hasLop()).as(kind.name()).isEqualTo(costsPay);
        }
    }
}
