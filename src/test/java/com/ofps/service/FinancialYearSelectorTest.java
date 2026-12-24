package com.ofps.service;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.IncomeTaxConfigRepository;
import com.ofps.repository.IncomeTaxSlabRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Which financial years the selector offers, and when.
 *
 * <p>The rule has been through two corrections and both are worth remembering, because the
 * second was caused by the first.
 *
 * <p>Originally the selector listed only years that already had rates. Editing a paid year
 * was refused outright, and since a Finance Act lands partway through a year that is already
 * part-paid, every listed year was frozen — no Edit button was reachable anywhere and the
 * feature was the read-only page it had been built to replace.
 *
 * <p>The reflex fix was to always offer the NEXT year, giving the buttons somewhere to live.
 * That treated the symptom: the real mistake was refusing paid years at all, and once that
 * became a confirmation instead of a refusal, a permanently offered future year was left
 * behind as an option nobody could say anything true about — in July, FY 2027-28 is nine
 * months away and unannounced.
 *
 * <p>So it is offered only in the closing quarter (Jan–Mar), when the Budget has been
 * presented and entering next year's rates is a real task, plus whenever it already has
 * rates of its own.
 */
class FinancialYearSelectorTest {

    private IncomeTaxConfigService service(List<String> configuredYears) {
        IncomeTaxSlabRepository slabRepo = mock(IncomeTaxSlabRepository.class);
        when(slabRepo.findDistinctFinancialYears()).thenReturn(configuredYears);
        return new IncomeTaxConfigService(
                slabRepo, mock(IncomeTaxConfigRepository.class),
                mock(com.ofps.repository.IncomeTaxDeductionRepository.class),
                mock(TaxYearLockService.class), mock(TaxAuditService.class));
    }

    @Test
    @DisplayName("nextFinancialYear rolls the label over correctly, including across a decade")
    void nextFinancialYearLabels() {
        assertThat(IncomeTaxConfigService.nextFinancialYear("2025-26")).isEqualTo("2026-27");
        assertThat(IncomeTaxConfigService.nextFinancialYear("2026-27")).isEqualTo("2027-28");
        assertThat(IncomeTaxConfigService.nextFinancialYear("2029-30")).isEqualTo("2030-31");
        assertThat(IncomeTaxConfigService.nextFinancialYear("1999-00")).isEqualTo("2000-01");
    }

    @Test
    @DisplayName("the year about to begin is offered in the closing quarter, when the Budget is out")
    void nextYearOfferedInClosingQuarter() {
        // 10 Feb 2027: FY 2026-27 is ending, the Union Budget for 2027-28 was presented on
        // 1 February, and entering next year's rates before 1 April is a real task.
        LocalDate february = LocalDate.of(2027, 2, 10);
        assertThat(service(List.of("2026-27")).availableYears(february))
                .containsExactly("2027-28", "2026-27");
    }

    @Test
    @DisplayName("it is NOT offered mid-year, when no Finance Act exists to enter")
    void nextYearNotOfferedMidYear() {
        // 29 July 2026 — the state the page was actually in. FY 2027-28 begins in nine
        // months and nothing has been announced about it, so offering it was noise left
        // over from when a paid year could not be edited at all.
        LocalDate july = LocalDate.of(2026, 7, 29);
        assertThat(service(List.of("2026-27", "2025-26")).availableYears(july))
                .containsExactly("2026-27", "2025-26")
                .doesNotContain("2027-28");
    }

    @Test
    @DisplayName("a year that already has rates stays listed outside the window")
    void configuredFutureYearRemainsReachable() {
        // Rates entered in February must not vanish from the selector in April.
        LocalDate july = LocalDate.of(2026, 7, 29);
        assertThat(service(List.of("2027-28", "2026-27")).availableYears(july))
                .contains("2027-28");
    }

    @Test
    @DisplayName("March is inside the window, April is not")
    void windowBoundaries() {
        assertThat(service(List.of()).availableYears(LocalDate.of(2027, 3, 31)))
                .contains("2027-28");
        assertThat(service(List.of()).availableYears(LocalDate.of(2027, 4, 1)))
                .doesNotContain("2028-29");
    }

    @Test
    @DisplayName("years are newest-first and never duplicated")
    void yearsAreSortedAndUnique() {
        String current = IncomeTaxConfigService.financialYearOf(LocalDate.now());
        // The current year is already configured — it must not appear twice.
        List<String> years = service(List.of(current, "2025-26")).availableYears();

        assertThat(years)
                .isSortedAccordingTo(Comparator.reverseOrder())
                .doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("with nothing configured at all, the selector still offers the current year")
    void emptyConfigurationStillOffersTheCurrentYear() {
        LocalDate july = LocalDate.of(2026, 7, 29);
        assertThat(service(List.of()).availableYears(july)).containsExactly("2026-27");
    }

    @Test
    @DisplayName("a fully paid year is still editable, so the selector needs no escape hatch")
    void aPaidYearRemainsEditableOnceAcknowledged() {
        // This replaces an earlier test asserting that some UNLOCKED year must always be
        // offered. That invariant existed only while a paid year was refused outright, which
        // is what forced a future year into the selector as the sole editable option. A paid
        // year now takes a confirmation instead, so the honest invariant is this one: every
        // year on offer can be edited, and no extra year needs manufacturing to make that so.
        PayrollRun paid = new PayrollRun();
        paid.setStatus(PayrollRunStatus.PAID);
        paid.setPeriodLabel("APR 2026");
        paid.setPayDate(LocalDate.of(2026, 4, 30));

        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        when(runRepo.findByStatus(PayrollRunStatus.PAID)).thenReturn(List.of(paid));
        TaxYearLockService lock = new TaxYearLockService(runRepo);

        assertThat(lock.isLocked("2026-27"))
                .as("precondition: the current year has been paid")
                .isTrue();

        // Refused without acknowledgement...
        assertThatThrownBy(() -> lock.assertEditable("2026-27", false))
                .hasMessageContaining("has already been paid");
        // ...and accepted with it. No future year required.
        assertThatCode(() -> lock.assertEditable("2026-27", true)).doesNotThrowAnyException();

        assertThat(service(List.of("2026-27")).availableYears(LocalDate.of(2026, 7, 29)))
                .containsExactly("2026-27");
    }
}
