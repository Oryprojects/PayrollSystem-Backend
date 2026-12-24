package com.ofps.service;

import com.ofps.common.HrmsDayStatus;
import com.ofps.common.HrmsDayStatus.Kind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The HRMS day codes become a status word when a sync is stored, and payroll later reads that word
 * ({@link HrmsDayStatus#classify}). The two must agree on the one thing that moves money: "Absent" is an approved paid
 * leave and is never deducted, "LOP" is a day of loss of pay.
 *
 * <p>Regression: LWP (leave without pay) was stored as "Absent" under a comment saying it "counts as LOP", so every
 * leave-without-pay day reached payroll as paid leave and was paid in full.
 */
class AttendanceSyncStatusMappingTest {

    @ParameterizedTest(name = "[{0}] -> {1}")
    @CsvSource({
            "P,Present", "A,Absent", "HD,Half-Day", "LA,Late", "WO,Week Off", "H,Public Holiday", "LWP,LOP",
            "p,Present", "lwp,LOP", "'  LWP  ',LOP", "la,Late"
    })
    @DisplayName("each HRMS code is stored as its status word")
    void codeBecomesStatusWord(String code, String stored) {
        assertThat(AttendanceSyncService.mapProviderStatus(code)).isEqualTo(stored);
    }

    @Test
    @DisplayName("a full-word status from the HRMS passes through unchanged, and a missing one is paid leave as before")
    void wordsPassThrough() {
        assertThat(AttendanceSyncService.mapProviderStatus("Leave Without Pay")).isEqualTo("Leave Without Pay");
        assertThat(AttendanceSyncService.mapProviderStatus("Half Day (Paid)")).isEqualTo("Half Day (Paid)");
        assertThat(AttendanceSyncService.mapProviderStatus(null)).isEqualTo("Absent");
    }

    @ParameterizedTest(name = "[{0}] reaches payroll as {1}")
    @CsvSource({
            "LWP,LOP",          // the bug: this one was paid
            "A,ABSENT",         // approved paid leave stays paid
            "P,PRESENT", "LA,PRESENT", "HD,HALF", "WO,WEEK_OFF", "H,PUBLIC_HOLIDAY"
    })
    @DisplayName("what payroll makes of each code: only LWP loses pay, and an approved leave never does")
    void whatPayrollMakesOfEachCode(String code, Kind kind) {
        assertThat(HrmsDayStatus.classify(AttendanceSyncService.mapProviderStatus(code))).isEqualTo(kind);
    }

    @ParameterizedTest(name = "[{0}]")
    @CsvSource({"Leave Without Pay", "Unpaid Leave", "LWP", "Without Pay"})
    @DisplayName("a full-word leave-without-pay status is loss of pay too, not a paid leave")
    void unpaidWordsAreLossOfPay(String word) {
        assertThat(HrmsDayStatus.classify(AttendanceSyncService.mapProviderStatus(word))).isEqualTo(Kind.LOP);
    }
}
