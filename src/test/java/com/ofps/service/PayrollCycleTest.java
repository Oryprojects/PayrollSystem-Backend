package com.ofps.service;

import com.ofps.model.CompanyPayrollSettings;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompanyHolidayRepository;
import com.ofps.repository.CompanyPayrollSettingsRepository;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pins the default 21→20 rolling pay cycle and the last-working-day pay date (the other cycles: PayCycleScheduleTest).
 *
 * Period boundaries are pure (no DB, nothing chosen → 21→20, cutoff on the 20th). Pay-date prepone uses a mocked
 * CompanyHolidayRepository to drive holiday cases deterministically. The run-window test
 * drives PayrollInitiateService with mocked repos and the REAL calculator to prove a run's
 * persisted attendance window equals its computed period. No Spring/Docker.
 *
 * (Flat @Test methods — not @Nested — so every case is reliably discovered by surefire.)
 */
class PayrollCycleTest {

    private PayPeriodCalculator bare() {
        return new PayPeriodCalculator(); // nothing chosen → cycle 21st..20th, cutoff 20
    }

    private PayPeriodCalculator withHolidays(CompanyHolidayRepository repo) {
        PayPeriodCalculator c = new PayPeriodCalculator();
        ReflectionTestUtils.setField(c, "holidayRepo", repo);
        return c;
    }

    // ─── Period boundaries ────────────────────────────────────────────────────

    @Test
    @DisplayName("Period: June pay-month → 21 May .. 20 Jun (fixed business rule)")
    void period_june() {
        PayPeriodCalculator c = bare();
        assertThat(c.getPayPeriodStart(6, 2026)).isEqualTo(LocalDate.of(2026, 5, 21));
        assertThat(c.getPayPeriodEnd(6, 2026)).isEqualTo(LocalDate.of(2026, 6, 20));
    }

    @Test
    @DisplayName("Period: January pay-month → 21 Dec(prev year) .. 20 Jan (year boundary)")
    void period_januaryYearBoundary() {
        PayPeriodCalculator c = bare();
        assertThat(c.getPayPeriodStart(1, 2026)).isEqualTo(LocalDate.of(2025, 12, 21));
        assertThat(c.getPayPeriodEnd(1, 2026)).isEqualTo(LocalDate.of(2026, 1, 20));
    }

    @Test
    @DisplayName("Period: every calendar day covered exactly once (start = prev cutoff + 1)")
    void period_contiguousNoGapNoOverlap() {
        PayPeriodCalculator c = bare();
        LocalDate junEnd   = c.getPayPeriodEnd(6, 2026);    // 20 Jun
        LocalDate julStart = c.getPayPeriodStart(7, 2026);  // 21 Jun
        assertThat(julStart).isEqualTo(junEnd.plusDays(1));
    }

    @Test
    @DisplayName("Cutoff: the cycle's last day, moved back off a weekend")
    void cutoff_operationalDeadline() {
        // Default cycle ends the 20th. 20 Jun 2026 is a Saturday → effective 19 Jun (Friday).
        PayPeriodCalculator c = bare();
        assertThat(c.getConfiguredCutoffDate(6, 2026)).isEqualTo(LocalDate.of(2026, 6, 20));
        assertThat(c.getEffectiveCutoffDate(6, 2026)).isEqualTo(LocalDate.of(2026, 6, 19));
    }

    // ─── Pay date (last working day, prepone) ───────────────────────────────────

    @Test
    @DisplayName("Pay date: last day is Saturday → prior Friday")
    void payDate_lastDayWeekend() {
        CompanyHolidayRepository holidays = mock(CompanyHolidayRepository.class); // no holidays
        // 31 Jan 2026 is a Saturday → pay date 30 Jan 2026 (Friday)
        assertThat(withHolidays(holidays).getSalaryDay(1, 2026)).isEqualTo(LocalDate.of(2026, 1, 30));
    }

    /** Holidays are read once per year (not once per day), so stub the per-year list. */
    private static void holidayOn(CompanyHolidayRepository repo, LocalDate date) {
        com.ofps.model.CompanyHoliday h = new com.ofps.model.CompanyHoliday();
        h.setDate(date);
        when(repo.findByYearAndDeletedAtIsNullOrderByDateAsc(date.getYear())).thenReturn(java.util.List.of(h));
    }

    @Test
    @DisplayName("Pay date: last working day is a holiday → prior working day")
    void payDate_lastWorkingDayHoliday() {
        CompanyHolidayRepository holidays = mock(CompanyHolidayRepository.class);
        // 30 Apr 2026 is a Thursday; mark it a holiday → pay date 29 Apr 2026 (Wednesday)
        holidayOn(holidays, LocalDate.of(2026, 4, 30));
        assertThat(withHolidays(holidays).getSalaryDay(4, 2026)).isEqualTo(LocalDate.of(2026, 4, 29));
    }

    @Test
    @DisplayName("Pay date: two consecutive non-working days at month end → cascade backward")
    void payDate_cascadesOverTwoNonWorkingDays() {
        CompanyHolidayRepository holidays = mock(CompanyHolidayRepository.class); // no holidays
        // 31 May 2026 = Sunday, 30 May = Saturday → cascade to 29 May 2026 (Friday)
        assertThat(withHolidays(holidays).getSalaryDay(5, 2026)).isEqualTo(LocalDate.of(2026, 5, 29));
    }

    @Test
    @DisplayName("Pay date: holiday on last working day cascades over the preceding weekend too")
    void payDate_holidayThenWeekendCascade() {
        CompanyHolidayRepository holidays = mock(CompanyHolidayRepository.class);
        // 29 May 2026 = Friday (holiday); 30/31 May = weekend → last working day = 28 May (Thursday)
        holidayOn(holidays, LocalDate.of(2026, 5, 29));
        assertThat(withHolidays(holidays).getSalaryDay(5, 2026)).isEqualTo(LocalDate.of(2026, 5, 28));
    }

    // ─── Run wiring ─────────────────────────────────────────────────────────────

    /** Initiate service wired to mocked repos and the REAL calculator. */
    private PayrollInitiateService initiateSvc(PayrollRunRepository runRepo) {
        PayrollInitiateService svc = new PayrollInitiateService();
        ReflectionTestUtils.setField(svc, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", bare());
        ReflectionTestUtils.setField(svc, "auditLogRepository", mock(PayrollAuditLogRepository.class));
        ReflectionTestUtils.setField(svc, "runResetService", mock(PayrollRunResetService.class));
        return svc;
    }

    /** No run yet for any cycle; save echoes the entity back. */
    private PayrollRunRepository emptyRunRepo() {
        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        when(runRepo.findByCycleStartAndCycleEnd(any(), any())).thenReturn(Optional.empty());
        when(runRepo.save(any(PayrollRun.class))).thenAnswer(inv -> inv.getArgument(0));
        return runRepo;
    }

    @Test
    @DisplayName("Run: initiated run's attendance window equals its computed period (+ pay date)")
    void run_windowEqualsComputedPeriod() {
        PayPeriodCalculator calc = bare(); // fixed 21..20, static holidays

        // 15 Jun 2026 — inside June's own pay month, so JUN 2026 is still open.
        PayrollRun run = initiateSvc(emptyRunRepo())
                .initiateRun("tester", "JUN 2026", LocalDate.of(2026, 6, 15));

        assertThat(run.getCycleStart()).isEqualTo(LocalDate.of(2026, 5, 21));
        assertThat(run.getCycleEnd()).isEqualTo(LocalDate.of(2026, 6, 20));
        assertThat(run.getCycleStart()).isEqualTo(calc.getPayPeriodStart(6, 2026));
        assertThat(run.getCycleEnd()).isEqualTo(calc.getPayPeriodEnd(6, 2026));
        assertThat(run.getPayDate()).isEqualTo(calc.getSalaryDay(6, 2026)); // last working day of Jun
    }

    // ─── Open vs closed periods ────────────────────────────────────────────────
    // The month being paid may be run through as many times as the team needs — a
    // second initiate is a no-op that hands the same run back, not a 409. Once the
    // pay date has passed the month is history and cannot be initiated at all.

    @Test
    @DisplayName("Open period: initiating twice returns the SAME run and creates nothing new")
    void openPeriod_initiateIsIdempotent() {
        PayrollRunRepository runRepo = emptyRunRepo();
        PayrollInitiateService svc = initiateSvc(runRepo);
        LocalDate today = LocalDate.of(2026, 7, 28); // JUL 2026 pay date is 31 Jul → open

        PayrollRun first = svc.initiateRun("tester", "JUL 2026", today);

        // Second call sees the run the first one created.
        when(runRepo.findByCycleStartAndCycleEnd(
                LocalDate.of(2026, 6, 21), LocalDate.of(2026, 7, 20)))
                .thenReturn(Optional.of(first));

        PayrollRun second = svc.initiateRun("tester", "JUL 2026", today);

        assertThat(second).isSameAs(first);
        verify(runRepo, times(1)).save(any(PayrollRun.class)); // no second row
    }

    @Test
    @DisplayName("Open period: the month AFTER the one due can still be initiated")
    void openPeriod_nextMonthAllowed() {
        PayrollRun run = initiateSvc(emptyRunRepo())
                .initiateRun("tester", "AUG 2026", LocalDate.of(2026, 7, 28));
        assertThat(run.getPeriodLabel()).isEqualTo("AUG 2026");
    }

    @Test
    @DisplayName("Closed period: pay date already passed → refused, even with no run for it")
    void closedPeriod_refused() {
        PayrollRunRepository runRepo = emptyRunRepo();
        // JUN 2026's pay date (30 Jun, a Tuesday) is behind 28 Jul 2026.
        assertThatThrownBy(() ->
                initiateSvc(runRepo).initiateRun("tester", "JUN 2026", LocalDate.of(2026, 7, 28)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("JUN 2026")
                .hasMessageContaining("closed");
        verify(runRepo, never()).save(any(PayrollRun.class));
    }

    @Test
    @DisplayName("Closed period: boundary — open ON the pay date, closed the day after")
    void closedPeriod_boundaryIsThePayDate() {
        PayrollInitiateService svc = initiateSvc(emptyRunRepo());
        LocalDate julPayDate = bare().getSalaryDay(7, 2026); // 31 Jul 2026 (Friday)

        assertThat(svc.isClosedPeriod(julPayDate, julPayDate)).isFalse();
        assertThat(svc.isClosedPeriod(julPayDate, julPayDate.plusDays(1))).isTrue();

        // …and the rule agrees with the suggestion, which rolls on the same pivot.
        assertThat(svc.suggestedPayMonth(julPayDate)).isEqualTo(java.time.YearMonth.of(2026, 7));
        assertThat(svc.suggestedPayMonth(julPayDate.plusDays(1))).isEqualTo(java.time.YearMonth.of(2026, 8));
    }

    // ─── Which pay month is being worked "today" ──────────────────────────────
    // Regression: the suggestion used to pivot on the CYCLE END (the 20th), so from the
    // 21st onward it jumped to the next month. That made 21→month-end — exactly when the
    // current month is computed, approved and paid — suggest M+1, and July 2026 became
    // impossible to initiate from 21 Jul (reported as "July is skipped, stuck on August").
    // It now pivots on the PAY DATE: stay on M until M has actually been paid.

    private PayrollInitiateService svcWithRealCalculator() {
        return svcWithRealCalculator(emptyRunRepo());
    }

    private PayrollInitiateService svcWithRealCalculator(PayrollRunRepository runRepo) {
        PayrollInitiateService svc = new PayrollInitiateService();
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", bare());
        ReflectionTestUtils.setField(svc, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(svc, "auditLogRepository", mock(PayrollAuditLogRepository.class));
        ReflectionTestUtils.setField(svc, "runResetService", mock(PayrollRunResetService.class));
        return svc;
    }

    @Test
    @DisplayName("Suggestion: 27 Jul 2026 (after cutoff, before pay date) → JULY, not August")
    void suggested_afterCutoffBeforePayDate_staysOnCurrentMonth() {
        assertThat(svcWithRealCalculator().suggestedPayMonth(LocalDate.of(2026, 7, 27)))
                .isEqualTo(java.time.YearMonth.of(2026, 7));
    }

    @Test
    @DisplayName("Suggestion: 21 Jul 2026 (day after cutoff) → still JULY")
    void suggested_dayAfterCutoff_staysOnCurrentMonth() {
        assertThat(svcWithRealCalculator().suggestedPayMonth(LocalDate.of(2026, 7, 21)))
                .isEqualTo(java.time.YearMonth.of(2026, 7));
    }

    @Test
    @DisplayName("Suggestion: 15 Jul 2026 (before cutoff) → JULY")
    void suggested_beforeCutoff_isCurrentMonth() {
        assertThat(svcWithRealCalculator().suggestedPayMonth(LocalDate.of(2026, 7, 15)))
                .isEqualTo(java.time.YearMonth.of(2026, 7));
    }

    @Test
    @DisplayName("Suggestion: on the pay date itself (31 Jul 2026, a Friday) → still JULY")
    void suggested_onPayDate_staysOnCurrentMonth() {
        // 31 Jul 2026 is a Friday, so it is the last working day = July's pay date.
        assertThat(bare().getSalaryDay(7, 2026)).isEqualTo(LocalDate.of(2026, 7, 31));
        assertThat(svcWithRealCalculator().suggestedPayMonth(LocalDate.of(2026, 7, 31)))
                .isEqualTo(java.time.YearMonth.of(2026, 7));
    }

    @Test
    @DisplayName("Suggestion: 1 Aug 2026 (July already paid) → rolls to AUGUST")
    void suggested_afterPayDate_rollsToNextMonth() {
        assertThat(svcWithRealCalculator().suggestedPayMonth(LocalDate.of(2026, 8, 1)))
                .isEqualTo(java.time.YearMonth.of(2026, 8));
    }

    @Test
    @DisplayName("Suggestion: year boundary — 1 Jan 2027 stays on JAN 2027")
    void suggested_yearBoundary() {
        assertThat(svcWithRealCalculator().suggestedPayMonth(LocalDate.of(2027, 1, 1)))
                .isEqualTo(java.time.YearMonth.of(2027, 1));
    }

    @Test
    @DisplayName("Suggestion: 31 Dec 2026 after Dec pay date → rolls into JAN 2027")
    void suggested_decemberRollsIntoNextYear() {
        LocalDate decPayDate = bare().getSalaryDay(12, 2026);
        assertThat(svcWithRealCalculator().suggestedPayMonth(decPayDate.plusDays(1)))
                .isEqualTo(java.time.YearMonth.of(2027, 1));
    }

    // ─── Backlog: a started-but-unfinished month must not be skipped ───────────
    // Regression for the actual 2026-08-03 incident: JUN 2026 was PAID, JUL 2026 was
    // initiated and synced but never reached PAID, and by 3 Aug the calendar had already
    // rolled into August. A pure date comparison has no way to know July was left
    // unfinished — only the real run status does.

    @Test
    @DisplayName("Suggestion: JUN paid, JUL exists but unpaid → 3 Aug 2026 still suggests JULY")
    void suggested_unpaidBacklogRollsBack() {
        PayrollRunRepository runRepo = emptyRunRepo();

        PayrollRun juneRun = new PayrollRun();
        juneRun.setStatus(PayrollRunStatus.PAID);
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 5, 21), LocalDate.of(2026, 6, 20)))
                .thenReturn(Optional.of(juneRun));

        PayrollRun julyRun = new PayrollRun();
        julyRun.setStatus(PayrollRunStatus.DRAFT);
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 6, 21), LocalDate.of(2026, 7, 20)))
                .thenReturn(Optional.of(julyRun));

        assertThat(svcWithRealCalculator(runRepo).suggestedPayMonth(LocalDate.of(2026, 8, 3)))
                .isEqualTo(java.time.YearMonth.of(2026, 7));
    }

    @Test
    @DisplayName("Suggestion: no run at all for the prior month → never treated as backlog")
    void suggested_noRunAtAllIsNotBacklog() {
        // Empty repo throughout: nothing was ever started for June or July. 3 Aug 2026
        // must land on AUGUST, not walk back through periods nobody ever touched.
        assertThat(svcWithRealCalculator().suggestedPayMonth(LocalDate.of(2026, 8, 3)))
                .isEqualTo(java.time.YearMonth.of(2026, 8));
    }

    @Test
    @DisplayName("Resume: an existing run stays initiable even after its own pay date has passed")
    void initiateRun_resumesExistingRunPastItsOwnPayDate() {
        PayrollRunRepository runRepo = emptyRunRepo();
        PayrollRun julyRun = new PayrollRun();
        julyRun.setStatus(PayrollRunStatus.DRAFT);
        julyRun.setPeriodLabel("JUL 2026");
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 6, 21), LocalDate.of(2026, 7, 20)))
                .thenReturn(Optional.of(julyRun));

        // 3 Aug 2026: JUL 2026's pay date (31 Jul) has already passed — closed for a
        // FRESH start, but this run already exists and must come back, not be refused.
        PayrollRun result = initiateSvc(runRepo)
                .initiateRun("tester", "JUL 2026", LocalDate.of(2026, 8, 3));

        assertThat(result).isSameAs(julyRun);
        verify(runRepo, never()).save(any(PayrollRun.class));
    }

    // ─── "Run Old Payroll" override ─────────────────────────────────────────────

    @Test
    @DisplayName("Run Old Payroll: allowClosedPeriod=true creates a fresh run for a closed, never-started month")
    void initiateRun_oldPayrollOverrideCreatesClosedPeriod() {
        PayrollRunRepository runRepo = emptyRunRepo(); // no run anywhere — genuinely never started

        // JUN 2026's pay date (30 Jun) is behind 28 Jul 2026 — closed under the normal rule.
        PayrollRun run = initiateSvc(runRepo)
                .initiateRun("admin", "JUN 2026", LocalDate.of(2026, 7, 28), true);

        assertThat(run.getPeriodLabel()).isEqualTo("JUN 2026");
        assertThat(run.getStatus()).isEqualTo(PayrollRunStatus.DRAFT);
        verify(runRepo, times(1)).save(any(PayrollRun.class));
    }

    @Test
    @DisplayName("Run Old Payroll: allowClosedPeriod=false (default) still refuses the same closed month")
    void initiateRun_withoutOverrideStillRefusesClosedPeriod() {
        PayrollRunRepository runRepo = emptyRunRepo();
        assertThatThrownBy(() ->
                initiateSvc(runRepo).initiateRun("admin", "JUN 2026", LocalDate.of(2026, 7, 28), false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("closed");
        verify(runRepo, never()).save(any(PayrollRun.class));
    }

    @Test
    @DisplayName("Suggestion: July is PAID, today is 2 Nov 2026 → suggests AUGUST 2026 sequentially")
    void suggested_whenJulyPaidInNovember_suggestsAugust() {
        PayrollRunRepository runRepo = emptyRunRepo();

        PayrollRun julyRun = new PayrollRun();
        julyRun.setStatus(PayrollRunStatus.PAID);
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 6, 21), LocalDate.of(2026, 7, 20)))
                .thenReturn(Optional.of(julyRun));

        LocalDate novDate = LocalDate.of(2026, 11, 2);
        assertThat(svcWithRealCalculator(runRepo).suggestedPayMonth(novDate))
                .isEqualTo(java.time.YearMonth.of(2026, 8));
    }

    @Test
    @DisplayName("Sequential next month: August is allowed to initiate in November without override when July was paid")
    void initiateRun_allowsNextSequentialMonthEvenIfPayDatePassed() {
        PayrollRunRepository runRepo = emptyRunRepo();

        PayrollRun julyRun = new PayrollRun();
        julyRun.setStatus(PayrollRunStatus.PAID);
        when(runRepo.findByCycleStartAndCycleEnd(LocalDate.of(2026, 6, 21), LocalDate.of(2026, 7, 20)))
                .thenReturn(Optional.of(julyRun));

        LocalDate novDate = LocalDate.of(2026, 11, 2);
        PayrollRun augRun = initiateSvc(runRepo)
                .initiateRun("admin", "AUG 2026", novDate, false);

        assertThat(augRun.getPeriodLabel()).isEqualTo("AUG 2026");
        assertThat(augRun.getStatus()).isEqualTo(PayrollRunStatus.DRAFT);
        verify(runRepo, times(1)).save(any(PayrollRun.class));
    }
}
