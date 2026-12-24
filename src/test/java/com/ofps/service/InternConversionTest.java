package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAdjustmentRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.SalaryRevisionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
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
 * A manager moves an intern to Full-Time. HR approves it, and only then does the employee record change: type, role, Monthly Gross
 * and CTC. Manisha is an intern on 15,000 a month (CTC 1,80,000); the offer is Software Engineer on 40,000 (CTC 5,13,600: 40,000 + 1,800 employer PF + 1,000 health insurance, a month) from
 * SEP 2026 pay (the cycle opening 21-Aug). "Today" is 15-Aug-2026.
 */
class InternConversionTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 8, 15);
    private static final LocalDate AUG = LocalDate.of(2026, 7, 21);
    private static final LocalDate SEP = LocalDate.of(2026, 8, 21);

    private CompensationRequestService service;
    private SalaryIncrementService increments;
    private CompensationRequestRepository requests;
    private EmployeeRepository employees;
    private PayrollRecordRepository records;
    private PayrollRunRepository runs;
    private SalaryRevisionRepository revisions;
    private IncrementArrearsService arrears;
    private final List<PayrollRun> allRuns = new ArrayList<>();
    private Employee manisha;

    @BeforeEach
    void setUp() {
        requests = mock(CompensationRequestRepository.class);
        employees = mock(EmployeeRepository.class);
        records = mock(PayrollRecordRepository.class);
        runs = mock(PayrollRunRepository.class);
        revisions = mock(SalaryRevisionRepository.class);
        arrears = mock(IncrementArrearsService.class);
        when(requests.saveAndFlush(any(CompensationRequest.class))).thenAnswer(i -> i.getArgument(0));
        when(revisions.save(any(SalaryRevision.class))).thenAnswer(i -> i.getArgument(0));
        when(runs.findAll()).thenReturn(allRuns);

        PayableCycles payable = new PayableCycles();
        ReflectionTestUtils.setField(payable, "runRepository", runs);
        ReflectionTestUtils.setField(payable, "payPeriodCalculator", new PayPeriodCalculator());

        SalaryRevisionService revisionService = new SalaryRevisionService();
        ReflectionTestUtils.setField(revisionService, "repository", revisions);

        increments = new SalaryIncrementService();
        ReflectionTestUtils.setField(increments, "employeeRepository", employees);
        ReflectionTestUtils.setField(increments, "salaryRevisionService", revisionService);
        ReflectionTestUtils.setField(increments, "requests", requests);
        ReflectionTestUtils.setField(increments, "arrearsService", arrears);
        ReflectionTestUtils.setField(increments, "auditLogService", mock(AuditLogService.class));
        ReflectionTestUtils.setField(increments, "events", mock(ApplicationEventPublisher.class));

        service = new CompensationRequestService();
        ReflectionTestUtils.setField(service, "employeeRepository", employees);
        ReflectionTestUtils.setField(service, "requests", requests);
        ReflectionTestUtils.setField(service, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(service, "payableCycles", payable);
        ReflectionTestUtils.setField(service, "structure",
                PayStructureFixture.structure(mock(CompanySettingsRepository.class), mock(AuditLogService.class)));
        ReflectionTestUtils.setField(service, "auditLogService", mock(AuditLogService.class));

        manisha = new Employee();
        manisha.setEmployeeId("EMP-M");
        manisha.setName("Manisha");
        manisha.setStatus("Active");
        manisha.setEmploymentType("Intern");
        manisha.setDesignation("Intern");
        manisha.setRole("Intern");
        manisha.setSalary(new BigDecimal("15000.00"));
        manisha.setAnnualCtc(new BigDecimal("180000.00"));
        manisha.setJoinDate(LocalDate.of(2026, 6, 1));
        when(employees.findByEmployeeId("EMP-M")).thenReturn(Optional.of(manisha));
    }

    private CompensationRequest propose(String role, String gross, String ctc, int month) {
        return service.proposeInternConversion("manager", "EMP-M", role, new BigDecimal(gross), new BigDecimal(ctc), month, 2026,
                "Strong internship", TODAY);
    }

    private PayrollRun run(LocalDate cycleStart, PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(UUID.randomUUID());
        r.setCycleStart(cycleStart);
        r.setStatus(status);
        allRuns.add(r);
        return r;
    }

    // ── the manager asks ──────────────────────────────────────────────────────

    @Test
    @DisplayName("the request waits for HR with old and new role, pay and CTC; the employee is not touched yet")
    void theRequestWaitsForHr() {
        CompensationRequest r = propose("Software Engineer", "40000", "513600", 9);

        assertThat(r.getStatus()).isEqualTo(CompensationRequest.Status.PENDING);
        assertThat(r.getKind()).isEqualTo(CompensationRequest.Kind.INCREMENT);
        assertThat(r.getPayType()).isEqualTo("INTERN_CONVERSION");
        assertThat(r.getEffectiveFrom()).isEqualTo(SEP);
        assertThat(r.getOldDesignation()).isEqualTo("Intern");
        assertThat(r.getNewDesignation()).isEqualTo("Software Engineer");
        assertThat(r.getOldMonthlyGross()).isEqualByComparingTo("15000");
        assertThat(r.getNewMonthlyGross()).isEqualByComparingTo("40000");
        assertThat(r.getOldAnnualCtc()).isEqualByComparingTo("180000");
        assertThat(r.getNewAnnualCtc()).isEqualByComparingTo("513600");
        assertThat(manisha.getEmploymentType()).isEqualTo("Intern");
        assertThat(manisha.getSalary()).isEqualByComparingTo("15000");
    }

    @Test
    @DisplayName("only an intern; the new role cannot be another intern title; pay cannot go down; CTC covers twelve months")
    void whatIsRefused() {
        assertThatThrownBy(() -> propose("Intern Developer", "40000", "513600", 9)).hasMessageContaining("intern");
        assertThatThrownBy(() -> propose("  ", "40000", "513600", 9)).hasMessageContaining("role");
        assertThatThrownBy(() -> propose("Software Engineer", "14000", "180000", 9)).hasMessageContaining("lower");
        assertThatThrownBy(() -> propose("Software Engineer", "40000", "400000", 9)).hasMessageContaining("do not go together");

        manisha.setEmploymentType("Full-Time");
        manisha.setDesignation("Analyst");
        manisha.setRole("Analyst");
        assertThatThrownBy(() -> propose("Software Engineer", "40000", "513600", 9))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not an intern");
    }

    @Test
    @DisplayName("it starts only in a month still open: an earlier month is never repriced")
    void aClosedMonthIsRefused() {
        run(SEP, PayrollRunStatus.APPROVED);

        assertThatThrownBy(() -> propose("Software Engineer", "40000", "513600", 9)).hasMessageContaining("closed");
    }

    @Test
    @DisplayName("an open month with a later month already signed off is refused: that month would stay on the intern's pay")
    void aLaterSignedOffMonthIsRefused() {
        run(AUG, PayrollRunStatus.DRAFT);
        run(SEP, PayrollRunStatus.APPROVED);

        assertThatThrownBy(() -> propose("Software Engineer", "40000", "513600", 8))
                .hasMessageContaining("SEP 2026 pay is already signed off").hasMessageContaining("Choose a month after it");
    }

    // ── HR approves ───────────────────────────────────────────────────────────

    private CompensationRequest approved() {
        CompensationRequest r = propose("Software Engineer", "40000", "513600", 9);
        r.setId(41L);
        increments.apply(r, "hr");
        r.setStatus(CompensationRequest.Status.APPROVED);
        return r;
    }

    @Test
    @DisplayName("approval changes the employee record, logs the salary revision and queues no arrears")
    void approvalChangesTheEmployeeRecord() {
        CompensationRequest r = approved();

        assertThat(manisha.getEmploymentType()).isEqualTo("Full-Time");
        assertThat(manisha.getDesignation()).isEqualTo("Software Engineer");
        assertThat(manisha.getRole()).isEqualTo("Software Engineer");
        assertThat(manisha.getSalary()).isEqualByComparingTo("40000");
        assertThat(manisha.getAnnualCtc()).isEqualByComparingTo("513600");
        assertThat(r.getAppliedAt()).isNotNull();

        ArgumentCaptor<SalaryRevision> row = ArgumentCaptor.forClass(SalaryRevision.class);
        verify(revisions).save(row.capture());
        assertThat(row.getValue().getOldSalary()).isEqualByComparingTo("15000");
        assertThat(row.getValue().getNewSalary()).isEqualByComparingTo("40000");
        verify(arrears, never()).plan(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("a month before it keeps the intern's pay and intern terms; from it on, Full-Time")
    void earlierMonthsStayOnInternTerms() {
        CompensationRequest r = approved();
        when(requests.firstApprovedIncrementAfter("EMP-M", AUG)).thenReturn(Optional.of(r));
        when(requests.approvedConversionAfter("EMP-M", AUG)).thenReturn(Optional.of(r));
        CompensationResolver resolver = new CompensationResolver(requests);

        assertThat(resolver.monthlyGrossFor(manisha, AUG)).isEqualByComparingTo("15000");
        assertThat(resolver.employeeAsOf(manisha, AUG).getEmploymentType()).isEqualTo("Intern");
        assertThat(resolver.employeeAsOf(manisha, AUG).getDesignation()).isEqualTo("Intern");
        assertThat(resolver.monthlyGrossFor(manisha, SEP)).isEqualByComparingTo("40000");
        assertThat(resolver.employeeAsOf(manisha, SEP)).isSameAs(manisha);
        assertThat(manisha.getEmploymentType()).as("the record itself is not rewritten for an old month").isEqualTo("Full-Time");
    }

    // ── 2026-12-02: the move to Full-Time starts a probation ─────────────────────────────────────────────────

    private CompensationRequest proposeWithProbation(Integer months) {
        return service.proposeInternConversion("manager", "EMP-M", "Software Engineer", new BigDecimal("40000"),
                new BigDecimal("513600"), 9, 2026, "Strong internship", months, TODAY);
    }

    @Test
    @DisplayName("the proposal carries the probation length: 6 months when none is chosen, and any length on the list, 0 being not applicable")
    void theProposalCarriesTheProbationLength() {
        assertThat(propose("Software Engineer", "40000", "513600", 9).getProbationMonths()).isEqualTo(6);
        for (int months : new int[] {0, 1, 2, 3, 6, 9, 12}) {
            assertThat(proposeWithProbation(months).getProbationMonths()).isEqualTo(months);
        }
        assertThatThrownBy(() -> proposeWithProbation(5)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Probation can be not applicable");
    }

    @Test
    @DisplayName("an intern with no probation recorded gets it on approval, counted from the date of joining")
    void approvalStartsTheProbation() {
        CompensationRequest r = approved();

        assertThat(manisha.getStatus()).isEqualTo("Probation");
        assertThat(manisha.getProbationMonths()).isEqualTo(6);
        assertThat(manisha.getProbationEndDate()).isEqualTo(LocalDate.of(2026, 12, 1));   // joined 1-Jun-2026 + 6 months
        assertThat(r.getOldStatus()).isEqualTo("Active");
        assertThat(r.getOldProbationEndDate()).isNull();
    }

    @Test
    @DisplayName("a probation of 3 or 12 months ends that many months after the date of joining")
    void theChosenLengthDecidesTheEnd() {
        for (int months : new int[] {3, 12}) {
            manisha.setEmploymentType("Intern");
            manisha.setDesignation("Intern");
            manisha.setStatus("Active");
            manisha.setProbationEndDate(null);
            manisha.setProbationMonths(null);
            CompensationRequest r = proposeWithProbation(months);
            r.setId(50L + months);
            increments.apply(r, "hr");
            assertThat(manisha.getProbationMonths()).isEqualTo(months);
            assertThat(manisha.getProbationEndDate()).isEqualTo(manisha.getJoinDate().plusMonths(months));
            manisha.setSalary(new BigDecimal("15000.00"));
            manisha.setAnnualCtc(new BigDecimal("180000.00"));
        }
    }

    @Test
    @DisplayName("not applicable goes straight to Active, with no probation end")
    void notApplicableGoesStraightToActive() {
        CompensationRequest r = proposeWithProbation(0);
        r.setId(60L);
        increments.apply(r, "hr");

        assertThat(manisha.getStatus()).isEqualTo("Active");
        assertThat(manisha.getProbationMonths()).isZero();
        assertThat(manisha.getProbationEndDate()).isNull();
    }

    @Test
    @DisplayName("someone on notice or on leave keeps that status; the probation is still recorded")
    void aStatusThatIsNotOrdinaryIsLeftAlone() {
        manisha.setStatus("On Leave");
        approved();

        assertThat(manisha.getStatus()).isEqualTo("On Leave");
        assertThat(manisha.getProbationMonths()).isEqualTo(6);
        assertThat(manisha.getProbationEndDate()).isEqualTo(LocalDate.of(2026, 12, 1));
    }

    @Test
    @DisplayName("probation running since they joined is not restarted by the move, and no length is asked for")
    void theMoveDoesNotRestartProbation() {
        manisha.setStatus("Probation");
        manisha.setProbationMonths(6);
        manisha.setProbationEndDate(LocalDate.of(2026, 12, 1));

        CompensationRequest r = approved();

        assertThat(r.getProbationMonths()).isNull();
        assertThat(manisha.getEmploymentType()).isEqualTo("Full-Time");
        assertThat(manisha.getStatus()).isEqualTo("Probation");
        assertThat(manisha.getProbationEndDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(r.getOldProbationEndDate()).isEqualTo(LocalDate.of(2026, 12, 1));
    }

    @Test
    @DisplayName("probation chosen as not applicable at joining stays so after the move")
    void noProbationStaysNone() {
        manisha.setProbationMonths(0);

        approved();

        assertThat(manisha.getProbationEndDate()).isNull();
        assertThat(manisha.getStatus()).isEqualTo("Active");
    }

    @Test
    @DisplayName("a month before the move is priced as the Active intern they were, not as someone on probation")
    void earlierMonthsAreNotOnProbation() {
        CompensationRequest r = approved();
        when(requests.approvedConversionAfter("EMP-M", AUG)).thenReturn(Optional.of(r));
        when(requests.approvedConversionAfter("EMP-M", SEP)).thenReturn(Optional.empty());
        CompensationResolver resolver = new CompensationResolver(requests);

        Employee then = resolver.employeeAsOf(manisha, AUG);
        assertThat(then.getStatus()).isEqualTo("Active");
        assertThat(then.getProbationEndDate()).isNull();
        assertThat(manisha.getStatus()).as("the record itself keeps the probation").isEqualTo("Probation");
        assertThat(resolver.employeeAsOf(manisha, SEP)).isSameAs(manisha);
    }
}
