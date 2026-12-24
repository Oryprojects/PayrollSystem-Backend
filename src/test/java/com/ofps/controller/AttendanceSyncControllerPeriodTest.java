package com.ofps.controller;

import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.service.PayPeriodCalculator;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** HR banner "N calendar days in this period": must be the cycle length the LOP divisor uses, not the pay month's length. */
class AttendanceSyncControllerPeriodTest {

    /** Nothing saved in Settings: HR has the default two days, and the calculator says when that is. */
    private static void noSettingsSaved(AttendanceSyncController c, PayPeriodCalculator calc, int month, int year, LocalDate due) {
        ReflectionTestUtils.setField(c, "settingsRepo", mock(com.ofps.repository.CompanySettingsRepository.class));
        when(calc.getHrReviewDueDate(month, year, 2)).thenReturn(due);
    }

    private Object calendarDays(int month, String name, int year, LocalDate start, LocalDate end) {
        AttendanceSyncController c = new AttendanceSyncController();
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getMonthNumber(name)).thenReturn(month);
        when(calc.getPayPeriodStart(month, year)).thenReturn(start);
        when(calc.getPayPeriodEnd(month, year)).thenReturn(end);
        when(calc.getEffectiveCutoffDate(month, year)).thenReturn(end);
        when(calc.getConfiguredCutoffDate(month, year)).thenReturn(end);
        when(calc.getSalaryDay(month, year)).thenReturn(end.plusDays(10));
        when(calc.getDayOfWeekName(any())).thenReturn("Monday");
        AttendancePeriodRepository periodRepo = mock(AttendancePeriodRepository.class);
        when(periodRepo.findByPayMonthAndPayYear(name, year)).thenReturn(Optional.empty());
        AttendanceRecordRepository recRepo = mock(AttendanceRecordRepository.class);
        when(recRepo.findByDateRange(start, end)).thenReturn(List.of());
        ReflectionTestUtils.setField(c, "calculator", calc);
        ReflectionTestUtils.setField(c, "periodRepo", periodRepo);
        ReflectionTestUtils.setField(c, "attendanceRepo", recRepo);
        noSettingsSaved(c, calc, month, year, end);
        ResponseEntity<Map<String, Object>> r = c.getPeriod(name, year);
        return r.getBody().get("calendarDaysInPeriod");
    }

    @Test
    void mayCycleIs30DaysAndSeptemberCycleIs31() {
        // May pay month has 31 days but its cycle (21 Apr - 20 May) is 30; September has 30 but its cycle (21 Aug - 20 Sep) is 31.
        assertThat(calendarDays(5, "May", 2026, LocalDate.of(2026, 4, 21), LocalDate.of(2026, 5, 20))).isEqualTo(30);
        assertThat(calendarDays(9, "September", 2026, LocalDate.of(2026, 8, 21), LocalDate.of(2026, 9, 20))).isEqualTo(31);
    }

    private Map<String, Object> cutoffBanner(LocalDate configured, LocalDate effective) {
        AttendanceSyncController c = new AttendanceSyncController();
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        LocalDate start = LocalDate.of(2026, 5, 21), end = LocalDate.of(2026, 6, 20);
        when(calc.getMonthNumber("June")).thenReturn(6);
        when(calc.getPayPeriodStart(6, 2026)).thenReturn(start);
        when(calc.getPayPeriodEnd(6, 2026)).thenReturn(end);
        when(calc.getConfiguredCutoffDate(6, 2026)).thenReturn(configured);
        when(calc.getEffectiveCutoffDate(6, 2026)).thenReturn(effective);
        when(calc.getSalaryDay(6, 2026)).thenReturn(LocalDate.of(2026, 6, 30));
        when(calc.getDayOfWeekName(any())).thenAnswer(i -> ((LocalDate) i.getArgument(0)).getDayOfWeek().toString());
        AttendancePeriodRepository periodRepo = mock(AttendancePeriodRepository.class);
        when(periodRepo.findByPayMonthAndPayYear("June", 2026)).thenReturn(Optional.empty());
        AttendanceRecordRepository recRepo = mock(AttendanceRecordRepository.class);
        when(recRepo.findByDateRange(start, end)).thenReturn(List.of());
        ReflectionTestUtils.setField(c, "calculator", calc);
        ReflectionTestUtils.setField(c, "periodRepo", periodRepo);
        ReflectionTestUtils.setField(c, "attendanceRepo", recRepo);
        noSettingsSaved(c, calc, 6, 2026, effective);
        return c.getPeriod("June", 2026).getBody();
    }

    @Test
    void saturdayCutoffIsShiftedBackToFridayAndBothDatesAreReported() {
        Map<String, Object> b = cutoffBanner(LocalDate.of(2026, 6, 20), LocalDate.of(2026, 6, 19));
        assertThat(b.get("cutoffShifted")).isEqualTo(true);
        assertThat(b.get("configuredCutoffFormatted")).isEqualTo("20 Jun 2026 (SATURDAY)");
        assertThat(b.get("effectiveCutoffFormatted")).isEqualTo("19 Jun 2026 (FRIDAY)");
    }

    @Test
    void cutoffConfiguredOnAWorkingDayOtherThanTheCycleEndIsNotShifted() {
        // 18 Jun 2026 is a Thursday: effective == configured, even though it is not the 20th.
        Map<String, Object> b = cutoffBanner(LocalDate.of(2026, 6, 18), LocalDate.of(2026, 6, 18));
        assertThat(b.get("cutoffShifted")).isEqualTo(false);
    }

    @Test
    void theBannerDatesUseEnglishMonthNamesWhateverTheServersLanguageIs() {
        java.util.Locale saved = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.FRANCE);      // "juin", "févr.": not what the screens and sheets say
            Map<String, Object> b = cutoffBanner(LocalDate.of(2026, 6, 20), LocalDate.of(2026, 6, 19));
            assertThat(b.get("configuredCutoffFormatted")).isEqualTo("20 Jun 2026 (SATURDAY)");
            assertThat(b.get("salaryDayFormatted")).isEqualTo("30 Jun 2026 (TUESDAY)");
        } finally {
            java.util.Locale.setDefault(saved);
        }
    }
}
