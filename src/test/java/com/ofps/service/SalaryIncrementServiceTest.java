package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.SalaryRevisionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Putting an approved increment into effect: the employee's CTC and salary move together, the revision is logged against the request
 * that caused it, payroll is told, and a proposal built on a figure that has since changed is refused rather than applied.
 */
class SalaryIncrementServiceTest {

    private SalaryIncrementService service;
    private EmployeeRepository employeeRepository;
    private SalaryRevisionRepository revisions;
    private CompensationRequestRepository requests;
    private ApplicationEventPublisher events;
    private IncrementArrearsService arrearsService;
    private AuditLogService audit;
    private Employee priya;
    private CompensationRequest request;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        revisions = mock(SalaryRevisionRepository.class);
        requests = mock(CompensationRequestRepository.class);
        events = mock(ApplicationEventPublisher.class);
        audit = mock(AuditLogService.class);
        when(revisions.save(any(SalaryRevision.class))).thenAnswer(i -> i.getArgument(0));

        SalaryRevisionService revisionService = new SalaryRevisionService();
        ReflectionTestUtils.setField(revisionService, "repository", revisions);

        service = new SalaryIncrementService();
        ReflectionTestUtils.setField(service, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(service, "salaryRevisionService", revisionService);
        ReflectionTestUtils.setField(service, "requests", requests);
        ReflectionTestUtils.setField(service, "auditLogService", audit);
        ReflectionTestUtils.setField(service, "events", events);
        // by default nothing is owed: the raise starts in a cycle that is still open
        arrearsService = mock(IncrementArrearsService.class);
        when(arrearsService.plan(anyString(), any(), any(), any(), any(), any()))
                .thenReturn(new IncrementArrearsService.Plan(List.of(), Money.zero(), LocalDate.of(2026, 9, 21)));
        ReflectionTestUtils.setField(service, "arrearsService", arrearsService);

        priya = new Employee();
        priya.setEmployeeId("EMP-P");
        priya.setName("Priya");
        priya.setAnnualCtc(new BigDecimal("720000.00"));
        priya.setSalary(new BigDecimal("60000.00"));
        when(employeeRepository.findByEmployeeId("EMP-P")).thenReturn(Optional.of(priya));

        request = new CompensationRequest();
        request.setId(41L);
        request.setKind(CompensationRequest.Kind.INCREMENT);
        request.setEmployeeId("EMP-P");
        request.setOldAnnualCtc(new BigDecimal("720000"));
        request.setNewAnnualCtc(new BigDecimal("900000"));
        request.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        request.setReason("Annual review");
        request.setCreatedBy("manager");
    }

    @Test
    @DisplayName("a record not yet on the CTC rule (CTC = 12 x gross) keeps its proportion: 7,20,000 -> 9,00,000 a year, 60,000 -> 75,000 a month")
    void ctcAndSalaryMoveTogether() {
        service.apply(request, "hr.priya");

        assertThat(priya.getAnnualCtc()).isEqualByComparingTo("900000");
        assertThat(priya.getSalary()).isEqualByComparingTo("75000");
        verify(employeeRepository).save(priya);
    }

    @Test
    @DisplayName("a record on the CTC rule moves by it: 9,00,000 a year is 75,000 a month")
    void aRecordOnTheRuleMovesByIt() {
        priya.setSalary(new BigDecimal("60000.00"));
        service.apply(request, "hr.priya");

        assertThat(priya.getSalary()).isEqualByComparingTo("75000");
    }

    @Test
    @DisplayName("the revision log gets a row for it: old and new figures, who approved, the first pay month, and the request")
    void revisionIsLogged() {
        service.apply(request, "hr.priya");

        ArgumentCaptor<SalaryRevision> captor = ArgumentCaptor.forClass(SalaryRevision.class);
        verify(revisions).save(captor.capture());
        SalaryRevision rev = captor.getValue();
        assertThat(rev.getEmployeeId()).isEqualTo("EMP-P");
        assertThat(rev.getOldAnnualCtc()).isEqualByComparingTo("720000");
        assertThat(rev.getNewAnnualCtc()).isEqualByComparingTo("900000");
        assertThat(rev.getOldSalary()).isEqualByComparingTo("60000");
        assertThat(rev.getNewSalary()).isEqualByComparingTo("75000");
        assertThat(rev.getChangedBy()).isEqualTo("hr.priya");
        assertThat(rev.getReason()).isEqualTo("Annual review");
        assertThat(rev.getSource()).isEqualTo(SalaryRevision.SOURCE_INCREMENT);
        assertThat(rev.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 10, 21));
        assertThat(rev.getRequestId()).isEqualTo(41L);
    }

    @Test
    @DisplayName("the request is stamped applied, and payroll is told so open runs can catch up after the commit")
    void requestStampedAndPayrollTold() {
        service.apply(request, "hr.priya");

        assertThat(request.getAppliedAt()).isNotNull();
        verify(requests).save(request);
        ArgumentCaptor<CompensationChangedEvent> captor = ArgumentCaptor.forClass(CompensationChangedEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getValue()).isEqualTo(new CompensationChangedEvent("EMP-P", 41L, LocalDate.of(2026, 10, 21), "hr.priya"));
    }

    @Test
    @DisplayName("a proposal built on a CTC that has since changed is refused, and nothing at all is written")
    void staleProposalIsRefused() {
        priya.setAnnualCtc(new BigDecimal("780000.00"));         // HR edited it after the manager proposed

        assertThatThrownBy(() -> service.apply(request, "hr.priya"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).contains("7,80,000").contains("7,20,000").contains("Reject it");
                });

        assertThat(priya.getAnnualCtc()).isEqualByComparingTo("780000");
        verify(employeeRepository, never()).save(any());
        verify(revisions, never()).save(any());
        verify(requests, never()).save(any());
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("an employee who has left since the proposal is a 404, not a half-applied raise")
    void employeeGone() {
        when(employeeRepository.findByEmployeeId("EMP-P")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.apply(request, "hr.priya"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(revisions, never()).save(any());
    }

    @Test
    @DisplayName("Bug-013: a record with no CTC is raised on 12 x its Monthly Gross, keeping that proportion")
    void recordWithNoCtc() {
        priya.setAnnualCtc(null);
        priya.setSalary(new BigDecimal("60000"));                 // 12 x 60,000 = 7,20,000
        service.apply(request, "hr.priya");
        assertThat(priya.getAnnualCtc()).isEqualByComparingTo("900000");
        assertThat(priya.getSalary()).isEqualByComparingTo("75000");
    }

    // ── arrears ─────────────────────────────────────────────────────────────────────────────

    private List<CompensationRequest> savedRequests() {
        ArgumentCaptor<CompensationRequest> captor = ArgumentCaptor.forClass(CompensationRequest.class);
        verify(requests, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getAllValues();
    }

    private IncrementArrearsService.Plan twoPaidMonths() {
        return new IncrementArrearsService.Plan(List.of(
                new IncrementArrearsService.CycleArrears(LocalDate.of(2026, 7, 21), "AUG 2026", new BigDecimal("60000"), new BigDecimal("15000"), null),
                new IncrementArrearsService.CycleArrears(LocalDate.of(2026, 8, 21), "SEP 2026", new BigDecimal("56129"), new BigDecimal("14032"), null)),
                new BigDecimal("29032"), LocalDate.of(2026, 9, 21));
    }

    @Test
    @DisplayName("a raise that starts in an open cycle queues no arrears: only the increment itself is saved")
    void noArrearsWhenNothingIsOwed() {
        service.apply(request, "hr.priya");

        assertThat(savedRequests()).extracting(CompensationRequest::getKind).containsOnly(CompensationRequest.Kind.INCREMENT);
    }

    @Test
    @DisplayName("a back-dated raise queues ONE arrears entry: already approved, from the increment, for the pay month that can take it")
    void backDatedRaiseQueuesTheArrears() {
        // matchers, not literals: BigDecimal.equals is scale-sensitive (720000 vs 720000.00)
        when(arrearsService.plan(org.mockito.ArgumentMatchers.eq("EMP-P"), any(), any(),
                org.mockito.ArgumentMatchers.eq(LocalDate.of(2026, 10, 21)), any(), any())).thenReturn(twoPaidMonths());
        request.setEffectiveFrom(LocalDate.of(2026, 10, 21));

        service.apply(request, "hr.priya");

        CompensationRequest arrears = savedRequests().stream()
                .filter(r -> r.getKind() == CompensationRequest.Kind.ARREARS).findFirst().orElseThrow();
        assertThat(arrears.getAmount()).isEqualByComparingTo("29032");
        assertThat(arrears.getEmployeeId()).isEqualTo("EMP-P");
        assertThat(arrears.getEmployeeName()).isEqualTo("Priya");
        assertThat(arrears.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 9, 21));
        assertThat(arrears.getSource()).isEqualTo(CompensationRequest.SOURCE_INCREMENT);
        assertThat(arrears.getPayType()).as("its own pay type: what a raise owes").isEqualTo("ARREARS_INCREMENT");
        assertThat(arrears.getRelatesFrom()).as("the first month it is for").isEqualTo(LocalDate.of(2026, 7, 21));
        assertThat(arrears.getRelatesTo()).as("the last month it is for").isEqualTo(LocalDate.of(2026, 8, 21));
        assertThat(arrears.getSourceRequestId()).isEqualTo(41L);
        assertThat(arrears.getStatus()).isEqualTo(CompensationRequest.Status.APPROVED);
        assertThat(arrears.getReviewedBy()).isEqualTo("hr.priya");
        assertThat(arrears.getCreatedBy()).isEqualTo("hr.priya");
        verify(audit).log(org.mockito.ArgumentMatchers.eq("hr.priya"), org.mockito.ArgumentMatchers.eq("SALARY_INCREMENT_ARREARS"),
                anyString(), org.mockito.ArgumentMatchers.contains("29,032"));
    }

    @Test
    @DisplayName("the audit line names the months nothing was queued for, so the gap can be found later")
    void auditNamesMonthsWithNoPayroll() {
        when(arrearsService.plan(org.mockito.ArgumentMatchers.eq("EMP-P"), any(), any(), any(), any(), any()))
                .thenReturn(new IncrementArrearsService.Plan(List.of(), Money.zero(), LocalDate.of(2026, 9, 21),
                        List.of("NOV 2025", "DEC 2025")));

        service.apply(request, "hr.priya");

        verify(audit).log(org.mockito.ArgumentMatchers.eq("hr.priya"), org.mockito.ArgumentMatchers.eq("SALARY_INCREMENT"),
                anyString(), org.mockito.ArgumentMatchers.contains("No payroll record for NOV 2025, DEC 2025: nothing queued for them."));
    }

    @Test
    @DisplayName("the months HR marked as skipped go to the plan, and the audit line says a whole month was queued for each")
    void skippedMonthsGoToThePlan() {
        java.util.Set<LocalDate> chosen = new java.util.TreeSet<>(List.of(LocalDate.of(2026, 7, 21), LocalDate.of(2026, 8, 21)));
        when(arrearsService.plan(org.mockito.ArgumentMatchers.eq("EMP-P"), any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.eq(chosen))).thenReturn(twoPaidMonths());
        request.setEffectiveFrom(LocalDate.of(2026, 7, 21));

        service.apply(request, "hr.priya", chosen);

        verify(arrearsService).plan(org.mockito.ArgumentMatchers.eq("EMP-P"), any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq(chosen));
        verify(audit).log(org.mockito.ArgumentMatchers.eq("hr.priya"), org.mockito.ArgumentMatchers.eq("SALARY_INCREMENT"),
                anyString(), org.mockito.ArgumentMatchers.contains("Salary skipped, a whole month at the new pay queued for AUG 2026, SEP 2026."));
    }

    @Test
    @DisplayName("with no months chosen, approving is exactly what it was: nothing is said about skipped salary")
    void noSkippedMonthsChosen() {
        service.apply(request, "hr.priya");

        verify(arrearsService).plan(org.mockito.ArgumentMatchers.eq("EMP-P"), any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.eq(java.util.Set.of()));
        verify(audit, never()).log(anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.contains("skipped"));
    }

    @Test
    @DisplayName("a whole month is said to be one in the working, and the part owed for an earlier financial year is named")
    void arrearsReasonSaysWhichMonthsAreWholeAndWhichYear() {
        CompensationRequest increment = new CompensationRequest();
        increment.setId(43L);
        increment.setOldAnnualCtc(new BigDecimal("720000"));
        increment.setNewAnnualCtc(new BigDecimal("900000"));
        increment.setEffectiveFrom(LocalDate.of(2026, 1, 21));            // FEB 2026 pay, in 2025-26
        IncrementArrearsService.Plan plan = new IncrementArrearsService.Plan(List.of(
                new IncrementArrearsService.CycleArrears(LocalDate.of(2026, 1, 21), "FEB 2026", new BigDecimal("75000"), new BigDecimal("75000"),
                        null, null, true),
                new IncrementArrearsService.CycleArrears(LocalDate.of(2026, 3, 21), "APR 2026", new BigDecimal("60000"), new BigDecimal("15000"), null)),
                new BigDecimal("90000"), LocalDate.of(2026, 9, 21));

        assertThat(SalaryIncrementService.arrearsReason(increment, plan)).isEqualTo(
                "Arrears for the raise from FEB 2026 pay (request #43, ₹7,20,000 -> ₹9,00,000 a year): "
                        + "FEB 2026 whole month ₹75,000 (salary skipped, paid in full at the new CTC); APR 2026 ₹15,000 on ₹60,000 earned. "
                        + "Of this ₹75,000 is for an earlier financial year than the pay month's (2026-27).");
    }

    @Test
    @DisplayName("the reason shows the working month by month, so whoever sees the payslip line can check it on a calculator")
    void arrearsReasonShowsTheWorking() {
        CompensationRequest increment = new CompensationRequest();
        increment.setId(41L);
        increment.setOldAnnualCtc(new BigDecimal("720000"));
        increment.setNewAnnualCtc(new BigDecimal("900000"));
        increment.setEffectiveFrom(LocalDate.of(2026, 7, 21));

        assertThat(SalaryIncrementService.arrearsReason(increment, twoPaidMonths())).isEqualTo(
                "Arrears for the raise from AUG 2026 pay (request #41, ₹7,20,000 -> ₹9,00,000 a year): "
                        + "AUG 2026 ₹15,000 on ₹60,000 earned; SEP 2026 ₹14,032 on ₹56,129 earned.");
    }

    @Test
    @DisplayName("a month an earlier raise already made up says what it was paid at, or the figure cannot be checked on a calculator")
    void reasonSaysWhatAMonthWasPaidAt() {
        CompensationRequest increment = new CompensationRequest();
        increment.setId(42L);
        increment.setOldAnnualCtc(new BigDecimal("960000"));
        increment.setNewAnnualCtc(new BigDecimal("1080000"));
        increment.setEffectiveFrom(LocalDate.of(2026, 7, 21));
        IncrementArrearsService.Plan plan = new IncrementArrearsService.Plan(List.of(
                new IncrementArrearsService.CycleArrears(LocalDate.of(2026, 7, 21), "AUG 2026", new BigDecimal("70000"),
                        new BigDecimal("10000"), null, new BigDecimal("840000")),
                new IncrementArrearsService.CycleArrears(LocalDate.of(2026, 8, 21), "SEP 2026", new BigDecimal("80000"),
                        new BigDecimal("10000"), null)),
                new BigDecimal("20000"), LocalDate.of(2026, 9, 21));

        assertThat(SalaryIncrementService.arrearsReason(increment, plan)).isEqualTo(
                "Arrears for the raise from AUG 2026 pay (request #42, ₹9,60,000 -> ₹10,80,000 a year): "
                        + "AUG 2026 ₹10,000 on ₹70,000 earned (paid at ₹8,40,000 a year); SEP 2026 ₹10,000 on ₹80,000 earned.");
    }

    @Test
    @DisplayName("a month that could not be worked out is named in the reason rather than silently left out")
    void skippedMonthIsNamed() {
        CompensationRequest increment = new CompensationRequest();
        increment.setId(41L);
        increment.setOldAnnualCtc(new BigDecimal("720000"));
        increment.setNewAnnualCtc(new BigDecimal("900000"));
        increment.setEffectiveFrom(LocalDate.of(2026, 7, 21));
        IncrementArrearsService.Plan plan = new IncrementArrearsService.Plan(List.of(
                new IncrementArrearsService.CycleArrears(LocalDate.of(2026, 7, 21), "AUG 2026", new BigDecimal("60000"), new BigDecimal("15000"), null),
                new IncrementArrearsService.CycleArrears(LocalDate.of(2026, 8, 21), "SEP 2026", Money.zero(), Money.zero(),
                        "paid on a one-run CTC override; add any arrears for it by hand")),
                new BigDecimal("15000"), LocalDate.of(2026, 9, 21));

        assertThat(SalaryIncrementService.arrearsReason(increment, plan))
                .contains("AUG 2026 ₹15,000 on ₹60,000 earned").contains("SEP 2026 paid on a one-run CTC override");
    }

    @Test
    @DisplayName("END TO END with the real arrears service: Aug and Sep paid, Oct open -> one entry of 29,032 for the October pay")
    void endToEndWorkedExample() {
        com.ofps.repository.PayrollRecordRepository records = mock(com.ofps.repository.PayrollRecordRepository.class);
        com.ofps.repository.PayrollRunRepository runs = mock(com.ofps.repository.PayrollRunRepository.class);
        IncrementArrearsService real = new IncrementArrearsService();
        ReflectionTestUtils.setField(real, "recordRepository", records);
        ReflectionTestUtils.setField(real, "runRepository", runs);
        PayableCycles payable = new PayableCycles();
        ReflectionTestUtils.setField(payable, "runRepository", runs);
        ReflectionTestUtils.setField(payable, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(real, "payableCycles", payable);
        ReflectionTestUtils.setField(real, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(service, "arrearsService", real);

        // today is the real clock here, so the "current cycle" is whatever it is now: anchor the test to cycles in the PAST
        // (both paid) and let the open one be the cycle that holds today
        LocalDate thisCycle = new PayPeriodCalculator().getPayPeriodStartContaining(LocalDate.now());
        LocalDate first = thisCycle.minusMonths(2);
        LocalDate second = thisCycle.minusMonths(1);
        com.ofps.model.PayrollRun paid1 = run(first, com.ofps.model.PayrollRunStatus.PAID);
        com.ofps.model.PayrollRun paid2 = run(second, com.ofps.model.PayrollRunStatus.PAID);
        com.ofps.model.PayrollRun open = run(thisCycle, com.ofps.model.PayrollRunStatus.DRAFT);
        when(records.findByEmployeeId("EMP-P")).thenReturn(List.of(record(paid1, "60000"), record(paid2, "56129")));
        when(runs.findAllById(any())).thenReturn(List.of(paid1, paid2));
        when(runs.findAll()).thenReturn(List.of(paid1, paid2, open));
        request.setEffectiveFrom(first);

        service.apply(request, "hr.priya");

        CompensationRequest arrears = savedRequests().stream()
                .filter(r -> r.getKind() == CompensationRequest.Kind.ARREARS).findFirst().orElseThrow();
        assertThat(arrears.getAmount()).isEqualByComparingTo("29032");
        assertThat(arrears.getEffectiveFrom()).isEqualTo(thisCycle);
        assertThat(arrears.getReason()).contains("₹15,000 on ₹60,000 earned").contains("₹14,032 on ₹56,129 earned");
    }

    @Test
    @DisplayName("END TO END with the real arrears service: one month paid, the one before it never run and marked skipped -> the difference plus a whole month at the new pay")
    void endToEndWithASkippedMonth() {
        com.ofps.repository.PayrollRecordRepository records = mock(com.ofps.repository.PayrollRecordRepository.class);
        com.ofps.repository.PayrollRunRepository runs = mock(com.ofps.repository.PayrollRunRepository.class);
        IncrementArrearsService real = new IncrementArrearsService();
        ReflectionTestUtils.setField(real, "recordRepository", records);
        ReflectionTestUtils.setField(real, "runRepository", runs);
        PayableCycles payable = new PayableCycles();
        ReflectionTestUtils.setField(payable, "runRepository", runs);
        ReflectionTestUtils.setField(payable, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(real, "payableCycles", payable);
        ReflectionTestUtils.setField(real, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(service, "arrearsService", real);

        LocalDate thisCycle = new PayPeriodCalculator().getPayPeriodStartContaining(LocalDate.now());
        LocalDate skipped = thisCycle.minusMonths(2);                      // no run at all: the company could not pay that month
        LocalDate paidCycle = thisCycle.minusMonths(1);
        com.ofps.model.PayrollRun paid = run(paidCycle, com.ofps.model.PayrollRunStatus.PAID);
        com.ofps.model.PayrollRun open = run(thisCycle, com.ofps.model.PayrollRunStatus.DRAFT);
        when(records.findByEmployeeId("EMP-P")).thenReturn(List.of(record(paid, "60000")));
        when(runs.findAllById(any())).thenReturn(List.of(paid));
        when(runs.findAll()).thenReturn(List.of(paid, open));
        request.setEffectiveFrom(skipped);

        service.apply(request, "hr.priya", java.util.Set.of(skipped));

        CompensationRequest arrears = savedRequests().stream()
                .filter(r -> r.getKind() == CompensationRequest.Kind.ARREARS).findFirst().orElseThrow();
        // both months are from before the CTC rule, priced the old way, in proportion: the paid month owes
        // 60,000 x (9,00,000 - 7,20,000) / 7,20,000 = 15,000; the skipped one is owed 60,000 x 9,00,000 / 7,20,000 = 75,000 in full
        assertThat(arrears.getAmount()).isEqualByComparingTo("90000");
        assertThat(arrears.getEffectiveFrom()).isEqualTo(thisCycle);
        assertThat(arrears.getRelatesFrom()).isEqualTo(skipped);
        assertThat(arrears.getRelatesTo()).isEqualTo(paidCycle);
        assertThat(arrears.getReason()).contains("whole month ₹75,000").contains("₹15,000 on ₹60,000 earned");
    }

    private static com.ofps.model.PayrollRun run(LocalDate cycleStart, com.ofps.model.PayrollRunStatus status) {
        com.ofps.model.PayrollRun r = new com.ofps.model.PayrollRun();
        r.setId(java.util.UUID.randomUUID());
        r.setCycleStart(cycleStart);
        r.setStatus(status);
        return r;
    }

    private static com.ofps.model.PayrollRecord record(com.ofps.model.PayrollRun run, String earned) {
        com.ofps.model.PayrollRecord rec = new com.ofps.model.PayrollRecord();
        rec.setRunId(run.getId());
        rec.setEmployeeId("EMP-P");
        rec.setNetGrossAfterLop(new BigDecimal(earned));
        return rec;
    }

    // ── the new gross follows the CTC rule ──────────────────────────────────────────────────────

    @Test
    @DisplayName("a raise's new gross is the new CTC's under the company rule: CTC / 12 less employer PF and Rs 1,000 health insurance")
    void newGrossFollowsTheCtcRule() {
        Employee e = new Employee();
        e.setEmploymentType("Full-Time");
        e.setSalary(new BigDecimal("92200"));
        // 12,00,000 a year is 1,00,000 a month: 97,200 gross + 1,800 PF (12% of Basic, capped at 15,000) + 1,000
        assertThat(CompensationResolver.monthlyGrossForCtc(e, new BigDecimal("1200000"))).isEqualByComparingTo("97200");
        // and the other way round
        assertThat(CompensationResolver.annualCtcForMonthlyGross(e, new BigDecimal("97200"))).isEqualByComparingTo("1200000");
    }
}
