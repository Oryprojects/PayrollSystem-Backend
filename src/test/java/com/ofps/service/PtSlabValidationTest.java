package com.ofps.service;

import com.ofps.model.PtSlab;
import com.ofps.repository.PtSlabRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA bug TAX-003 — overlapping slabs were accepted, and the original ladder was lost when
 * the save failed.
 *
 * <p>The second symptom is the dangerous one: a rejected save must leave the stored slabs
 * exactly as they were, on the table that decides everyone's deduction. Every rejection
 * case below therefore asserts BOTH that the save was refused AND that nothing was
 * deleted or written — a test that only checked the message would keep passing while the
 * data was being destroyed.
 *
 * <p>{@code PUT /api/settings/pt-slabs} is already exposed to ADMIN, so these are live
 * inputs, not hypothetical ones.
 */
class PtSlabValidationTest {

    private PtSlabService svc;
    private PtSlabRepository repo;
    private TaxYearLockService yearLock;
    private List<PtSlab> stored;

    @BeforeEach
    void setUp() {
        repo = mock(PtSlabRepository.class);
        // Unlocked by default — these cases are about the ladder's own invariants. The
        // closed-year guard is exercised separately in TaxYearLockTest.
        yearLock = mock(TaxYearLockService.class);

        // The real AP FY 2025-26 ladder, as it sits in the database.
        stored = new ArrayList<>(List.of(
                slab(0, 15_000, 0),
                slab(15_001, 20_000, 150),
                openSlab(20_001, 200)));

        when(repo.findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc(
                anyString(), anyString(), anyBoolean()))
                .thenReturn(stored);
        when(repo.saveAll(any())).thenAnswer(i -> i.getArgument(0));

        svc = new PtSlabService(repo, yearLock, mock(TaxAuditService.class));
    }

    /** Bounded slab. */
    private PtSlab slab(long min, long max, long pt) {
        return build(min, BigDecimal.valueOf(max), pt);
    }

    /** Open-ended slab (no upper limit) — the highest band. */
    private PtSlab openSlab(long min, long pt) {
        return build(min, null, pt);
    }

    private PtSlab build(long min, BigDecimal max, long pt) {
        PtSlab s = new PtSlab();
        s.setMinSalary(BigDecimal.valueOf(min));
        s.setMaxSalary(max);
        s.setMonthlyPt(BigDecimal.valueOf(pt));
        return s;
    }

    /** Refused with a 422, and — the assertion that matters — nothing was written. */
    private void assertRejectedAndOriginalPreserved(List<PtSlab> ladder, String expectedMessage) {
        assertThatThrownBy(() -> svc.replaceAllSlabs(ladder))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY))
                .hasMessageContaining(expectedMessage);

        verify(repo, never()).deleteAll(any());
        verify(repo, never()).saveAll(any());
        verify(repo, never()).save(any());

        // And the ladder still on record is untouched.
        assertThat(svc.getActiveSlabs())
                .extracting(PtSlab::getMinSalary, PtSlab::getMaxSalary, PtSlab::getMonthlyPt)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(BigDecimal.valueOf(0), BigDecimal.valueOf(15_000), BigDecimal.valueOf(0)),
                        org.assertj.core.groups.Tuple.tuple(BigDecimal.valueOf(15_001), BigDecimal.valueOf(20_000), BigDecimal.valueOf(150)),
                        org.assertj.core.groups.Tuple.tuple(BigDecimal.valueOf(20_001), null, BigDecimal.valueOf(200)));
    }

    // ── The reported defect ───────────────────────────────────────────────────

    @Test
    @DisplayName("TAX-003: the exact reported overlap is blocked and the original ladder survives")
    void reportedOverlapIsBlockedAndOriginalPreserved() {
        // Slab 1: ₹0–₹5,00,000 · Slab 2: ₹4,00,000–₹10,00,000 → ₹4,00,000–₹5,00,000 is claimed twice.
        assertRejectedAndOriginalPreserved(
                Arrays.asList(slab(0, 500_000, 0), slab(400_000, 1_000_000, 150)),
                "overlap detected");
    }

    // ── The three gaps the previous validator missed ──────────────────────────

    @Test
    @DisplayName("SLAB-2: an inverted band (from 5,00,000 to 4,00,000) is rejected")
    void invertedBandRejected() {
        assertRejectedAndOriginalPreserved(
                Arrays.asList(slab(0, 15_000, 0), slab(500_000, 400_000, 150)),
                "must be greater than");
    }

    @Test
    @DisplayName("SLAB-3: a ladder that does not start at 0 is rejected")
    void nonZeroStartRejected() {
        assertRejectedAndOriginalPreserved(
                Arrays.asList(slab(10_000, 20_000, 150), openSlab(20_001, 200)),
                "must start at 0");
    }

    @Test
    @DisplayName("SLAB-4: an open-ended slab in the middle of the ladder is rejected")
    void midLadderOpenEndedRejected() {
        assertRejectedAndOriginalPreserved(
                Arrays.asList(openSlab(0, 0), slab(20_001, 30_000, 200)),
                "must be the highest");
    }

    // ── The quieter sibling of an overlap ─────────────────────────────────────

    @Test
    @DisplayName("SLAB-5: a gap is rejected too — those salaries would be charged nothing")
    void gapRejected() {
        assertRejectedAndOriginalPreserved(
                Arrays.asList(slab(0, 15_000, 0), openSlab(18_000, 200)),
                "Gap between slabs");
    }

    // ── Remaining invariants ──────────────────────────────────────────────────

    @Test
    @DisplayName("SLAB-1: an empty ladder is rejected rather than zeroing PT for everyone")
    void emptyLadderRejected() {
        assertRejectedAndOriginalPreserved(List.of(), "at least one slab");
    }

    @Test
    @DisplayName("SLAB-6: a negative monthly PT is rejected")
    void negativePtRejected() {
        assertRejectedAndOriginalPreserved(
                Arrays.asList(slab(0, 15_000, 0), openSlab(15_001, -50)),
                "zero or more");
    }

    // ── The happy path still works ────────────────────────────────────────────

    @Test
    @DisplayName("a contiguous ladder starting at 0 and ending open saves normally")
    void validLadderSaves() {
        List<PtSlab> ladder = Arrays.asList(
                slab(0, 20_000, 0),
                slab(20_001, 40_000, 150),
                openSlab(40_001, 250));

        assertThatCode(() -> svc.replaceAllSlabs(ladder)).doesNotThrowAnyException();

        verify(repo).deleteAll(any());
        verify(repo).saveAll(any());
    }
}
