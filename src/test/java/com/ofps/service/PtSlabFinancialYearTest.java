package com.ofps.service;

import com.ofps.model.PtSlab;
import com.ofps.repository.PtSlabRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Professional tax is now resolved by financial year instead of a hardcoded "2025-26".
 *
 * <p>The year had always been stored on the row but never read, so the Taxes page could
 * offer a year selector that PT quietly ignored — the FY selector would have meant one
 * thing for income tax and nothing at all for PT.
 *
 * <p>Resolving the year without a fallback would have been worse than the fiction: an
 * unconfigured year matches no slab and {@code computePtForSalary} returns zero, which is
 * exactly the silent "charged nothing" failure the ladder validation exists to prevent.
 * The carry-forward below is what makes the change safe, and
 * {@link #carriedForwardYearComputesTheSamePt()} is the assertion that pins it.
 */
class PtSlabFinancialYearTest {

    private PtSlabRepository repo;
    private PtSlabService svc;

    /** The real AP ladder, as seeded for FY 2025-26. */
    private final List<PtSlab> apLadder = List.of(
            slab(0, BigDecimal.valueOf(15_000), 0),
            slab(15_001, BigDecimal.valueOf(20_000), 150),
            slab(20_001, null, 200));

    @BeforeEach
    void setUp() {
        repo = mock(PtSlabRepository.class);
        svc = new PtSlabService(repo, mock(TaxYearLockService.class), mock(TaxAuditService.class));
    }

    private PtSlab slab(long min, BigDecimal max, long pt) {
        PtSlab s = new PtSlab();
        s.setMinSalary(BigDecimal.valueOf(min));
        s.setMaxSalary(max);
        s.setMonthlyPt(BigDecimal.valueOf(pt));
        return s;
    }

    /** Only {@code configuredYear} has a ladder; every other year reads empty. */
    private void onlyConfigured(String configuredYear) {
        when(repo.findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc(
                any(), any(), anyBoolean())).thenReturn(List.of());
        when(repo.findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc(
                eq("AP"), eq(configuredYear), eq(true))).thenReturn(apLadder);
        when(repo.findDistinctFinancialYears("AP")).thenReturn(List.of(configuredYear));
    }

    // ── Resolution ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a year with its own ladder resolves to itself")
    void configuredYearResolvesToItself() {
        onlyConfigured("2026-27");
        assertThat(svc.effectiveYear("2026-27")).isEqualTo("2026-27");
    }

    @Test
    @DisplayName("a year with no ladder inherits the most recent configured earlier year")
    void unconfiguredYearInheritsPreviousYear() {
        onlyConfigured("2025-26");
        assertThat(svc.effectiveYear("2026-27")).isEqualTo("2025-26");
        assertThat(svc.getActiveSlabs("2026-27")).hasSize(3);
    }

    @Test
    @DisplayName("the newest of several earlier years wins")
    void newestEarlierYearWins() {
        when(repo.findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc(
                any(), any(), anyBoolean())).thenReturn(List.of());
        // The repository returns years newest-first.
        when(repo.findDistinctFinancialYears("AP"))
                .thenReturn(List.of("2026-27", "2024-25", "2023-24"));
        assertThat(svc.effectiveYear("2027-28")).isEqualTo("2026-27");
    }

    @Test
    @DisplayName("a future year's rates are never borrowed for an earlier year")
    void neverBorrowsFromTheFuture() {
        when(repo.findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc(
                any(), any(), anyBoolean())).thenReturn(List.of());
        when(repo.findDistinctFinancialYears("AP")).thenReturn(List.of("2030-31"));

        // Nothing earlier exists, so it resolves to the asked-for year and finds no ladder —
        // visibly empty, rather than silently taxing 2024-25 at 2030-31's rates.
        assertThat(svc.effectiveYear("2024-25")).isEqualTo("2024-25");
        assertThat(svc.getActiveSlabs("2024-25")).isEmpty();
    }

    // ── The parity that makes migration V44 safe ──────────────────────────────

    @Test
    @DisplayName("a carried-forward year computes exactly the PT the source year does")
    void carriedForwardYearComputesTheSamePt() {
        // 2026-27 has no ladder of its own and inherits 2025-26's.
        onlyConfigured("2025-26");
        when(repo.findMatchingSlab(eq("AP"), eq("2025-26"), any()))
                .thenReturn(Optional.of(slab(20_001, null, 200)));

        BigDecimal source    = svc.computePtForSalary(BigDecimal.valueOf(45_000), "2025-26");
        BigDecimal inherited = svc.computePtForSalary(BigDecimal.valueOf(45_000), "2026-27");

        assertThat(inherited).isEqualByComparingTo(source);
        assertThat(inherited).isEqualByComparingTo(BigDecimal.valueOf(200));
    }

    @Test
    @DisplayName("an unmatched salary yields zero rather than throwing")
    void unmatchedSalaryYieldsZero() {
        onlyConfigured("2025-26");
        when(repo.findMatchingSlab(any(), any(), any())).thenReturn(Optional.empty());
        assertThat(svc.computePtForSalary(BigDecimal.valueOf(45_000)))
                .isEqualByComparingTo(BigDecimal.ZERO);
    }

    // ── Editing an inherited year ─────────────────────────────────────────────

    @Test
    @DisplayName("editing an inherited year creates that year's own ladder, not a rewrite of the older one")
    void editWritesToTheSelectedYearNotTheInheritedOne() {
        onlyConfigured("2025-26");
        when(repo.saveAll(any())).thenAnswer(i -> i.getArgument(0));

        List<PtSlab> newLadder = new ArrayList<>(List.of(
                slab(0, BigDecimal.valueOf(25_000), 0),
                slab(25_001, null, 250)));

        svc.replaceAllSlabs(newLadder, "2026-27", "admin", false);

        // Every saved row carries the year the admin selected. Writing them to 2025-26 —
        // the year being inherited from — would silently restate a year other people's
        // payslips were computed under.
        assertThat(newLadder).allSatisfy(s ->
                assertThat(s.getFinancialYear()).isEqualTo("2026-27"));
        verify(repo).saveAll(any());
    }

    @Test
    @DisplayName("availableYears offers the current year even with nothing configured")
    void availableYearsNeverEmpty() {
        when(repo.findDistinctFinancialYears("AP")).thenReturn(List.of());
        assertThat(svc.availableYears(java.time.LocalDate.of(2026, 7, 29)))
                .containsExactly("2026-27");
    }

    @Test
    @DisplayName("PT offers the coming year on the same Jan–Mar rule as income tax")
    void nextYearOfferedOnlyInTheClosingQuarter() {
        // The two selectors sit on one page under one control, so they have to agree about
        // which years exist. See FinancialYearSelectorTest for why the window is Jan–Mar.
        when(repo.findDistinctFinancialYears("AP")).thenReturn(List.of("2025-26"));

        assertThat(svc.availableYears(java.time.LocalDate.of(2027, 2, 10)))
                .contains("2027-28")
                .isSortedAccordingTo(java.util.Comparator.reverseOrder())
                .doesNotHaveDuplicates();

        assertThat(svc.availableYears(java.time.LocalDate.of(2026, 7, 29)))
                .containsExactly("2026-27", "2025-26")
                .doesNotContain("2027-28");
    }
}
