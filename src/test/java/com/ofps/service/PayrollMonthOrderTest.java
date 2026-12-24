package com.ofps.service;

import com.ofps.dto.payroll.ApprovalStatusDTO;
import com.ofps.dto.payroll.InitiateSummaryDTO;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pay months go in order (2026-12-02). AUG was left in DRAFT while SEP was paid, and OCT and NOV were never run before DEC was
 * opened, so those months' people went unpaid. A month is not started, and does not move forward, while an earlier one is not
 * paid; "earlier" counts from the first month the company has a run for.
 */
class PayrollMonthOrderTest {

    private static final YearMonth JUL = YearMonth.of(2026, 7);
    private static final YearMonth AUG = YearMonth.of(2026, 8);
    private static final YearMonth SEP = YearMonth.of(2026, 9);
    private static final YearMonth OCT = YearMonth.of(2026, 10);
    private static final YearMonth DEC = YearMonth.of(2026, 12);

    /** A run for the pay month {@code m}: its cycle is 21st of the month before to the 20th. */
    private static PayrollRun run(YearMonth m, PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(UUID.randomUUID());
        r.setStatus(status);
        r.setCycleStart(m.minusMonths(1).atDay(21));
        r.setCycleEnd(m.atDay(20));
        r.setPeriodLabel(PayrollMonthOrder.label(m));
        return r;
    }

    // ── the rule itself ────────────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a month left unpaid holds every later month, even one that is already paid after it")
    void unpaidMonthIsOwed() {
        List<PayrollRun> runs = List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.DRAFT), run(SEP, PayrollRunStatus.PAID));
        assertThat(PayrollMonthOrder.firstOwedBefore(SEP, runs)).contains(AUG);
        assertThat(PayrollMonthOrder.firstOwedBefore(DEC, runs)).contains(AUG);
        assertThat(PayrollMonthOrder.firstOwed(runs)).contains(AUG);
    }

    @Test
    @DisplayName("a month with no run at all, between months that have one, is owed too")
    void missingMonthIsOwed() {
        List<PayrollRun> runs = List.of(run(SEP, PayrollRunStatus.PAID), run(DEC, PayrollRunStatus.ATTENDANCE_REVIEW));
        assertThat(PayrollMonthOrder.firstOwedBefore(DEC, runs)).contains(OCT);
    }

    @Test
    @DisplayName("months before the first run were never run here, so they are not owed")
    void monthsBeforeTheFirstRunAreNotOwed() {
        List<PayrollRun> runs = List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.PAID));
        assertThat(PayrollMonthOrder.firstOwedBefore(JUL, runs)).isEmpty();
        assertThat(PayrollMonthOrder.firstOwedBefore(YearMonth.of(2025, 3), runs)).isEmpty();
    }

    @Test
    @DisplayName("the first unpaid month itself is not held by anything, and nothing is owed when everything is paid")
    void theOwedMonthItselfCanProceed() {
        List<PayrollRun> runs = List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.DRAFT));
        assertThat(PayrollMonthOrder.firstOwedBefore(AUG, runs)).isEmpty();

        List<PayrollRun> allPaid = List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.PAID));
        assertThat(PayrollMonthOrder.firstOwed(allPaid)).isEmpty();
        assertThat(PayrollMonthOrder.firstOwedBefore(SEP, allPaid)).isEmpty();
    }

    @Test
    @DisplayName("no runs at all means nothing is owed")
    void noRuns() {
        assertThat(PayrollMonthOrder.firstOwedBefore(DEC, List.of())).isEmpty();
        assertThat(PayrollMonthOrder.firstOwed(List.of())).isEmpty();
    }

    @Test
    @DisplayName("the pay month is the month the cycle ends in; a label stands in when the dates are missing")
    void monthOfRun() {
        assertThat(PayrollMonthOrder.monthOf(run(AUG, PayrollRunStatus.DRAFT))).isEqualTo(AUG);
        PayrollRun labelled = new PayrollRun();
        labelled.setPeriodLabel("OCT 2026");
        assertThat(PayrollMonthOrder.monthOf(labelled)).isEqualTo(OCT);
        assertThat(PayrollMonthOrder.monthOf(new PayrollRun())).isNull();
    }

    @Test
    @DisplayName("the message names the owed month and what is wrong with it")
    void message() {
        List<PayrollRun> runs = List.of(run(AUG, PayrollRunStatus.DRAFT));
        assertThat(PayrollMonthOrder.blockedMessage(SEP, AUG, runs, "can't be started"))
                .isEqualTo("Pay months go in order. AUG 2026 is not paid yet (its payroll run is draft), so SEP 2026 can't be started. Finish AUG 2026 first.");
        assertThat(PayrollMonthOrder.blockedMessage(DEC, OCT, runs, "can't be started"))
                .contains("OCT 2026 is not paid yet (no payroll run has been started for it)");
    }

    // ── a run does not move forward past an unpaid month ──────────────────────────────────────────────────────────

    private PayrollRunRepository runRepo;
    private PayrollRunService runService;

    @BeforeEach
    void setUp() {
        runRepo = mock(PayrollRunRepository.class);
        runService = new PayrollRunService(runRepo, mock(PayrollAuditLogRepository.class));
    }

    private PayrollRun stored(PayrollRun r) {
        when(runRepo.findById(r.getId())).thenReturn(Optional.of(r));
        when(runRepo.findByIdForUpdate(r.getId())).thenReturn(Optional.of(r));   // transitions take the row lock
        when(runRepo.save(any(PayrollRun.class))).thenAnswer(i -> i.getArgument(0));
        return r;
    }

    @Test
    @DisplayName("SEP cannot go to attendance review while AUG is unpaid")
    void forwardIsHeld() {
        PayrollRun aug = run(AUG, PayrollRunStatus.DRAFT);
        PayrollRun sep = stored(run(SEP, PayrollRunStatus.DRAFT));
        when(runRepo.findAll()).thenReturn(List.of(run(JUL, PayrollRunStatus.PAID), aug, sep));

        assertThatThrownBy(() -> runService.transitionStatus(sep.getId(), PayrollRunStatus.ATTENDANCE_REVIEW, null, "HR", null))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("AUG 2026 is not paid yet")
                .hasMessageContaining("SEP 2026 can't move forward");
        assertThat(sep.getStatus()).isEqualTo(PayrollRunStatus.DRAFT);
        verify(runRepo, never()).save(any(PayrollRun.class));
    }

    @Test
    @DisplayName("every forward step is held, not only the first (lock, compute, payment, paid)")
    void everyForwardStepIsHeld() {
        PayrollRun aug = run(AUG, PayrollRunStatus.DRAFT);
        List<PayrollRunStatus[]> steps = List.of(
                new PayrollRunStatus[] {PayrollRunStatus.ATTENDANCE_REVIEW, PayrollRunStatus.ATTENDANCE_LOCKED},
                new PayrollRunStatus[] {PayrollRunStatus.ATTENDANCE_LOCKED, PayrollRunStatus.PROCESSING},
                new PayrollRunStatus[] {PayrollRunStatus.COMPUTED, PayrollRunStatus.MANAGER_REVIEW},
                new PayrollRunStatus[] {PayrollRunStatus.MANAGER_REVIEW, PayrollRunStatus.APPROVED},
                new PayrollRunStatus[] {PayrollRunStatus.APPROVED, PayrollRunStatus.PAYMENT_INITIATED},
                new PayrollRunStatus[] {PayrollRunStatus.PAYMENT_INITIATED, PayrollRunStatus.PAID});
        for (PayrollRunStatus[] step : steps) {
            PayrollRun sep = stored(run(SEP, step[0]));
            when(runRepo.findAll()).thenReturn(List.of(run(JUL, PayrollRunStatus.PAID), aug, sep));
            assertThatThrownBy(() -> runService.transitionStatus(sep.getId(), step[1], null, "ADMIN", null))
                    .as(step[0] + " -> " + step[1])
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("AUG 2026 is not paid yet");
        }
    }

    @Test
    @DisplayName("sending a later month back is never held, and the owed month itself moves freely")
    void backwardAndTheOwedMonthAreFree() {
        PayrollRun aug = stored(run(AUG, PayrollRunStatus.DRAFT));
        PayrollRun sep = stored(run(SEP, PayrollRunStatus.ATTENDANCE_REVIEW));
        when(runRepo.findAll()).thenReturn(List.of(run(JUL, PayrollRunStatus.PAID), aug, sep));

        // SEP back to DRAFT (a rejection) is not a forward step
        runService.transitionStatus(sep.getId(), PayrollRunStatus.DRAFT, null, "HR", "needs a fix");
        assertThat(sep.getStatus()).isEqualTo(PayrollRunStatus.DRAFT);

        // AUG is the month owed: nothing earlier is unpaid, so it can go forward
        runService.transitionStatus(aug.getId(), PayrollRunStatus.ATTENDANCE_REVIEW, null, "HR", null);
        assertThat(aug.getStatus()).isEqualTo(PayrollRunStatus.ATTENDANCE_REVIEW);
    }

    @Test
    @DisplayName("once the owed month is paid, the next one is free to move")
    void releasedWhenPaid() {
        PayrollRun sep = stored(run(SEP, PayrollRunStatus.DRAFT));
        when(runRepo.findAll()).thenReturn(List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.PAID), sep));
        runService.transitionStatus(sep.getId(), PayrollRunStatus.ATTENDANCE_REVIEW, null, "HR", null);
        assertThat(sep.getStatus()).isEqualTo(PayrollRunStatus.ATTENDANCE_REVIEW);
    }

    @Test
    @DisplayName("a run cannot be created by hand for a month that skips an unpaid one")
    void createRunIsHeld() {
        when(runRepo.existsByCycleStartAndCycleEnd(any(), any())).thenReturn(false);
        when(runRepo.findAll()).thenReturn(List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.DRAFT)));
        assertThatThrownBy(() -> runService.createRun("OCT 2026", LocalDate.of(2026, 9, 21), LocalDate.of(2026, 10, 20), LocalDate.of(2026, 10, 30), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUG 2026 is not paid yet");
    }

    // ── starting a run, and which month is suggested ──────────────────────────────────────────────────────────────

    private PayrollInitiateService initiate(List<PayrollRun> runs) {
        PayrollInitiateService svc = new PayrollInitiateService();
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", new PayPeriodCalculator());
        PayrollRunRepository repo = mock(PayrollRunRepository.class);
        when(repo.findAll()).thenReturn(new ArrayList<>(runs));
        for (PayrollRun r : runs) when(repo.findByCycleStartAndCycleEnd(r.getCycleStart(), r.getCycleEnd())).thenReturn(Optional.of(r));
        ReflectionTestUtils.setField(svc, "payrollRunRepository", repo);
        ReflectionTestUtils.setField(svc, "auditLogRepository", mock(PayrollAuditLogRepository.class));
        ReflectionTestUtils.setField(svc, "runResetService", mock(PayrollRunResetService.class));
        ReflectionTestUtils.setField(svc, "employeeRepository", mock(EmployeeRepository.class));
        return svc;
    }

    @Test
    @DisplayName("starting SEP while AUG is unpaid is refused, even for an Admin running old payroll")
    void initiateIsHeldEvenWithTheOverride() {
        PayrollInitiateService svc = initiate(List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.DRAFT)));
        LocalDate today = LocalDate.of(2026, 10, 5);
        assertThatThrownBy(() -> svc.initiateRun("admin", "OCT 2026", today, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUG 2026 is not paid yet")
                .hasMessageContaining("OCT 2026 can't be started");
    }

    @Test
    @DisplayName("a month with no run is refused when an earlier one was skipped, and allowed when it is next in order")
    void initiateNextInOrder() {
        PayrollInitiateService svc = initiate(List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.PAID), run(SEP, PayrollRunStatus.PAID)));
        LocalDate today = LocalDate.of(2026, 12, 2);
        // DEC skips OCT and NOV
        assertThatThrownBy(() -> svc.initiateRun("admin", "DEC 2026", today, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OCT 2026 is not paid yet")
                .hasMessageContaining("no payroll run has been started for it");
        // OCT is next in order
        assertThat(svc.initiateRun("admin", "OCT 2026", today, true).getPeriodLabel()).isEqualTo("OCT 2026");
    }

    @Test
    @DisplayName("an existing run is still handed back, so work in progress can be reopened and seen")
    void existingRunIsStillResumable() {
        PayrollRun dec = run(DEC, PayrollRunStatus.ATTENDANCE_REVIEW);
        PayrollInitiateService svc = initiate(List.of(run(SEP, PayrollRunStatus.PAID), dec));
        assertThat(svc.initiateRun("admin", "DEC 2026", LocalDate.of(2026, 12, 2), true)).isSameAs(dec);
    }

    @Test
    @DisplayName("the suggested month is the skipped one, not the calendar's")
    void suggestionGoesBackToTheSkippedMonth() {
        PayrollInitiateService svc = initiate(List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.DRAFT), run(SEP, PayrollRunStatus.PAID)));
        assertThat(svc.suggestedPayMonth(LocalDate.of(2026, 12, 2))).isEqualTo(AUG);
    }

    @Test
    @DisplayName("with nothing skipped the suggestion is what it always was")
    void suggestionUnchangedWithoutGaps() {
        PayrollInitiateService svc = initiate(List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.PAID), run(SEP, PayrollRunStatus.PAID)));
        assertThat(svc.suggestedPayMonth(LocalDate.of(2026, 12, 2))).isEqualTo(OCT);
    }

    @Test
    @DisplayName("the wizard's summary says which earlier month holds the chosen one back")
    void summaryNamesTheBlockingMonth() {
        PayrollInitiateService svc = initiate(List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.DRAFT), run(SEP, PayrollRunStatus.PAID)));
        InitiateSummaryDTO forDec = svc.getInitiateSummary("DEC 2026");
        assertThat(forDec.getBlockedByPeriod()).isEqualTo("AUG 2026");
        assertThat(forDec.getBlockedMessage()).contains("AUG 2026 is not paid yet");

        InitiateSummaryDTO forAug = svc.getInitiateSummary("AUG 2026");
        assertThat(forAug.getBlockedByPeriod()).isNull();
    }

    @Test
    @DisplayName("the wizard offers one month, the one being worked on, never a list of later months to jump to")
    void onlyOneMonthIsOffered() {
        PayrollInitiateService svc = initiate(List.of(run(JUL, PayrollRunStatus.PAID), run(AUG, PayrollRunStatus.PAID), run(SEP, PayrollRunStatus.PAID)));
        assertThat(svc.getInitiateSummary("OCT 2026").getAvailablePeriods()).containsExactly("OCT 2026");
        assertThat(svc.getInitiateSummary("DEC 2026").getAvailablePeriods()).containsExactly("DEC 2026");
    }

    // ── what a manager sees of the approvals ──────────────────────────────────────────────────────────────────────

    private static ApprovalStatusDTO.DepartmentApproval dept(String name, String status) {
        ApprovalStatusDTO.DepartmentApproval d = new ApprovalStatusDTO.DepartmentApproval();
        d.setDepartmentName(name);
        d.setStatus(status);
        return d;
    }

    @Test
    @DisplayName("a manager's view keeps only the rows given, with the counts worked out over those")
    void approvalsCutDownToTheManagersDepartments() {
        ApprovalStatusDTO all = new ApprovalStatusDTO();
        all.setRunId(UUID.randomUUID());
        all.setOverallStatus("MANAGER_REVIEW");
        all.setApprovals(List.of(dept("Engineering", "APPROVED"), dept("Sales", "PENDING"), dept("Finance", "PENDING")));
        all.setPendingCount(2);
        all.setAllApproved(false);

        ApprovalStatusDTO mine = PayrollApprovalService.restrictedTo(all, d -> "Engineering".equals(d.getDepartmentName()));
        assertThat(mine.getApprovals()).extracting(ApprovalStatusDTO.DepartmentApproval::getDepartmentName).containsExactly("Engineering");
        assertThat(mine.getPendingCount()).isZero();
        assertThat(mine.isAllApproved()).isTrue();
        assertThat(mine.getOverallStatus()).isEqualTo("MANAGER_REVIEW");
        assertThat(mine.getRunId()).isEqualTo(all.getRunId());

        ApprovalStatusDTO twoOthers = PayrollApprovalService.restrictedTo(all, d -> !"Engineering".equals(d.getDepartmentName()));
        assertThat(twoOthers.getPendingCount()).isEqualTo(2);
        assertThat(twoOthers.isAllApproved()).isFalse();

        ApprovalStatusDTO none = PayrollApprovalService.restrictedTo(all, d -> false);
        assertThat(none.getApprovals()).isEmpty();
        assertThat(none.isAllApproved()).isFalse();
    }
}
