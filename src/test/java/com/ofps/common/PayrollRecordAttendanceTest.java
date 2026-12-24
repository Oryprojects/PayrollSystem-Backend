package com.ofps.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** HR-ATT-002: present days from a payroll record never exceed the working days. */
class PayrollRecordAttendanceTest {

    @Test
    void calendarDaysPaidIsConvertedToWorkingDaysMinusLop() {
        // migration-seeded May: 31 "days paid", 0 LOP, 21 working days -> everyone worked all 21
        assertThat(PayrollRecordAttendance.presentWithinWorkingDays(31.0, 0.0, 21)).isEqualTo(21.0);
        // 30 days paid with 1 LOP -> 20 of the 21 working days
        assertThat(PayrollRecordAttendance.presentWithinWorkingDays(30.0, 1.0, 21)).isEqualTo(20.0);
    }

    @Test
    void aWorkingDayFigureIsKeptAsStored() {
        assertThat(PayrollRecordAttendance.presentWithinWorkingDays(23.0, 0.0, 23)).isEqualTo(23.0);   // computed August run
        assertThat(PayrollRecordAttendance.presentWithinWorkingDays(19.5, 1.0, 21)).isEqualTo(19.5);   // half-days survive
    }

    @Test
    void neverNegativeAndNullSafe() {
        assertThat(PayrollRecordAttendance.presentWithinWorkingDays(31.0, 40.0, 21)).isEqualTo(0.0);
        assertThat(PayrollRecordAttendance.presentWithinWorkingDays(null, null, 21)).isEqualTo(0.0);
        assertThat(PayrollRecordAttendance.presentWithinWorkingDays(31.0, 1.0, 0)).isEqualTo(31.0);    // no working-day info: untouched
    }
}
