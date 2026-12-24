package com.ofps.common;

import com.ofps.model.PayrollAttendanceDay;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Rules over one person's days for a cycle: what they add up to, and LOP that sits on a day nobody works. */
class AttendanceDaysTest {

    private static final UUID RUN = UUID.randomUUID();

    private static PayrollAttendanceDay day(String date, String code) {
        return new PayrollAttendanceDay(RUN, "EMP-1", LocalDate.parse(date), code);
    }

    private static boolean weekdaysOnly(LocalDate d) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;
    }

    @Test
    @DisplayName("totals add up each day's share: halves count as halves")
    void totals() {
        List<PayrollAttendanceDay> days = List.of(
                day("2026-05-21", "P"), day("2026-05-22", "P"), day("2026-05-25", "HL"), day("2026-05-26", "HP"),
                day("2026-05-27", "A"), day("2026-05-28", "LOP"), day("2026-05-23", "WO"), day("2026-05-29", "PH"));

        AttendanceDays.Totals t = AttendanceDays.totals(days);

        assertThat(t.present()).isEqualTo(3.0);        // 1 + 1 + 0.5 + 0.5
        assertThat(t.paidLeave()).isEqualTo(1.5);      // HP's paid half + A
        assertThat(t.lop()).isEqualTo(1.5);            // HL's unpaid half + LOP
    }

    @Test
    @DisplayName("an empty list, an unknown code and a null entry add nothing")
    void totals_ignoreWhatIsNotACode() {
        List<PayrollAttendanceDay> days = new ArrayList<>();
        days.add(day("2026-05-21", "ZZ"));
        days.add(null);
        days.add(day("2026-05-22", null));

        assertThat(AttendanceDays.totals(days)).isEqualTo(new AttendanceDays.Totals(0, 0, 0));
        assertThat(AttendanceDays.totals(List.of())).isEqualTo(new AttendanceDays.Totals(0, 0, 0));
    }

    @Test
    @DisplayName("LOP on a Saturday or Sunday is found; LOP on a weekday, and paid codes on a weekend, are not")
    void lopOnNonWorkingDays() {
        List<PayrollAttendanceDay> days = List.of(
                day("2026-05-23", "LOP"),     // Saturday
                day("2026-05-24", "HL"),      // Sunday, half a day of LOP
                day("2026-05-26", "LOP"),     // Tuesday
                day("2026-05-30", "A"),       // Saturday, paid leave
                day("2026-05-31", "P"));      // Sunday, present

        List<LocalDate> found = AttendanceDays.lopOnNonWorkingDays(days, AttendanceDaysTest::weekdaysOnly);

        assertThat(found).containsExactly(LocalDate.of(2026, 5, 23), LocalDate.of(2026, 5, 24));
    }

    @Test
    @DisplayName("a holiday on a weekday counts as a non-working day when the caller says so")
    void lopOnAHoliday() {
        LocalDate holiday = LocalDate.of(2026, 5, 27);
        List<PayrollAttendanceDay> days = List.of(day("2026-05-27", "LOP"), day("2026-05-28", "LOP"));

        List<LocalDate> found = AttendanceDays.lopOnNonWorkingDays(days, d -> weekdaysOnly(d) && !d.equals(holiday));

        assertThat(found).containsExactly(holiday);
    }

    @Test
    @DisplayName("the note names each date as 'Sat 23 May', in order; nothing found gives no note")
    void note() {
        assertThat(AttendanceDays.lopOnNonWorkingNote(List.of(LocalDate.of(2026, 5, 23), LocalDate.of(2026, 5, 24))))
                .isEqualTo("LOP marked on a weekend or holiday: Sat 23 May, Sun 24 May");
        assertThat(AttendanceDays.lopOnNonWorkingNote(List.of())).isNull();
        assertThat(AttendanceDays.lopOnNonWorkingNote(null)).isNull();
    }

    @Test
    @DisplayName("codeOf reads the stored text the same way the sheet is read")
    void codeOf() {
        assertThat(AttendanceDays.codeOf(day("2026-05-21", "lop"))).isEqualTo(AttendanceDayCode.LOP);
        assertThat(AttendanceDays.codeOf(day("2026-05-21", "WH"))).isEqualTo(AttendanceDayCode.WO);
        assertThat(AttendanceDays.codeOf(day("2026-05-21", "?"))).isNull();
        assertThat(AttendanceDays.codeOf(null)).isNull();
    }
}
