package com.ofps.service;

import com.ofps.model.CompanyHoliday;
import com.ofps.repository.CompanyHolidayRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The holiday names shown to the employee come from the same source as the days the pay run treats as holidays. */
class PayPeriodCalculatorHolidayNamesTest {

    private static CompanyHoliday holiday(LocalDate date, String name) {
        CompanyHoliday h = new CompanyHoliday();
        h.setDate(date);
        h.setName(name);
        h.setYear(date.getYear());
        return h;
    }

    private static PayPeriodCalculator withRepo(CompanyHolidayRepository repo) {
        PayPeriodCalculator c = new PayPeriodCalculator();
        ReflectionTestUtils.setField(c, "holidayRepo", repo);
        return c;
    }

    @Test
    @DisplayName("names only the holidays inside the range, both ends included")
    void onlyTheRange() {
        CompanyHolidayRepository repo = mock(CompanyHolidayRepository.class);
        when(repo.findByYearAndDeletedAtIsNullOrderByDateAsc(2026)).thenReturn(List.of(
                holiday(LocalDate.of(2026, 5, 20), "Before"),
                holiday(LocalDate.of(2026, 5, 21), "First day"),
                holiday(LocalDate.of(2026, 6, 20), "Last day"),
                holiday(LocalDate.of(2026, 6, 21), "After")));

        Map<LocalDate, String> names = withRepo(repo).holidayNamesBetween(LocalDate.of(2026, 5, 21), LocalDate.of(2026, 6, 20));

        assertThat(names).containsOnlyKeys(LocalDate.of(2026, 5, 21), LocalDate.of(2026, 6, 20));
        assertThat(names.get(LocalDate.of(2026, 5, 21))).isEqualTo("First day");
    }

    @Test
    @DisplayName("a range across New Year reads both years")
    void acrossNewYear() {
        CompanyHolidayRepository repo = mock(CompanyHolidayRepository.class);
        when(repo.findByYearAndDeletedAtIsNullOrderByDateAsc(2025)).thenReturn(List.of(holiday(LocalDate.of(2025, 12, 25), "Christmas")));
        when(repo.findByYearAndDeletedAtIsNullOrderByDateAsc(2026)).thenReturn(List.of(holiday(LocalDate.of(2026, 1, 15), "Pongal")));

        Map<LocalDate, String> names = withRepo(repo).holidayNamesBetween(LocalDate.of(2025, 12, 21), LocalDate.of(2026, 1, 20));

        assertThat(names).containsOnlyKeys(LocalDate.of(2025, 12, 25), LocalDate.of(2026, 1, 15));
        verify(repo).findByYearAndDeletedAtIsNullOrderByDateAsc(2025);
        verify(repo).findByYearAndDeletedAtIsNullOrderByDateAsc(2026);
    }

    @Test
    @DisplayName("a holiday without a name is still reported, as 'Holiday'")
    void blankName() {
        CompanyHolidayRepository repo = mock(CompanyHolidayRepository.class);
        when(repo.findByYearAndDeletedAtIsNullOrderByDateAsc(2026)).thenReturn(List.of(holiday(LocalDate.of(2026, 5, 27), "  ")));

        assertThat(withRepo(repo).holidayNamesBetween(LocalDate.of(2026, 5, 21), LocalDate.of(2026, 6, 20)))
                .containsEntry(LocalDate.of(2026, 5, 27), "Holiday");
    }

    @Test
    @DisplayName("the names agree with isHoliday on every day of the cycle")
    void agreesWithIsHoliday() {
        CompanyHolidayRepository repo = mock(CompanyHolidayRepository.class);
        when(repo.findByYearAndDeletedAtIsNullOrderByDateAsc(2026)).thenReturn(List.of(
                holiday(LocalDate.of(2026, 5, 27), "Bakrid"), holiday(LocalDate.of(2026, 6, 10), "Local")));
        PayPeriodCalculator c = withRepo(repo);
        LocalDate from = LocalDate.of(2026, 5, 21), to = LocalDate.of(2026, 6, 20);

        Map<LocalDate, String> names = c.holidayNamesBetween(from, to);

        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            assertThat(names.containsKey(d)).as(d.toString()).isEqualTo(c.isHoliday(d));
        }
    }

    @Test
    @DisplayName("without a holiday table the built-in 2026 list is used, as isHoliday does")
    void staticFallback_whenNoRepo() {
        PayPeriodCalculator c = new PayPeriodCalculator();

        Map<LocalDate, String> names = c.holidayNamesBetween(LocalDate.of(2026, 5, 21), LocalDate.of(2026, 6, 20));

        assertThat(names).containsOnlyKeys(LocalDate.of(2026, 5, 27));
        assertThat(c.isHoliday(LocalDate.of(2026, 5, 27))).isTrue();
    }

    @Test
    @DisplayName("when the table cannot be read, the built-in list is used and nothing partial leaks through")
    void staticFallback_whenRepoFails() {
        CompanyHolidayRepository repo = mock(CompanyHolidayRepository.class);
        when(repo.findByYearAndDeletedAtIsNullOrderByDateAsc(2025)).thenReturn(List.of(holiday(LocalDate.of(2025, 12, 25), "Christmas")));
        when(repo.findByYearAndDeletedAtIsNullOrderByDateAsc(2026)).thenThrow(new RuntimeException("db down"));

        Map<LocalDate, String> names = withRepo(repo).holidayNamesBetween(LocalDate.of(2025, 12, 21), LocalDate.of(2026, 1, 20));

        assertThat(names).containsOnlyKeys(LocalDate.of(2026, 1, 14), LocalDate.of(2026, 1, 15));   // the built-in list only
    }

    @Test
    @DisplayName("an empty or reversed range, or missing dates, gives no names and reads nothing")
    void emptyRanges() {
        CompanyHolidayRepository repo = mock(CompanyHolidayRepository.class);
        PayPeriodCalculator c = withRepo(repo);

        assertThat(c.holidayNamesBetween(null, LocalDate.of(2026, 6, 20))).isEmpty();
        assertThat(c.holidayNamesBetween(LocalDate.of(2026, 6, 20), null)).isEmpty();
        assertThat(c.holidayNamesBetween(LocalDate.of(2026, 6, 20), LocalDate.of(2026, 5, 21))).isEmpty();
        verify(repo, never()).findByYearAndDeletedAtIsNullOrderByDateAsc(anyInt());
    }
}
