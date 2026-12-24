package com.ofps.service;

import com.ofps.model.IncomeTaxSlab;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.PtSlab;
import com.ofps.repository.IncomeTaxConfigRepository;
import com.ofps.repository.IncomeTaxSlabRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PtSlabRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A financial year with a PAID payroll run is closed to rate changes.
 *
 * <p>PAID is terminal and immutable, and those payslips were computed against the rates in
 * force at the time. Editing the rates afterwards recomputes nothing — it just makes the
 * stored configuration stop describing the payslips actually issued, so the next reissued
 * payslip or Form 16 would be restated under rates nobody was paid against.
 *
 * <p>The rejection tests here follow the TAX-003 discipline deliberately: each asserts BOTH
 * that the edit was refused AND that the stored ladder is untouched. A guard that rejects
 * the save after wiping the old rows would be worse than no guard at all, and a test that
 * only checked the error message would pass while that happened.
 */
class TaxYearLockTest {

    private static final String LOCKED_FY = "2025-26";
    private static final String OPEN_FY   = "2026-27";

    private PayrollRunRepository runRepo;
    private TaxYearLockService lock;

    @BeforeEach
    void setUp() {
        runRepo = mock(PayrollRunRepository.class);
        lock = new TaxYearLockService(runRepo);
    }

    private PayrollRun paidRun(String periodLabel, LocalDate payDate) {
        PayrollRun r = new PayrollRun();
        r.setStatus(PayrollRunStatus.PAID);
        r.setPeriodLabel(periodLabel);
        r.setPayDate(payDate);
        return r;
    }

    private void withPaidRuns(PayrollRun... runs) {
        when(runRepo.findByStatus(PayrollRunStatus.PAID)).thenReturn(Arrays.asList(runs));
    }

    // ── Which year a run belongs to ───────────────────────────────────────────

    @Test
    @DisplayName("a run paid in March falls in the financial year that is ending, not the next one")
    void marchRunBelongsToClosingYear() {
        withPaidRuns(paidRun("MAR 2026", LocalDate.of(2026, 3, 31)));
        assertThat(lock.isLocked("2025-26")).isTrue();
        assertThat(lock.isLocked("2026-27")).isFalse();
    }

    @Test
    @DisplayName("a run paid in April opens the new financial year")
    void aprilRunBelongsToNewYear() {
        withPaidRuns(paidRun("APR 2026", LocalDate.of(2026, 4, 30)));
        assertThat(lock.isLocked("2026-27")).isTrue();
        assertThat(lock.isLocked("2025-26")).isFalse();
    }

    @Test
    @DisplayName("a run with no payDate falls back to cycleEnd")
    void fallsBackToCycleEnd() {
        PayrollRun r = new PayrollRun();
        r.setStatus(PayrollRunStatus.PAID);
        r.setCycleEnd(LocalDate.of(2025, 6, 20));
        withPaidRuns(r);
        assertThat(lock.isLocked("2025-26")).isTrue();
    }

    @Test
    @DisplayName("a legacy run carrying only month/year is still datable")
    void fallsBackToLegacyMonthAndYear() {
        PayrollRun r = new PayrollRun();
        r.setStatus(PayrollRunStatus.PAID);
        r.setMonth("JANUARY");
        r.setYear(2026);
        withPaidRuns(r);
        assertThat(lock.isLocked("2025-26")).isTrue();
    }

    @Test
    @DisplayName("an undatable run locks nothing rather than locking every year")
    void undatableRunLocksNothing() {
        PayrollRun r = new PayrollRun();
        r.setStatus(PayrollRunStatus.PAID);
        withPaidRuns(r);
        assertThat(lock.isLocked("2025-26")).isFalse();
        assertThat(lock.isLocked("2026-27")).isFalse();
    }

    // ── The reason shown to the admin ─────────────────────────────────────────

    @Test
    @DisplayName("the lock reason names the paid periods and points at the next year")
    void lockReasonIsActionable() {
        withPaidRuns(paidRun("APR 2025", LocalDate.of(2025, 4, 30)),
                     paidRun("MAY 2025", LocalDate.of(2025, 5, 31)));

        assertThat(lock.lockReason(LOCKED_FY))
                .contains("FY 2025-26 has already been paid")
                .contains("APR 2025")
                .contains("MAY 2025")
                .contains("next financial year");
        assertThat(lock.lockReason(OPEN_FY)).isNull();
    }

    @Test
    @DisplayName("runs that are not PAID yet do not close the year")
    void unpaidRunsDoNotLock() {
        // The repository is only ever asked for PAID runs; an APPROVED run is not returned.
        when(runRepo.findByStatus(PayrollRunStatus.PAID)).thenReturn(List.of());
        assertThat(lock.isLocked(LOCKED_FY)).isFalse();
        assertThat(lock.lockReason(LOCKED_FY)).isNull();
    }

    // ── Income tax: rejected, and nothing written ─────────────────────────────

    @Test
    @DisplayName("an unconfirmed edit to a paid year is refused and preserves the stored ladder")
    void incomeTaxEditOnClosedYearRejectedAndPreserved() {
        withPaidRuns(paidRun("APR 2025", LocalDate.of(2025, 4, 30)));

        IncomeTaxSlabRepository slabRepo = mock(IncomeTaxSlabRepository.class);
        IncomeTaxConfigRepository cfgRepo = mock(IncomeTaxConfigRepository.class);
        List<IncomeTaxSlab> stored = new ArrayList<>(List.of(
                incomeSlab(0, 400_000L, 0), incomeSlab(400_001, null, 5)));
        when(slabRepo.findByRegimeAndFinancialYearAndActiveOrderByMinIncomeAsc(
                anyString(), anyString(), any())).thenReturn(stored);

        IncomeTaxConfigService svc = new IncomeTaxConfigService(
                slabRepo, cfgRepo, mock(com.ofps.repository.IncomeTaxDeductionRepository.class), lock, mock(TaxAuditService.class));

        // A perfectly valid ladder — it is the closed year, not the ladder, that is refused.
        List<IncomeTaxSlab> validLadder = Arrays.asList(
                incomeSlab(0, 500_000L, 0), incomeSlab(500_001, null, 10));

        assertThatThrownBy(() -> svc.replaceSlabs("NEW", LOCKED_FY, validLadder, "admin", false))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("has already been paid");

        verify(slabRepo, never()).deleteAll(any());
        verify(slabRepo, never()).saveAll(any());
        assertThat(svc.getSlabs("NEW", LOCKED_FY))
                .extracting(IncomeTaxSlab::getMinIncome, IncomeTaxSlab::getMaxIncome,
                            IncomeTaxSlab::getRatePercent)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                BigDecimal.valueOf(0), BigDecimal.valueOf(400_000), BigDecimal.valueOf(0)),
                        org.assertj.core.groups.Tuple.tuple(
                                BigDecimal.valueOf(400_001), null, BigDecimal.valueOf(5)));
    }

    @Test
    @DisplayName("an open year still accepts the same income-tax edit")
    void incomeTaxEditOnOpenYearSucceeds() {
        withPaidRuns(paidRun("APR 2025", LocalDate.of(2025, 4, 30)));   // locks 2025-26 only

        IncomeTaxSlabRepository slabRepo = mock(IncomeTaxSlabRepository.class);
        when(slabRepo.findByRegimeAndFinancialYearAndActiveOrderByMinIncomeAsc(
                anyString(), anyString(), any())).thenReturn(new ArrayList<>());
        when(slabRepo.saveAll(any())).thenAnswer(i -> i.getArgument(0));

        IncomeTaxConfigService svc = new IncomeTaxConfigService(
                slabRepo, mock(IncomeTaxConfigRepository.class), mock(com.ofps.repository.IncomeTaxDeductionRepository.class), lock, mock(TaxAuditService.class));

        assertThatCode(() -> svc.replaceSlabs("NEW", OPEN_FY,
                Arrays.asList(incomeSlab(0, 500_000L, 0), incomeSlab(500_001, null, 10)),
                "admin", false))
                .doesNotThrowAnyException();
        verify(slabRepo).saveAll(any());
    }

    @Test
    @DisplayName("a CONFIRMED edit to a paid year goes through — the lock is a speed bump, not a wall")
    void confirmedEditOnPaidYearIsAllowed() {
        // A rate revision that applies within a running financial year is a real operation.
        // Refusing it outright does not prevent it, it just moves it to hand-written SQL where
        // there is no validation and no audit trail. So: confirm, then proceed, then record.
        withPaidRuns(paidRun("APR 2025", LocalDate.of(2025, 4, 30)));

        IncomeTaxSlabRepository slabRepo = mock(IncomeTaxSlabRepository.class);
        when(slabRepo.findByRegimeAndFinancialYearAndActiveOrderByMinIncomeAsc(
                anyString(), anyString(), any())).thenReturn(new ArrayList<>());
        when(slabRepo.saveAll(any())).thenAnswer(i -> i.getArgument(0));
        TaxAuditService audit = mock(TaxAuditService.class);

        IncomeTaxConfigService svc = new IncomeTaxConfigService(
                slabRepo, mock(IncomeTaxConfigRepository.class), mock(com.ofps.repository.IncomeTaxDeductionRepository.class), lock, audit);

        assertThatCode(() -> svc.replaceSlabs("NEW", LOCKED_FY,
                Arrays.asList(incomeSlab(0, 500_000L, 0), incomeSlab(500_001, null, 10)),
                "admin", true))
                .doesNotThrowAnyException();

        verify(slabRepo).saveAll(any());
        // And the audit entry must mark it as a paid-year change — that record is what
        // replaces the old hard block, so it is the assertion that matters most here.
        verify(audit).recordIncomeTaxLadder(
                eq("NEW"), eq(LOCKED_FY), any(), any(), eq("admin"), eq(true));
    }

    @Test
    @DisplayName("an ordinary edit to an open year is not flagged as a paid-year change")
    void openYearEditIsNotFlagged() {
        withPaidRuns(paidRun("APR 2025", LocalDate.of(2025, 4, 30)));

        IncomeTaxSlabRepository slabRepo = mock(IncomeTaxSlabRepository.class);
        when(slabRepo.findByRegimeAndFinancialYearAndActiveOrderByMinIncomeAsc(
                anyString(), anyString(), any())).thenReturn(new ArrayList<>());
        when(slabRepo.saveAll(any())).thenAnswer(i -> i.getArgument(0));
        TaxAuditService audit = mock(TaxAuditService.class);

        new IncomeTaxConfigService(slabRepo, mock(IncomeTaxConfigRepository.class), mock(com.ofps.repository.IncomeTaxDeductionRepository.class), lock, audit)
                .replaceSlabs("NEW", OPEN_FY,
                        Arrays.asList(incomeSlab(0, 500_000L, 0), incomeSlab(500_001, null, 10)),
                        "admin", false);

        verify(audit).recordIncomeTaxLadder(
                eq("NEW"), eq(OPEN_FY), any(), any(), eq("admin"), eq(false));
    }

    // ── Professional tax: same guard, same guarantee ──────────────────────────

    @Test
    @DisplayName("a closed year refuses a PT ladder edit and preserves the stored one")
    void ptEditOnClosedYearRejectedAndPreserved() {
        withPaidRuns(paidRun("APR 2025", LocalDate.of(2025, 4, 30)));

        PtSlabRepository ptRepo = mock(PtSlabRepository.class);
        List<PtSlab> stored = new ArrayList<>(List.of(
                ptSlab(0, BigDecimal.valueOf(15_000), 0),
                ptSlab(15_001, null, 200)));
        when(ptRepo.findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc(
                anyString(), anyString(), anyBoolean())).thenReturn(stored);

        PtSlabService svc = new PtSlabService(ptRepo, lock, mock(TaxAuditService.class));

        assertThatThrownBy(() -> svc.replaceAllSlabs(
                Arrays.asList(ptSlab(0, BigDecimal.valueOf(30_000), 0), ptSlab(30_001, null, 250)),
                LOCKED_FY, "admin", false))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("has already been paid");

        verify(ptRepo, never()).deleteAll(any());
        verify(ptRepo, never()).saveAll(any());
        assertThat(svc.getActiveSlabs(LOCKED_FY))
                .extracting(PtSlab::getMinSalary, PtSlab::getMonthlyPt)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(BigDecimal.valueOf(0), BigDecimal.valueOf(0)),
                        org.assertj.core.groups.Tuple.tuple(BigDecimal.valueOf(15_001), BigDecimal.valueOf(200)));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private IncomeTaxSlab incomeSlab(long min, Long max, long rate) {
        IncomeTaxSlab s = new IncomeTaxSlab();
        s.setMinIncome(BigDecimal.valueOf(min));
        s.setMaxIncome(max == null ? null : BigDecimal.valueOf(max));
        s.setRatePercent(BigDecimal.valueOf(rate));
        return s;
    }

    private PtSlab ptSlab(long min, BigDecimal max, long pt) {
        PtSlab s = new PtSlab();
        s.setMinSalary(BigDecimal.valueOf(min));
        s.setMaxSalary(max);
        s.setMonthlyPt(BigDecimal.valueOf(pt));
        return s;
    }
}
