package com.ofps.service;

import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The life of a compensation request: what a manager may propose (checked against the pay structure), that EVERY request waits for
 * HR, and that HR's decision, the employee's new CTC and the approval ledger are one all-or-nothing step.
 *
 * <p>"Today" is 18-Oct-2026, which falls in the pay cycle that opened 21-Sep (the OCTOBER pay month's). The pay structure is the
 * starting one of V106 ({@link PayStructureFixture}); Priya earns ₹7,20,000 a year, ₹60,000 a month.
 */
class CompensationRequestServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 18);

    private CompensationRequestService service;
    private EmployeeRepository employeeRepository;
    private CompensationRequestRepository requests;
    private SalaryIncrementService incrementService;
    private ApprovalHistoryService approvalHistory;
    private AuditLogService audit;
    private CompensationStructure structure;
    private List<com.ofps.model.CompensationPayType> payTypeRows;
    private IncrementArrearsService arrearsService;
    private CompanySettingsRepository settingsRepo;
    private Employee priya;
    private com.ofps.repository.PayrollRunRepository runs;
    private PayableCycles payable;
    private org.springframework.context.ApplicationEventPublisher events;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        requests = mock(CompensationRequestRepository.class);
        incrementService = mock(SalaryIncrementService.class);
        approvalHistory = mock(ApprovalHistoryService.class);
        audit = mock(AuditLogService.class);

        service = new CompensationRequestService();
        ReflectionTestUtils.setField(service, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(service, "requests", requests);
        ReflectionTestUtils.setField(service, "payPeriodCalculator", new PayPeriodCalculator());
        runs = mock(com.ofps.repository.PayrollRunRepository.class);
        payable = new PayableCycles();
        ReflectionTestUtils.setField(payable, "runRepository", runs);
        ReflectionTestUtils.setField(payable, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(service, "payableCycles", payable);
        events = mock(org.springframework.context.ApplicationEventPublisher.class);
        ReflectionTestUtils.setField(service, "events", events);
        ReflectionTestUtils.setField(service, "incrementService", incrementService);
        ReflectionTestUtils.setField(service, "approvalHistory", approvalHistory);
        ReflectionTestUtils.setField(service, "auditLogService", audit);
        settingsRepo = mock(CompanySettingsRepository.class);
        when(settingsRepo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());     // Admin has not reviewed the structure
        payTypeRows = PayStructureFixture.seed();
        structure = PayStructureFixture.structure(PayStructureFixture.repository(payTypeRows), settingsRepo, audit, null);
        ReflectionTestUtils.setField(service, "structure", structure);
        ReflectionTestUtils.setField(service, "resolver", new CompensationResolver(requests));
        arrearsService = mock(IncrementArrearsService.class);
        ReflectionTestUtils.setField(service, "arrearsService", arrearsService);

        priya = new Employee();
        priya.setId(7L);
        priya.setEmployeeId("EMP-P");
        priya.setName("Priya");
        priya.setDepartment("Engineering");
        priya.setStatus("Active");
        priya.setAnnualCtc(new BigDecimal("720000"));
        priya.setSalary(new BigDecimal("60000"));
        priya.setJoinDate(LocalDate.of(2024, 1, 1));
        when(employeeRepository.findByEmployeeId("EMP-P")).thenReturn(Optional.of(priya));

        when(requests.saveAndFlush(any(CompensationRequest.class))).thenAnswer(i -> {
            CompensationRequest r = i.getArgument(0);
            if (r.getId() == null) r.setId(41L);
            return r;
        });
        when(requests.save(any(CompensationRequest.class))).thenAnswer(i -> i.getArgument(0));
        when(requests.pendingIncrementFor(anyString())).thenReturn(Optional.empty());
        when(requests.latestApprovedIncrementFor(anyString())).thenReturn(Optional.empty());
    }

    /**
     * A raise from Priya's ₹7,20,000. The raises these tests use are +25%, which is more than an annual increment can be (3 to 20%) and
     * inside a promotion's (8 to 30%), so they are promotion increments: what is under test is the other rules of a raise.
     */
    private CompensationRequest propose(String newCtc, int month, int year, String reason) {
        return service.proposeIncrement("manager", "EMP-P", "PROMOTION_INCREMENT", month, year, new BigDecimal(newCtc), reason, TODAY);
    }

    /** One pay type's row, to change it as Admin would. */
    private com.ofps.model.CompensationPayType row(String code) {
        return PayStructureFixture.find(payTypeRows, code).orElseThrow();
    }

    /** Everything of one kind that the service published to the application (queue events and notices go through the same seam). */
    private <T> List<T> published(Class<T> type) {
        ArgumentCaptor<Object> all = ArgumentCaptor.forClass(Object.class);
        verify(events, org.mockito.Mockito.atLeast(0)).publishEvent(all.capture());
        return all.getAllValues().stream().filter(type::isInstance).map(type::cast).toList();
    }

    private ResponseStatusException refusal(Runnable call) {
        try {
            call.run();
        } catch (ResponseStatusException e) {
            return e;
        }
        throw new AssertionError("expected a refusal, but the call went through");
    }

    // ═══ proposing ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("proposing a raise")
    class Proposing {

        @Test
        @DisplayName("a sound proposal is stored PENDING with both CTCs, the cycle start of the chosen pay month, and who made it")
        void happyPath() {
            CompensationRequest r = propose("900000", 11, 2026, "  Annual review  ");     // NOV 2026 pay = the cycle opening 21-Oct

            assertThat(r.getKind()).isEqualTo(Kind.INCREMENT);
            assertThat(r.getPayType()).isEqualTo("PROMOTION_INCREMENT");
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
            assertThat(r.getEmployeeId()).isEqualTo("EMP-P");
            assertThat(r.getEmployeeName()).isEqualTo("Priya");
            assertThat(r.getDepartment()).isEqualTo("Engineering");
            assertThat(r.getOldAnnualCtc()).isEqualByComparingTo("720000");
            assertThat(r.getNewAnnualCtc()).isEqualByComparingTo("900000");
            assertThat(r.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 10, 21));
            assertThat(r.getReason()).isEqualTo("Annual review");
            assertThat(r.getSource()).isEqualTo(CompensationRequest.SOURCE_MANAGER);
            assertThat(r.getCreatedBy()).isEqualTo("manager");
            verify(audit).log(eq("manager"), eq("SALARY_INCREMENT_PROPOSED"), eq("PAYROLL"), anyString());
            assertThat(published(CompensationNotice.class))
                    .containsExactly(new CompensationNotice(CompensationNotice.Type.NEEDS_DECISION, r));
        }

        @Test
        @DisplayName("a proposal that is refused tells HR nothing")
        void aRefusedProposalNotifiesNobody() {
            refusal(() -> propose("900000", 11, 2026, "  "));
            refusal(() -> propose("700000", 11, 2026, "r"));

            org.mockito.Mockito.verifyNoInteractions(events);
        }

        @Test
        @DisplayName("no raise during probation: nothing can be proposed until the person is confirmed, for any pay month")
        void noRaiseDuringProbation() {
            priya.setStatus("Probation");
            priya.setProbationEndDate(LocalDate.of(2027, 3, 1));

            ResponseStatusException during = refusal(() -> propose("900000", 11, 2026, "r"));
            assertThat(during.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(during.getReason())
                    .contains("currently on probation (until 1 Mar 2027) and is not eligible for an increment until confirmed");
            assertThat(refusal(() -> propose("900000", 4, 2027, "r")).getReason()).contains("until confirmed");
            verify(requests, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("once confirmed, a back-dated raise still cannot reach into the probation")
        void noRaiseBackIntoProbation() {
            priya.setStatus("Active");
            priya.setProbationEndDate(LocalDate.of(2026, 9, 30));   // ended before today, inside the OCT 2026 cycle

            assertThat(refusal(() -> propose("900000", 9, 2026, "r")).getReason())
                    .contains("was on probation (until 30 Sep 2026)").contains("NOV 2026");
            assertThat(propose("900000", 11, 2026, "Confirmed").getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("HR's exception, or the company allowing it, lets a raise be proposed during probation")
        void probationWaived() {
            priya.setStatus("Probation");
            priya.setProbationEndDate(LocalDate.of(2027, 3, 1));
            priya.setRaiseExceptionReason("Critical hire retention");
            assertThat(propose("900000", 11, 2026, "r").getStatus()).isEqualTo(Status.PENDING);

            priya.setRaiseExceptionReason(null);
            RaiseEligibility company = mock(RaiseEligibility.class);
            when(company.policy()).thenReturn(new RaiseEligibility.Policy(true, RaiseEligibility.ANNIVERSARY, 4));
            ReflectionTestUtils.setField(service, "eligibility", company);
            assertThat(propose("900000", 11, 2026, "r").getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("notice period: no raise and no bonus; on leave: the raise waits")
        void noticeAndLeave() {
            priya.setStatus("Notice Period");
            assertThat(refusal(() -> propose("900000", 11, 2026, "r")).getReason()).contains("serving notice");
            assertThat(refusal(() -> service.proposeAdjustment("m", "EMP-P", Kind.BONUS, 10, 2026, new BigDecimal("4000"), "a", TODAY))
                    .getReason()).contains("serving notice");
            // arrears are money already owed
            assertThat(service.proposeAdjustment("m", "EMP-P", "ARREARS_SKIPPED_SALARY", 10, 2026, new BigDecimal("30000"), "owed",
                    8, 2026, TODAY).getKind()).isEqualTo(Kind.ARREARS);

            priya.setStatus("On Leave");
            assertThat(refusal(() -> propose("900000", 11, 2026, "r")).getReason()).contains("appraisal is deferred");
        }

        @Test
        @DisplayName("probation with no end date on record: no raise until HR confirms them or sets the date")
        void probationWithoutEndDate() {
            priya.setStatus("Probation");
            priya.setProbationEndDate(null);
            assertThat(refusal(() -> propose("900000", 4, 2027, "r")).getReason()).contains("currently on probation and is not eligible");
            assertThat(service.earliestRaiseCycle(priya)).isNull();
        }

        @Test
        @DisplayName("someone HR has confirmed (Active) can have a raise whatever end date is still on the record")
        void confirmedEarlyIsNotOnProbation() {
            priya.setStatus("Active");
            priya.setProbationEndDate(LocalDate.of(2027, 3, 1));
            assertThat(propose("900000", 11, 2026, "Confirmed early").getStatus()).isEqualTo(Status.PENDING);
            assertThat(service.earliestRaiseCycle(priya)).isNull();
        }

        private CompensationRequest pay(String payType, String amount, int month, int year) {
            return service.proposeAdjustment("m", "EMP-P", payType, month, year, new BigDecimal(amount), payType, null, null, TODAY);
        }

        @Test
        @DisplayName("probation: no performance bonus or allowance; a festival bonus is not performance pay; HR's exception lifts it")
        void noPerformancePayDuringProbation() {
            priya.setStatus("Probation");
            priya.setProbationEndDate(LocalDate.of(2027, 3, 1));

            assertThat(refusal(() -> pay("PERFORMANCE_BONUS", "40000", 11, 2026)).getReason())
                    .contains("currently on probation (until 1 Mar 2027)").contains("performance bonus or allowance");
            assertThat(refusal(() -> pay("QUARTERLY_PERFORMANCE_ALLOWANCE", "4000", 11, 2026)).getReason())
                    .contains("currently on probation");
            assertThat(pay("FESTIVAL_BONUS", "4000", 11, 2026).getStatus()).isEqualTo(Status.PENDING);

            priya.setRaiseExceptionReason("Written into the offer letter");
            assertThat(pay("QUARTERLY_PERFORMANCE_ALLOWANCE", "4000", 11, 2026).getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("confirmed, with probation running into this cycle: raises and performance pay start the month after")
        void confirmedButProbationRanIntoThisCycle() {
            priya.setStatus("Active");
            priya.setProbationEndDate(LocalDate.of(2026, 9, 30));   // the cycle that holds TODAY opened on 21 Sep (the default cycle)

            assertThat(service.earliestRaiseCycle(priya, TODAY)).isEqualTo(LocalDate.of(2026, 10, 21));
            assertThat(refusal(() -> pay("PERFORMANCE_BONUS", "40000", 10, 2026)).getReason())
                    .contains("was on probation (until 30 Sep 2026)").contains("NOV 2026");
            assertThat(pay("PERFORMANCE_BONUS", "40000", 11, 2026).getStatus()).isEqualTo(Status.PENDING);

            priya.setProbationEndDate(LocalDate.of(2026, 3, 31));   // long over: nothing is held back
            assertThat(service.earliestRaiseCycle(priya, TODAY)).isNull();
        }

        @Test
        @DisplayName("an intern gets no raise, performance bonus or performance allowance")
        void internGetsNoRaiseOrPerformancePay() {
            priya.setEmploymentType("Intern");
            priya.setDesignation("Intern");

            assertThat(refusal(() -> propose("900000", 11, 2026, "r")).getReason()).contains("is an intern");
            assertThat(refusal(() -> pay("PERFORMANCE_BONUS", "40000", 11, 2026)).getReason()).contains("is an intern");
            assertThat(refusal(() -> pay("QUARTERLY_PERFORMANCE_ALLOWANCE", "4000", 11, 2026)).getReason()).contains("is an intern");
            assertThat(pay("FESTIVAL_BONUS", "4000", 11, 2026).getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("an unknown, deleted or no-longer-employed employee cannot be given a raise")
        void employeeMustBeCurrentlyEmployed() {
            when(employeeRepository.findByEmployeeId("EMP-X")).thenReturn(Optional.empty());
            assertThat(refusal(() -> service.proposeIncrement("m", "EMP-X", 11, 2026, new BigDecimal("900000"), "r", TODAY))
                    .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

            priya.setIsDeleted(true);
            assertThat(refusal(() -> propose("900000", 11, 2026, "r")).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

            priya.setIsDeleted(false);
            priya.setStatus("Terminated");
            assertThat(refusal(() -> propose("900000", 11, 2026, "r")).getReason()).contains("Terminated");
            verify(requests, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("a reason is required, and not a wall of text")
        void reasonRequired() {
            assertThat(refusal(() -> propose("900000", 11, 2026, "   ")).getReason()).contains("reason");
            assertThat(refusal(() -> propose("900000", 11, 2026, null)).getReason()).contains("reason");
            assertThat(refusal(() -> propose("900000", 11, 2026, "x".repeat(501))).getReason()).contains("500");
        }

        @Test
        @DisplayName("the new CTC must be higher than today's; a pay cut goes through HR")
        void mustBeAnIncrease() {
            assertThat(refusal(() -> propose("720000", 11, 2026, "r")).getReason()).contains("higher");
            assertThat(refusal(() -> propose("500000", 11, 2026, "r")).getReason()).contains("pay cut");
        }

        @Test
        @DisplayName("a raise can be any positive percentage (including over 20% and over 100%); only an absurd CTC above 10 crore is refused")
        void anyPercentageIsAllowed() {
            assertThat(propose("1008000", 11, 2026, "r").getNewAnnualCtc()).as("40% raise").isEqualByComparingTo("1008000");
            assertThat(refusal(() -> service.proposeIncrement("m", "EMP-P", "ANNUAL_INCREMENT", 11, 2026,
                    new BigDecimal("100000001"), "r", TODAY)).getReason()).contains("typing mistake");
        }

        @Test
        @DisplayName("raises are uncapped by default (any positive percentage), and configured bounds are still enforced when Admin sets them")
        void raiseRange() {
            // Uncapped defaults: 1% and 150% both pass for ANNUAL_INCREMENT; 200% passes for PROMOTION_INCREMENT
            assertThat(service.proposeIncrement("m", "EMP-P", "ANNUAL_INCREMENT", 11, 2026, new BigDecimal("727200"), "r", TODAY).getPayType())
                    .isEqualTo("ANNUAL_INCREMENT");
            assertThat(service.proposeIncrement("m", "EMP-P", "PROMOTION_INCREMENT", 11, 2026, new BigDecimal("2160000"), "r", TODAY).getPayType())
                    .isEqualTo("PROMOTION_INCREMENT");

            // When Admin configures explicit bounds (3% to 20% for annual increment), they are enforced
            payTypeRows.stream().filter(t -> t.getCode().equals("ANNUAL_INCREMENT")).findFirst().ifPresent(t -> {
                t.setMinValue(new BigDecimal("3.00"));
                t.setMaxValue(new BigDecimal("20.00"));
            });
            ResponseStatusException low = refusal(() -> service.proposeIncrement("m", "EMP-P", "ANNUAL_INCREMENT", 11, 2026,
                    new BigDecimal("741599"), "r", TODAY));
            assertThat(low.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(low.getReason()).contains("below the least").contains("annual increment (appraisal)").contains("3% to 20% rise")
                    .contains("2.9999%");
            assertThat(refusal(() -> service.proposeIncrement("m", "EMP-P", "ANNUAL_INCREMENT", 11, 2026, new BigDecimal("864001"), "r", TODAY))
                    .getReason()).contains("above the most");
        }

        @Test
        @DisplayName("a raise needs a raise pay type: a bonus type, an unknown one, or one the system makes is refused; none named means the annual increment")
        void raiseTypeRules() {
            assertThat(refusal(() -> service.proposeIncrement("m", "EMP-P", "SPOT_AWARD", 11, 2026, new BigDecimal("800000"), "r", TODAY))
                    .getReason()).contains("is not a raise");
            assertThat(refusal(() -> service.proposeIncrement("m", "EMP-P", "NO_SUCH", 11, 2026, new BigDecimal("800000"), "r", TODAY))
                    .getReason()).contains("is not a pay type");
            assertThat(refusal(() -> service.proposeIncrement("m", "EMP-P", "ARREARS_INCREMENT", 11, 2026, new BigDecimal("800000"), "r", TODAY))
                    .getReason()).contains("is not a raise");
            assertThat(service.proposeIncrement("m", "EMP-P", 11, 2026, new BigDecimal("800000"), "r", TODAY).getPayType())
                    .as("none named").isEqualTo("ANNUAL_INCREMENT");
        }

        @Test
        @DisplayName("whole rupees only, and a number must be given")
        void wholeRupeesOnly() {
            assertThat(refusal(() -> propose("900000.50", 11, 2026, "r")).getReason()).contains("whole-rupee");
            assertThat(propose("900000.00", 11, 2026, "r").getNewAnnualCtc()).isEqualByComparingTo("900000");
            assertThat(refusal(() -> service.proposeIncrement("m", "EMP-P", 11, 2026, null, "r", TODAY)).getReason())
                    .contains("Enter the new annual CTC");
            assertThat(refusal(() -> propose("0", 11, 2026, "r")).getReason()).contains("Enter the new annual CTC");
        }

        @Test
        @DisplayName("an employee with no CTC on record has nothing to raise")
        void noCtcOnRecord() {
            priya.setAnnualCtc(null);
            priya.setSalary(null);
            ResponseStatusException e = refusal(() -> propose("900000", 11, 2026, "r"));
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("no CTC on record");
        }

        @Test
        @DisplayName("the first pay month must be a real month inside a 12-back / 6-ahead window of the current cycle")
        void payMonthWindow() {
            assertThat(refusal(() -> propose("900000", 13, 2026, "r")).getReason()).contains("valid pay month");
            assertThat(refusal(() -> propose("900000", 0, 2026, "r")).getReason()).contains("valid pay month");

            // the current cycle (opened 21-Sep) is the OCTOBER pay month; 12 back = OCT 2025 pay, 6 ahead = APR 2027 pay
            assertThat(propose("900000", 10, 2025, "r").getEffectiveFrom()).isEqualTo(LocalDate.of(2025, 9, 21));
            assertThat(refusal(() -> propose("900000", 9, 2025, "r")).getReason()).contains("12 months back");
            assertThat(propose("900000", 4, 2027, "r").getEffectiveFrom()).isEqualTo(LocalDate.of(2027, 3, 21));
            assertThat(refusal(() -> propose("900000", 5, 2027, "r")).getReason()).contains("6 months ahead");
        }

        @Test
        @DisplayName("a raise cannot start before the pay cycle the employee joined in")
        void notBeforeJoining() {
            priya.setJoinDate(LocalDate.of(2026, 9, 5));    // inside the cycle that opened 21-Aug (the SEPTEMBER pay month's)
            assertThat(refusal(() -> propose("900000", 8, 2026, "r")).getReason()).contains("joined on 2026-09-05");
            assertThat(propose("900000", 9, 2026, "r").getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 8, 21));
        }

        @Test
        @DisplayName("only one open proposal per employee, whether the service sees it or the database does")
        void oneOpenProposal() {
            when(requests.pendingIncrementFor("EMP-P")).thenReturn(Optional.of(new CompensationRequest()));
            ResponseStatusException e = refusal(() -> propose("900000", 11, 2026, "r"));
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("already an open raise proposal");

            // two submits at the same moment: the check above passes for both, the partial unique index stops the second
            when(requests.pendingIncrementFor("EMP-P")).thenReturn(Optional.empty());
            when(requests.saveAndFlush(any(CompensationRequest.class))).thenThrow(new DataIntegrityViolationException("uq_comp_req_pending_increment"));
            assertThat(refusal(() -> propose("900000", 11, 2026, "r")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        }

        @Test
        @DisplayName("a new raise must start after the latest approved one (two on the same date would make the old CTC ambiguous)")
        void mustFollowTheLatestApprovedRaise() {
            CompensationRequest approved = new CompensationRequest();
            approved.setEffectiveFrom(LocalDate.of(2026, 10, 21));      // NOV 2026 pay
            when(requests.latestApprovedIncrementFor("EMP-P")).thenReturn(Optional.of(approved));

            ResponseStatusException same = refusal(() -> propose("900000", 11, 2026, "r"));
            assertThat(same.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(same.getReason()).contains("NOV 2026").contains("later pay month");
            assertThat(refusal(() -> propose("900000", 10, 2026, "r")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(propose("900000", 12, 2026, "r").getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 11, 21));
        }
    }

    // ═══ cancelling ══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("cancelling")
    class Cancelling {

        private CompensationRequest pending(String createdBy) {
            CompensationRequest r = new CompensationRequest();
            r.setId(41L);
            r.setKind(Kind.INCREMENT);
            r.setEmployeeId("EMP-P");
            r.setStatus(Status.PENDING);
            r.setCreatedBy(createdBy);
            when(requests.lockById(41L)).thenReturn(Optional.of(r));
            return r;
        }

        @Test
        @DisplayName("whoever made a request can withdraw it while it waits")
        void makerCancelsWhilePending() {
            CompensationRequest r = pending("manager");
            assertThat(service.cancel(41L, "manager").getStatus()).isEqualTo(Status.CANCELLED);
            verify(requests).save(r);
        }

        @Test
        @DisplayName("nobody else can, and nothing decided can be withdrawn")
        void othersAndDecidedOnesCannot() {
            CompensationRequest r = pending("manager");
            assertThat(refusal(() -> service.cancel(41L, "someone.else")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            r.setStatus(Status.APPROVED);
            assertThat(refusal(() -> service.cancel(41L, "manager")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            verify(requests, never()).save(any());
        }
    }

    // ═══ deciding ════════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("deciding")
    class Deciding {

        private CompensationRequest pendingIncrement() {
            CompensationRequest r = new CompensationRequest();
            r.setId(41L);
            r.setKind(Kind.INCREMENT);
            r.setEmployeeId("EMP-P");
            r.setEmployeeName("Priya");
            r.setOldAnnualCtc(new BigDecimal("720000"));
            r.setNewAnnualCtc(new BigDecimal("900000"));
            r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
            r.setReason("Annual review");
            r.setStatus(Status.PENDING);
            r.setCreatedBy("manager");
            when(requests.lockById(41L)).thenReturn(Optional.of(r));
            return r;
        }

        @Test
        @DisplayName("approving applies the raise, then marks the request, then writes the ledger: in that order, once")
        void approveAppliesThenRecords() {
            CompensationRequest r = pendingIncrement();

            CompensationRequest out = service.approve(41L, "hr.priya", "HR", "  Matches the appraisal  ");

            assertThat(out.getStatus()).isEqualTo(Status.APPROVED);
            assertThat(out.getReviewedBy()).isEqualTo("hr.priya");
            assertThat(out.getReviewedAt()).isBeforeOrEqualTo(LocalDateTime.now());
            assertThat(out.getReviewNote()).isEqualTo("Matches the appraisal");

            org.mockito.InOrder order = inOrder(incrementService, requests, approvalHistory);
            order.verify(incrementService).apply(r, "hr.priya", java.util.Set.of());
            order.verify(requests).save(r);
            order.verify(approvalHistory).record(eq(Domain.COMPENSATION_REQUEST), eq("41"), anyString(), eq("EMP-P"), eq("Priya"),
                    eq(Decision.APPROVED), eq("Matches the appraisal"), anyString(), eq("hr.priya"), eq("HR"));
            assertThat(published(CompensationNotice.class))
                    .containsExactly(new CompensationNotice(CompensationNotice.Type.APPROVED, r));
        }

        @Test
        @DisplayName("HR cannot approve a raise that would start while the person is on probation (put on it since, or asked before the rule)")
        void approveRechecksProbation() {
            pendingIncrement();                                     // from NOV 2026 pay
            priya.setStatus("Probation");
            priya.setProbationEndDate(LocalDate.of(2027, 3, 1));

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null));
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("currently on probation (until 1 Mar 2027)").contains("Reject this request");
            verify(incrementService, never()).apply(any(), anyString(), any());
            verify(requests, never()).save(any());
        }

        @Test
        @DisplayName("the ledger line says what was decided, in words")
        void ledgerLabelAndDetail() {
            pendingIncrement();
            service.approve(41L, "hr.priya", "HR", null);

            ArgumentCaptor<String> label = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
            verify(approvalHistory).record(any(), anyString(), label.capture(), anyString(), anyString(), any(), any(),
                    detail.capture(), anyString(), anyString());
            assertThat(label.getValue()).isEqualTo("Annual increment (appraisal) ₹7,20,000 -> ₹9,00,000 (NOV 2026)");
            assertThat(detail.getValue()).contains("+25.00%").contains("NOV 2026").contains("Annual review");
        }

        @Test
        @DisplayName("a back-dated raise's ledger line says how much arrears it queued and for which pay month")
        void ledgerMentionsQueuedArrears() {
            pendingIncrement();
            CompensationRequest arrears = new CompensationRequest();
            arrears.setId(55L);
            arrears.setKind(Kind.ARREARS);
            arrears.setAmount(new BigDecimal("29032"));
            arrears.setEffectiveFrom(LocalDate.of(2026, 9, 21));
            when(requests.findBySourceRequestIdInAndDeletedAtIsNull(List.of(41L))).thenReturn(List.of(arrears));

            service.approve(41L, "hr.priya", "HR", null);

            ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
            verify(approvalHistory).record(any(), anyString(), anyString(), anyString(), anyString(), any(), any(),
                    detail.capture(), anyString(), anyString());
            assertThat(detail.getValue()).contains("Arrears of ₹29,032 queued for OCT 2026 pay.");
        }

        @Test
        @DisplayName("whoever made the request can never decide it")
        void makerCannotDecide() {
            pendingIncrement();
            assertThat(refusal(() -> service.approve(41L, "manager", "ADMIN", null)).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(refusal(() -> service.reject(41L, "manager", "ADMIN", "no")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            verify(incrementService, never()).apply(any(), anyString(), any());
            verify(approvalHistory, never()).record(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
            org.mockito.Mockito.verifyNoInteractions(events);
        }

        @Test
        @DisplayName("a raise cannot be approved for someone who has left: the CTC of a leaver is not changed")
        void aRaiseForSomeoneWhoHasLeft() {
            CompensationRequest r = pendingIncrement();
            priya.setStatus("Terminated");

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("Priya is now Terminated");
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
            verify(incrementService, never()).apply(any(), anyString(), any());
        }

        @Test
        @DisplayName("a request already decided cannot be decided again")
        void alreadyDecided() {
            CompensationRequest r = pendingIncrement();
            r.setStatus(Status.REJECTED);
            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null));
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("already been rejected");
            verify(incrementService, never()).apply(any(), anyString(), any());
        }

        @Test
        @DisplayName("if applying fails (the CTC changed since the proposal), nothing is marked approved and nothing reaches the ledger")
        void staleProposalLeavesNothingBehind() {
            CompensationRequest r = pendingIncrement();
            org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "CTC is now ₹8,00,000"))
                    .when(incrementService).apply(r, "hr.priya", java.util.Set.of());

            assertThat(refusal(() -> service.approve(41L, "hr.priya", "HR", null)).getReason()).contains("8,00,000");

            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
            assertThat(r.getReviewedBy()).isNull();
            verify(requests, never()).save(any());
            verify(approvalHistory, never()).record(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
            org.mockito.Mockito.verifyNoInteractions(events);
        }

        @Test
        @DisplayName("a raise approved for the same or a later month in the meantime blocks this one")
        void aRaiseApprovedMeanwhile() {
            pendingIncrement();
            CompensationRequest other = new CompensationRequest();
            other.setEffectiveFrom(LocalDate.of(2026, 10, 21));
            when(requests.latestApprovedIncrementFor("EMP-P")).thenReturn(Optional.of(other));

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null));
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("was approved for Priya after this was proposed");
            verify(incrementService, never()).apply(any(), anyString(), any());
        }

        @Test
        @DisplayName("rejecting needs a reason, is recorded in the ledger with it, and applies nothing")
        void rejectNeedsAReason() {
            CompensationRequest r = pendingIncrement();
            assertThat(refusal(() -> service.reject(41L, "hr.priya", "HR", "  ")).getReason()).contains("reason is required");
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);

            CompensationRequest out = service.reject(41L, "hr.priya", "HR", "Not in budget this quarter");

            assertThat(out.getStatus()).isEqualTo(Status.REJECTED);
            assertThat(out.getReviewNote()).isEqualTo("Not in budget this quarter");
            verify(incrementService, never()).apply(any(), anyString(), any());
            verify(approvalHistory).record(eq(Domain.COMPENSATION_REQUEST), eq("41"), anyString(), eq("EMP-P"), eq("Priya"),
                    eq(Decision.REJECTED), eq("Not in budget this quarter"), anyString(), eq("hr.priya"), eq("HR"));
        }

        @Test
        @DisplayName("the months HR ticked as skipped are the months the raise is applied with, so a whole month is owed for each")
        void tickedMonthsReachTheRaise() {
            CompensationRequest r = pendingIncrement();
            java.util.Set<LocalDate> skipped = java.util.Set.of(LocalDate.of(2025, 11, 21), LocalDate.of(2025, 12, 21));

            service.approve(41L, "hr.priya", "HR", null, skipped, TODAY);

            verify(incrementService).apply(r, "hr.priya", skipped);
            verify(incrementService, never()).apply(r, "hr.priya", java.util.Set.of());
        }

        @Test
        @DisplayName("an unknown request is a 404")
        void unknownRequest() {
            when(requests.lockById(99L)).thenReturn(Optional.empty());
            assertThat(refusal(() -> service.approve(99L, "hr.priya", "HR", null)).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }
    }

    // ═══ one-off payments (bonus / performance allowance / arrears) ═════════════════════════

    private static final LocalDate OCT_CYCLE = LocalDate.of(2026, 9, 21);        // OCT 2026 pay: the cycle "today" is in
    private static final LocalDate NOV_CYCLE = LocalDate.of(2026, 10, 21);

    private PayrollRunOf runOf(LocalDate cycleStart, com.ofps.model.PayrollRunStatus status) {
        com.ofps.model.PayrollRun r = new com.ofps.model.PayrollRun();
        r.setId(java.util.UUID.randomUUID());
        r.setCycleStart(cycleStart);
        r.setStatus(status);
        return new PayrollRunOf(r);
    }

    /** Registers the run with the fake run table and hands it back. */
    private class PayrollRunOf {
        final com.ofps.model.PayrollRun run;
        PayrollRunOf(com.ofps.model.PayrollRun run) {
            this.run = run;
            java.util.List<com.ofps.model.PayrollRun> all = new java.util.ArrayList<>(runs.findAll());
            all.add(run);
            when(runs.findAll()).thenReturn(all);
        }
    }

    private CompensationRequest committed(long id, Kind kind, Status status, String amount, String reason) {
        CompensationRequest c = new CompensationRequest();
        c.setId(id);
        c.setKind(kind);
        c.setStatus(status);
        c.setEmployeeId("EMP-P");
        c.setAmount(new BigDecimal(amount));
        c.setReason(reason);
        c.setEffectiveFrom(OCT_CYCLE);
        c.setSource(CompensationRequest.SOURCE_MANAGER);
        return c;
    }

    @Nested
    @DisplayName("proposing a bonus, performance allowance or arrears payment")
    class ProposingAPayment {

        /** A payment of this pay type for the pay month given. */
        private CompensationRequest pay(String payType, String amount, int month, int year, String reason) {
            return service.proposeAdjustment("manager", "EMP-P", payType, month, year, new BigDecimal(amount), reason, null, null, TODAY);
        }

        /** A spot award (₹1,000 to ₹10,000, four a year) for OCT 2026 pay: the pay type most of these tests need. */
        private CompensationRequest bonus(String amount) {
            return pay("SPOT_AWARD", amount, 10, 2026, "Q2 target met");
        }

        /** The salary of a skipped month: the pay month it is paid in is OCT 2026. */
        private CompensationRequest skipped(String amount, int relatesMonth, int relatesYear) {
            return service.proposeAdjustment("manager", "EMP-P", "ARREARS_SKIPPED_SALARY", 10, 2026, new BigDecimal(amount),
                    "No salary was paid that month", relatesMonth, relatesYear, TODAY);
        }

        // ── every request waits for HR ──────────────────────────────────────

        @Test
        @DisplayName("every payment waits for HR, whatever its size: even the smallest is PENDING, nothing is queued, HR is told, no ledger row")
        void everyPaymentWaitsForHr() {
            for (String amount : List.of("1000", "5000", "10000")) {
                CompensationRequest r = bonus(amount);
                assertThat(r.getStatus()).as("₹" + amount).isEqualTo(Status.PENDING);
                assertThat(r.getReviewedAt()).isNull();
                assertThat(r.getReviewedBy()).isNull();
                assertThat(r.getReviewNote()).isNull();
            }
            assertThat(published(CompensationQueuedEvent.class)).as("nothing reaches a run before HR has approved it").isEmpty();
            assertThat(published(CompensationNotice.class)).hasSize(3)
                    .allSatisfy(n -> assertThat(n.type()).isEqualTo(CompensationNotice.Type.NEEDS_DECISION));
            org.mockito.Mockito.verifyNoInteractions(approvalHistory);
        }

        @Test
        @DisplayName("it is stored with its pay type, the cycle start of its pay month and who made it; the audit line says it went to HR")
        void storedWithItsPayType() {
            CompensationRequest r = bonus("5000");

            assertThat(r.getKind()).isEqualTo(Kind.BONUS);
            assertThat(r.getPayType()).isEqualTo("SPOT_AWARD");
            assertThat(r.getAmount()).isEqualByComparingTo("5000");
            assertThat(r.getEffectiveFrom()).isEqualTo(OCT_CYCLE);
            assertThat(r.getSource()).isEqualTo(CompensationRequest.SOURCE_MANAGER);
            assertThat(r.getCreatedBy()).isEqualTo("manager");
            assertThat(r.getRelatesFrom()).as("only the salary of a skipped month is about another month").isNull();
            ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
            verify(audit).log(eq("manager"), eq("COMPENSATION_ADJUSTMENT_PROPOSED"), eq("PAYROLL"), text.capture());
            assertThat(text.getValue()).contains("Spot award (recognition) of ₹5,000").contains("sent to HR for approval");
        }

        // ── the range of each pay type ──────────────────────────────────────

        @Test
        @DisplayName("an amount in rupees must be inside the pay type's range: the least and the most are allowed, a rupee outside is not")
        void rangeInRupees() {
            assertThat(bonus("1000").getStatus()).as("the least").isEqualTo(Status.PENDING);
            assertThat(bonus("10000").getStatus()).as("the most").isEqualTo(Status.PENDING);

            assertThat(refusal(() -> bonus("999")).getReason()).contains("₹999").contains("below the least")
                    .contains("a spot award (recognition)").contains("₹1,000 to ₹10,000");
            assertThat(refusal(() -> bonus("10001")).getReason()).contains("above the most").contains("₹1,000 to ₹10,000");
            verify(requests, org.mockito.Mockito.times(2)).saveAndFlush(any());
        }

        @Test
        @DisplayName("a pay type measured as a share of CTC is checked in rupees for that person: 5% to 20% of ₹7,20,000 is ₹36,000 to ₹1,44,000")
        void rangeAsAShareOfCtc() {
            assertThat(pay("PERFORMANCE_BONUS", "36000", 10, 2026, "Annual variable pay").getStatus()).isEqualTo(Status.PENDING);
            assertThat(pay("PERFORMANCE_BONUS", "144000", 10, 2026, "Annual variable pay, top rating").getStatus()).isEqualTo(Status.PENDING);

            ResponseStatusException low = refusal(() -> pay("PERFORMANCE_BONUS", "35999", 10, 2026, "x"));
            assertThat(low.getReason()).contains("below the least").contains("5% to 20% of annual CTC")
                    .contains("₹36,000 to ₹1,44,000 for Priya");
            assertThat(refusal(() -> pay("PERFORMANCE_BONUS", "144001", 10, 2026, "x")).getReason()).contains("above the most");
        }

        @Test
        @DisplayName("each pay type has its own range: the same ₹30,000 is fine as a referral bonus and too much for a festival bonus")
        void eachTypeHasItsOwnRange() {
            assertThat(pay("REFERRAL_BONUS", "30000", 10, 2026, "Referred a developer who has joined").getStatus()).isEqualTo(Status.PENDING);
            assertThat(refusal(() -> pay("FESTIVAL_BONUS", "30000", 10, 2026, "Diwali")).getReason())
                    .contains("above the most").contains("₹2,000 to ₹25,000");
            assertThat(pay("QUARTERLY_PERFORMANCE_ALLOWANCE", "1500", 10, 2026, "Q2").getKind()).isEqualTo(Kind.PERFORMANCE_ALLOWANCE);
            assertThat(refusal(() -> pay("QUARTERLY_PERFORMANCE_ALLOWANCE", "1499", 10, 2026, "Q2")).getReason()).contains("below the least");
        }

        @Test
        @DisplayName("the structure is read on every request: a range Admin has just changed is the one the next request is held to")
        void theStructureIsReadEveryTime() {
            assertThat(refusal(() -> bonus("12000")).getReason()).contains("above the most");

            row("SPOT_AWARD").setMaxValue(new BigDecimal("12000.00"));          // Admin raises the most of a spot award

            assertThat(bonus("12000").getStatus()).isEqualTo(Status.PENDING);
            assertThat(refusal(() -> bonus("12001")).getReason()).contains("₹1,000 to ₹12,000");
        }

        @Test
        @DisplayName("a pay type measured against CTC cannot be checked for someone with no CTC on record, and says so; a rupee one still can")
        void noCtcOnRecord() {
            priya.setAnnualCtc(null);
            priya.setSalary(null);

            assertThat(refusal(() -> pay("PERFORMANCE_BONUS", "40000", 10, 2026, "x")).getReason()).contains("no CTC on record");
            assertThat(bonus("5000").getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("a pay type must be one a manager can ask for: unknown, a raise, or one the system makes itself is refused; so is none")
        void payTypeMustBeProposable() {
            assertThat(refusal(() -> pay("NO_SUCH_TYPE", "5000", 10, 2026, "x")).getReason()).contains("is not a pay type");
            assertThat(refusal(() -> pay("ANNUAL_INCREMENT", "5000", 10, 2026, "x")).getReason()).contains("is a raise");
            assertThat(refusal(() -> pay("ARREARS_INCREMENT", "5000", 10, 2026, "x")).getReason()).contains("worked out by the system");
            assertThat(refusal(() -> pay("", "5000", 10, 2026, "x")).getReason()).contains("Choose what the request is for");
            verify(requests, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("a caller that names only the kind gets that kind's default pay type; a raise, or nothing, is not a payment")
        void kindsFallBackToTheDefaultType() {
            assertThat(service.proposeAdjustment("m", "EMP-P", Kind.BONUS, 10, 2026, new BigDecimal("40000"), "a", TODAY).getPayType())
                    .isEqualTo("PERFORMANCE_BONUS");
            assertThat(service.proposeAdjustment("m", "EMP-P", Kind.PERFORMANCE_ALLOWANCE, 10, 2026, new BigDecimal("2000"), "b", TODAY)
                    .getPayType()).isEqualTo("QUARTERLY_PERFORMANCE_ALLOWANCE");
            // arrears' default type is the salary of a skipped month, and that needs to say which month
            assertThat(refusal(() -> service.proposeAdjustment("m", "EMP-P", Kind.ARREARS, 10, 2026, new BigDecimal("30000"), "c", TODAY))
                    .getReason()).contains("Choose the month whose salary was skipped");

            assertThat(refusal(() -> service.proposeAdjustment("m", "EMP-P", Kind.INCREMENT, 10, 2026, BigDecimal.TEN, "r", TODAY))
                    .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(refusal(() -> service.proposeAdjustment("m", "EMP-P", (Kind) null, 10, 2026, BigDecimal.TEN, "r", TODAY))
                    .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }

        // ── the salary of a skipped month ───────────────────────────────────

        @Test
        @DisplayName("the salary of a skipped month: a past month OFPS holds no payroll for, paid with the pay month chosen, and it remembers which month it is for")
        void aSkippedMonthsSalary() {
            CompensationRequest r = skipped("60000", 8, 2026);          // AUG 2026 pay: the cycle that opened 21-Jul

            assertThat(r.getKind()).isEqualTo(Kind.ARREARS);
            assertThat(r.getPayType()).isEqualTo("ARREARS_SKIPPED_SALARY");
            assertThat(r.getRelatesFrom()).isEqualTo(LocalDate.of(2026, 7, 21));
            assertThat(r.getRelatesTo()).isEqualTo(LocalDate.of(2026, 7, 21));
            assertThat(r.getEffectiveFrom()).as("paid with OCT 2026 pay").isEqualTo(OCT_CYCLE);
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
            ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
            verify(audit).log(eq("manager"), eq("COMPENSATION_ADJUSTMENT_PROPOSED"), eq("PAYROLL"), text.capture());
            assertThat(text.getValue()).contains("for the skipped salary of AUG 2026");
        }

        @Test
        @DisplayName("its range is in months of pay at what the pay was that month: a quarter of a month to a whole month")
        void itsRangeIsInMonthsOfPay() {
            assertThat(skipped("15000", 8, 2026).getStatus()).as("a quarter of ₹60,000").isEqualTo(Status.PENDING);
            assertThat(skipped("60000", 7, 2026).getStatus()).as("a whole month").isEqualTo(Status.PENDING);

            assertThat(refusal(() -> skipped("14999", 6, 2026)).getReason()).contains("below the least")
                    .contains("0.25 to 1 month of pay").contains("₹15,000 to ₹60,000");
            assertThat(refusal(() -> skipped("60001", 6, 2026)).getReason()).contains("above the most");
        }

        @Test
        @DisplayName("a month paid at the old pay, before a later raise, is judged at that pay and not at today's")
        void atThePayOfThen() {
            CompensationRequest later = new CompensationRequest();
            later.setOldAnnualCtc(new BigDecimal("600000"));
            when(requests.firstApprovedIncrementAfter("EMP-P", LocalDate.of(2026, 7, 21))).thenReturn(Optional.of(later));

            // ₹6,00,000 a year was ₹50,000 a month then, so a whole month is ₹50,000 and not today's ₹60,000
            assertThat(refusal(() -> skipped("55000", 8, 2026)).getReason()).contains("above the most").contains("₹12,500 to ₹50,000");
            assertThat(skipped("50000", 8, 2026).getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("a skipped month must have passed, be at most a year back, after the person joined, and one OFPS holds no payroll for")
        void whichMonthsCanBeSkipped() {
            assertThat(refusal(() -> service.proposeAdjustment("m", "EMP-P", "ARREARS_SKIPPED_SALARY", 10, 2026,
                    new BigDecimal("30000"), "r", null, null, TODAY)).getReason()).contains("Choose the month whose salary was skipped");
            assertThat(refusal(() -> skipped("30000", 10, 2026)).getReason()).as("the current pay month").contains("current pay month or a later one");
            assertThat(refusal(() -> skipped("30000", 11, 2026)).getReason()).contains("current pay month or a later one");
            assertThat(skipped("30000", 10, 2025).getStatus()).as("exactly 12 months back").isEqualTo(Status.PENDING);
            assertThat(refusal(() -> skipped("30000", 9, 2025)).getReason()).contains("at most 12 months back");

            priya.setJoinDate(LocalDate.of(2026, 7, 25));            // joined in the cycle that opened 21-Jul: AUG 2026 pay
            assertThat(refusal(() -> skipped("30000", 7, 2026)).getReason()).contains("joined on 2026-07-25").contains("AUG 2026");

            priya.setJoinDate(LocalDate.of(2024, 1, 1));
            when(arrearsService.hasPayrollRecord("EMP-P", LocalDate.of(2026, 7, 21))).thenReturn(true);
            ResponseStatusException paid = refusal(() -> skipped("30000", 8, 2026));
            assertThat(paid.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(paid.getReason()).contains("already holds a payroll record").contains("AUG 2026").contains("was not skipped");
        }

        @Test
        @DisplayName("a second request for the same skipped month is refused while the first is held; another month is fine")
        void oneRequestPerSkippedMonth() {
            CompensationRequest held = new CompensationRequest();
            held.setId(7L);
            held.setKind(Kind.ARREARS);
            held.setPayType("ARREARS_SKIPPED_SALARY");
            held.setStatus(Status.PENDING);
            held.setEmployeeId("EMP-P");
            held.setRelatesTo(LocalDate.of(2026, 7, 21));
            when(requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(List.of("EMP-P"))).thenReturn(List.of(held));

            ResponseStatusException e = refusal(() -> skipped("30000", 8, 2026));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("already a request (#7)").contains("AUG 2026");
            assertThat(skipped("30000", 9, 2026).getStatus()).isEqualTo(Status.PENDING);

            held.setStatus(Status.REJECTED);
            assertThat(skipped("30000", 8, 2026).getStatus()).as("a rejected request does not hold the month").isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("the picker offers only months a request would be accepted for: passed, since joining, up to a year back, no payroll record; newest first")
        void skippedMonthOptions() {
            priya.setJoinDate(LocalDate.of(2026, 5, 10));            // joined in the cycle that opened 21-Apr: MAY 2026 pay
            when(arrearsService.cyclesWithRecord("EMP-P")).thenReturn(java.util.Set.of(LocalDate.of(2026, 6, 21), LocalDate.of(2026, 8, 21)));
            CompensationRequest asked = new CompensationRequest();
            asked.setId(7L);
            asked.setKind(Kind.ARREARS);
            asked.setPayType("ARREARS_SKIPPED_SALARY");
            asked.setStatus(Status.APPROVED);
            asked.setRelatesTo(LocalDate.of(2026, 7, 21));
            when(requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(List.of("EMP-P"))).thenReturn(List.of(asked));

            List<CompensationRequestService.SkippedMonth> options = service.skippedMonthOptions("EMP-P", TODAY);

            // SEP 2026 and JUL 2026 are paid in OFPS; APR 2026 is before they joined; OCT 2026 is the current month
            assertThat(options).extracting(CompensationRequestService.SkippedMonth::label).containsExactly("AUG 2026", "JUN 2026", "MAY 2026");
            assertThat(options.get(0).monthlyPay()).isEqualByComparingTo("60000");
            assertThat(options.get(0).least()).isEqualByComparingTo("15000");
            assertThat(options.get(0).most()).isEqualByComparingTo("60000");
            assertThat(options.get(0).requestId()).as("a request is already made for AUG 2026").isEqualTo(7L);
            assertThat(options.get(1).requestId()).isNull();
        }

        // ── the rest of the rules of a payment ──────────────────────────────

        @Test
        @DisplayName("a reason is required, and not a novel")
        void reasonRules() {
            assertThat(refusal(() -> pay("SPOT_AWARD", "1000", 10, 2026, "   ")).getReason()).contains("reason is required");
            assertThat(refusal(() -> pay("SPOT_AWARD", "1000", 10, 2026, null)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(refusal(() -> pay("SPOT_AWARD", "1000", 10, 2026, "x".repeat(501))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }

        @Test
        @DisplayName("the amount must be a positive rupee-and-paise figure no bigger than a year of the person's CTC")
        void amountRules() {
            assertThat(refusal(() -> service.proposeAdjustment("m", "EMP-P", "SPOT_AWARD", 10, 2026, null, "r", null, null, TODAY)).getStatusCode())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(refusal(() -> bonus("0")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(refusal(() -> bonus("-500")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(refusal(() -> bonus("1000.255")).getReason()).contains("two decimal places");
            assertThat(refusal(() -> bonus("720001")).getReason()).contains("more than a whole year").contains("7,20,000");

            assertThat(bonus("1000.50").getAmount()).isEqualByComparingTo("1000.5");
        }

        @Test
        @DisplayName("a month whose run is signed off is closed, and the message names the earliest month that can still take it")
        void signedOffMonthIsClosed() {
            runOf(OCT_CYCLE, com.ofps.model.PayrollRunStatus.APPROVED);
            runOf(LocalDate.of(2026, 8, 21), com.ofps.model.PayrollRunStatus.PAID);

            ResponseStatusException oct = refusal(() -> bonus("1000"));
            assertThat(oct.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(oct.getReason()).contains("OCT 2026 pay is closed").contains("NOV 2026");

            assertThat(refusal(() -> pay("SPOT_AWARD", "1000", 9, 2026, "r")).getReason()).contains("SEP 2026 pay is closed");
        }

        @Test
        @DisplayName("a month that has passed with no run has nothing to pay into")
        void aPastMonthWithNoRun() {
            ResponseStatusException e = refusal(() -> pay("SPOT_AWARD", "1000", 8, 2026, "r"));
            assertThat(e.getReason()).contains("AUG 2026 pay is closed").contains("OCT 2026");
        }

        @Test
        @DisplayName("the current month can take a payment while its run is open, in any state before sign-off, or not started")
        void openMonthsTakePayments() {
            assertThat(bonus("1000").getEffectiveFrom()).as("no run yet").isEqualTo(OCT_CYCLE);
            for (com.ofps.model.PayrollRunStatus status : List.of(com.ofps.model.PayrollRunStatus.DRAFT,
                    com.ofps.model.PayrollRunStatus.ATTENDANCE_LOCKED, com.ofps.model.PayrollRunStatus.COMPUTED,
                    com.ofps.model.PayrollRunStatus.MANAGER_REVIEW)) {
                when(runs.findAll()).thenReturn(List.of());
                runOf(OCT_CYCLE, status);
                assertThat(bonus("1000").getStatus()).as(status.name()).isEqualTo(Status.PENDING);
            }
        }

        @Test
        @DisplayName("up to 6 months ahead, not 7")
        void howFarAhead() {
            assertThat(pay("SPOT_AWARD", "1000", 4, 2027, "r").getEffectiveFrom()).isEqualTo(LocalDate.of(2027, 3, 21));
            assertThat(refusal(() -> pay("SPOT_AWARD", "1000", 5, 2027, "r")).getReason()).contains("6 months ahead");
            assertThat(refusal(() -> pay("SPOT_AWARD", "1000", 13, 2026, "r")).getReason()).contains("valid pay month");
            assertThat(refusal(() -> pay("SPOT_AWARD", "1000", 0, 2026, "r")).getReason()).contains("valid pay month");
        }

        @Test
        @DisplayName("nothing is paid for a pay month before the person joined")
        void notBeforeJoining() {
            priya.setJoinDate(LocalDate.of(2026, 10, 25));            // joined in the cycle that opened 21-Oct: NOV 2026 pay

            ResponseStatusException e = refusal(() -> bonus("1000"));

            assertThat(e.getReason()).contains("joined on 2026-10-25").contains("NOV 2026");
            assertThat(pay("SPOT_AWARD", "1000", 11, 2026, "r").getEffectiveFrom()).isEqualTo(NOV_CYCLE);
        }

        @Test
        @DisplayName("an unknown, deleted or no-longer-employed employee cannot be paid through a request")
        void employeeMustBeCurrentlyEmployed() {
            when(employeeRepository.findByEmployeeId("EMP-X")).thenReturn(Optional.empty());
            assertThat(refusal(() -> service.proposeAdjustment("m", "EMP-X", "SPOT_AWARD", 10, 2026, BigDecimal.TEN, "r", null, null, TODAY))
                    .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

            priya.setStatus("Terminated");
            assertThat(refusal(() -> bonus("1000")).getReason()).contains("Terminated").contains("a payment cannot be proposed");
            verify(requests, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("the same payment twice (a double click) is refused, the same amount for a different reason or pay type is not")
        void duplicates() {
            CompensationRequest earlier = committed(7, Kind.BONUS, Status.APPROVED, "5000", "Q2 target met");
            earlier.setPayType("SPOT_AWARD");
            when(requests.committedAdjustmentsFor("EMP-P", OCT_CYCLE)).thenReturn(List.of(earlier));

            ResponseStatusException e = refusal(() -> pay("SPOT_AWARD", "5000", 10, 2026, "  q2 TARGET met "));
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("duplicate of request #7");

            assertThat(pay("SPOT_AWARD", "5000", 10, 2026, "Referral bonus").getStatus()).isEqualTo(Status.PENDING);
            assertThat(pay("SPOT_AWARD", "5001", 10, 2026, "Q2 target met").getStatus()).isEqualTo(Status.PENDING);
            assertThat(pay("REFERRAL_BONUS", "5000", 10, 2026, "Q2 target met").getStatus()).as("another pay type").isEqualTo(Status.PENDING);
        }
    }

    @Nested
    @DisplayName("deciding a payment")
    class DecidingAPayment {

        private CompensationRequest pendingBonus() {
            CompensationRequest r = new CompensationRequest();
            r.setId(41L);
            r.setKind(Kind.BONUS);
            r.setEmployeeId("EMP-P");
            r.setEmployeeName("Priya");
            r.setAmount(new BigDecimal("40000"));
            r.setEffectiveFrom(OCT_CYCLE);
            r.setReason("Retention");
            r.setStatus(Status.PENDING);
            r.setCreatedBy("manager");
            when(requests.lockById(41L)).thenReturn(Optional.of(r));
            return r;
        }

        @Test
        @DisplayName("approving queues it for its month: no increment is applied, the ledger says what was approved, the run is told")
        void approve() {
            CompensationRequest r = pendingBonus();

            CompensationRequest out = service.approve(41L, "hr.priya", "HR", " Fine ", TODAY);

            assertThat(out.getStatus()).isEqualTo(Status.APPROVED);
            assertThat(out.getReviewedBy()).isEqualTo("hr.priya");
            assertThat(out.getReviewNote()).isEqualTo("Fine");
            verify(incrementService, never()).apply(any(), anyString(), any());
            ArgumentCaptor<String> label = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
            verify(approvalHistory).record(eq(Domain.COMPENSATION_REQUEST), eq("41"), label.capture(), eq("EMP-P"), eq("Priya"),
                    eq(Decision.APPROVED), eq("Fine"), detail.capture(), eq("hr.priya"), eq("HR"));
            assertThat(label.getValue()).isEqualTo("Annual performance bonus (variable pay) ₹40,000 (OCT 2026)");
            assertThat(detail.getValue()).contains("Annual performance bonus (variable pay) of ₹40,000 in OCT 2026 pay").contains("Retention");
            assertThat(published(CompensationQueuedEvent.class))
                    .containsExactly(new CompensationQueuedEvent("EMP-P", 41L, OCT_CYCLE, "hr.priya"));
            assertThat(published(CompensationNotice.class)).containsExactly(new CompensationNotice(CompensationNotice.Type.APPROVED, r));
            assertThat(r.getAppliedAt()).as("not in a run yet").isNull();
        }

        @Test
        @DisplayName("HR may take days: a bonus cannot be approved for someone who has since left or is serving notice (reject it)")
        void approveForSomeoneWhoHasLeft() {
            CompensationRequest r = pendingBonus();
            priya.setStatus("Resigned");

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("Priya is now Resigned").contains("Reject it");
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
            verify(requests, never()).save(any());
            org.mockito.Mockito.verifyNoInteractions(approvalHistory);
            org.mockito.Mockito.verifyNoInteractions(events);

            priya.setStatus("Notice Period");                                       // on the payroll, but nothing discretionary
            assertThat(refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY)).getReason()).contains("serving notice");
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("a request about someone who is no longer in the employee list cannot be approved either")
        void approveForSomeoneWhoIsGone() {
            CompensationRequest r = pendingBonus();
            priya.setIsDeleted(true);

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("no longer on the payroll");
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);

            priya.setIsDeleted(false);
            when(employeeRepository.findByEmployeeId("EMP-P")).thenReturn(Optional.empty());
            assertThat(refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY)).getReason()).contains("no longer on the payroll");
        }

        @Test
        @DisplayName("HR may take days: if the month was signed off meanwhile, approving is refused and nothing changes")
        void approveAfterTheMonthClosed() {
            CompensationRequest r = pendingBonus();
            runOf(OCT_CYCLE, com.ofps.model.PayrollRunStatus.PAID);

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("OCT 2026 pay is now closed").contains("Reject it");
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
            verify(requests, never()).save(any());
            org.mockito.Mockito.verifyNoInteractions(approvalHistory);
            org.mockito.Mockito.verifyNoInteractions(events);
        }

        @Test
        @DisplayName("the person who asked for it never approves it")
        void makerCannotApprove() {
            pendingBonus().setCreatedBy("hr.priya");

            assertThat(refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY)).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            verify(events, never()).publishEvent(any(Object.class));
        }

        @Test
        @DisplayName("a payment cannot be approved twice")
        void notTwice() {
            pendingBonus().setStatus(Status.APPROVED);

            assertThat(refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY)).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            verify(events, never()).publishEvent(any(Object.class));
        }

        @Test
        @DisplayName("months to mark as skipped belong to a raise: choosing some for a payment is refused and nothing changes")
        void monthsAreOnlyForARaise() {
            CompensationRequest r = pendingBonus();

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null,
                    java.util.Set.of(LocalDate.of(2025, 11, 21)), TODAY));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(e.getReason()).contains("Only a raise has months to choose");
            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
            verify(requests, never()).save(any());
            org.mockito.Mockito.verifyNoInteractions(approvalHistory);
            org.mockito.Mockito.verifyNoInteractions(events);
        }

        @Test
        @DisplayName("rejecting needs a reason, ends the request, and queues nothing")
        void reject() {
            pendingBonus();
            assertThat(refusal(() -> service.reject(41L, "hr.priya", "HR", "  ")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

            CompensationRequest out = service.reject(41L, "hr.priya", "HR", "Outside the bonus policy");

            assertThat(out.getStatus()).isEqualTo(Status.REJECTED);
            assertThat(out.getReviewNote()).isEqualTo("Outside the bonus policy");
            assertThat(published(CompensationQueuedEvent.class)).isEmpty();
            assertThat(published(CompensationNotice.class)).containsExactly(new CompensationNotice(CompensationNotice.Type.REJECTED, out));
        }
    }

    @Nested
    @DisplayName("withdrawing a payment")
    class WithdrawingAPayment {

        private CompensationRequest payment(Status status, String source) {
            CompensationRequest r = new CompensationRequest();
            r.setId(41L);
            r.setKind(Kind.BONUS);
            r.setEmployeeId("EMP-P");
            r.setAmount(new BigDecimal("5000"));
            r.setEffectiveFrom(OCT_CYCLE);
            r.setReason("Q2");
            r.setStatus(status);
            r.setSource(source);
            r.setCreatedBy("manager");
            when(requests.lockById(41L)).thenReturn(Optional.of(r));
            return r;
        }

        @Test
        @DisplayName("a payment that is approved but not yet in a payroll run can be withdrawn by whoever asked for it")
        void queuedCanBeWithdrawn() {
            payment(Status.APPROVED, CompensationRequest.SOURCE_MANAGER);

            assertThat(service.cancel(41L, "manager").getStatus()).isEqualTo(Status.CANCELLED);
            verify(audit).log(eq("manager"), eq("COMPENSATION_ADJUSTMENT_CANCELLED"), eq("PAYROLL"), anyString());
        }

        @Test
        @DisplayName("withdrawing a payment HR had already approved tells HR (who withdrew it); withdrawing one HR had not decided yet does not")
        void hrIsToldOfAWithdrawalAfterItsApproval() {
            payment(Status.APPROVED, CompensationRequest.SOURCE_MANAGER);

            service.cancel(41L, "manager");

            assertThat(published(CompensationNotice.class)).hasSize(1);
            CompensationNotice notice = published(CompensationNotice.class).get(0);
            assertThat(notice.type()).isEqualTo(CompensationNotice.Type.WITHDRAWN);
            assertThat(notice.actor()).isEqualTo("manager");
            assertThat(notice.request().getId()).isEqualTo(41L);
            verify(audit).log(eq("manager"), eq("COMPENSATION_ADJUSTMENT_CANCELLED"), eq("PAYROLL"), org.mockito.ArgumentMatchers.contains("after HR had approved it"));
        }

        @Test
        @DisplayName("a request that was still waiting for HR is withdrawn without a notice: HR had not decided it")
        void noNoticeForAWaitingOne() {
            payment(Status.PENDING, CompensationRequest.SOURCE_MANAGER);

            service.cancel(41L, "manager");

            assertThat(published(CompensationNotice.class)).isEmpty();
        }

        @Test
        @DisplayName("the controller tells HR when someone else takes an approved payment's line out of the run")
        void announcingAWithdrawalPublishesTheNotice() {
            CompensationRequest r = payment(Status.APPLIED, CompensationRequest.SOURCE_MANAGER);

            service.announceWithdrawn(r, "manager");

            assertThat(published(CompensationNotice.class))
                    .containsExactly(new CompensationNotice(CompensationNotice.Type.WITHDRAWN, r, "manager"));
        }

        @Test
        @DisplayName("once a run has taken it, the line is removed from the run instead: the message says so")
        void inARunItIsTheLinesToRemove() {
            payment(Status.APPLIED, CompensationRequest.SOURCE_MANAGER);

            ResponseStatusException e = refusal(() -> service.cancel(41L, "manager"));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("remove its line");
        }

        @Test
        @DisplayName("arrears an approved raise produced are not the manager's to withdraw")
        void systemArrearsAreNotWithdrawable() {
            payment(Status.APPROVED, CompensationRequest.SOURCE_INCREMENT);

            assertThat(refusal(() -> service.cancel(41L, "manager")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            verify(requests, never()).save(any());
        }

        @Test
        @DisplayName("an approved raise is already in effect: it cannot be withdrawn")
        void approvedIncrementCannot() {
            CompensationRequest r = payment(Status.APPROVED, CompensationRequest.SOURCE_MANAGER);
            r.setKind(Kind.INCREMENT);

            assertThat(refusal(() -> service.cancel(41L, "manager")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        }
    }

    @Nested
    @DisplayName("the yearly limit of each pay type (financial year, April to March, by pay month)")
    class YearlyLimits {

        // 18-Oct-2026 is in the 2026-27 year: pay months APR 2026 (cycle opened 21-Mar-2026) to MAR 2027 (cycle opened 21-Feb-2027)
        private final LocalDate FY_FROM = LocalDate.of(2026, 3, 21);
        private final LocalDate FY_TO = LocalDate.of(2027, 3, 21);

        private CompensationRequest held(long id, String payType, Status status, LocalDate cycleStart, String amount) {
            Kind kind = row(payType).getKind();
            CompensationRequest r = new CompensationRequest();
            r.setId(id);
            r.setKind(kind);
            r.setPayType(payType);
            r.setEmployeeId("EMP-P");
            r.setEmployeeName("Priya");
            r.setEffectiveFrom(cycleStart);
            r.setStatus(status);
            if (kind == Kind.INCREMENT) {
                r.setOldAnnualCtc(new BigDecimal("720000"));
                r.setNewAnnualCtc(new BigDecimal("800000"));
            } else {
                r.setAmount(new BigDecimal(amount));
            }
            return r;
        }

        private void alreadyHas(String payType, CompensationRequest... some) {
            when(requests.findInWindowByPayType(eq("EMP-P"), eq(payType), any(), eq(FY_FROM), eq(FY_TO))).thenReturn(List.of(some));
        }

        private CompensationRequest raise(String payType, int month, int year, String newCtc) {
            return service.proposeIncrement("manager", "EMP-P", payType, month, year, new BigDecimal(newCtc), "Review", TODAY);
        }

        private CompensationRequest award(String payType, String amount, int month, int year) {
            return service.proposeAdjustment("manager", "EMP-P", payType, month, year, new BigDecimal(amount), "Recognition", null, null, TODAY);
        }

        // ── the financial year ──────────────────────────────────────────────

        @Test
        @DisplayName("the year runs April to March by PAY month: the cycle that opened 21-Mar is APRIL pay, the first of the new year")
        void theFinancialYearIsByPayMonth() {
            assertThat(CompensationRequestService.financialYearOf(LocalDate.of(2026, 2, 21))).as("MAR 2026 pay").isEqualTo("2025-26");
            assertThat(CompensationRequestService.financialYearOf(LocalDate.of(2026, 3, 21))).as("APR 2026 pay").isEqualTo("2026-27");
            assertThat(CompensationRequestService.financialYearOf(LocalDate.of(2026, 9, 21))).as("OCT 2026 pay").isEqualTo("2026-27");
            assertThat(CompensationRequestService.financialYearOf(LocalDate.of(2027, 2, 21))).as("MAR 2027 pay").isEqualTo("2026-27");
            assertThat(CompensationRequestService.financialYearOf(LocalDate.of(2027, 3, 21))).as("APR 2027 pay").isEqualTo("2027-28");
        }

        @Test
        @DisplayName("the starting structure: an annual increment and a festival bonus once a year, a spot award and a quarterly allowance four times")
        void startingLimits() {
            assertThat(structure.get("ANNUAL_INCREMENT").maxPerYear()).isEqualTo(1);
            assertThat(structure.get("PROMOTION_INCREMENT").maxPerYear()).isEqualTo(1);
            assertThat(structure.get("PERFORMANCE_BONUS").maxPerYear()).isEqualTo(1);
            assertThat(structure.get("FESTIVAL_BONUS").maxPerYear()).isEqualTo(1);
            assertThat(structure.get("SPOT_AWARD").maxPerYear()).isEqualTo(4);
            assertThat(structure.get("REFERRAL_BONUS").maxPerYear()).isEqualTo(6);
            assertThat(structure.get("QUARTERLY_PERFORMANCE_ALLOWANCE").maxPerYear()).isEqualTo(4);
            assertThat(structure.get("ARREARS_INCREMENT").limited()).as("what a raise owes is not limited").isFalse();
        }

        // ── one pay type's own count ────────────────────────────────────────

        @Test
        @DisplayName("each pay type counts on its own: an annual increment already in the year does not use up a promotion increment")
        void eachTypeHasItsOwnLimit() {
            alreadyHas("ANNUAL_INCREMENT", held(1, "ANNUAL_INCREMENT", Status.APPROVED, LocalDate.of(2026, 5, 21), null));

            ResponseStatusException e = refusal(() -> raise("ANNUAL_INCREMENT", 11, 2026, "800000"));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("Priya already has 1 of the 1 annual increment (appraisal) the pay structure allows in 2026-27")
                    .contains("JUN 2026 pay, approved")
                    .contains("so the next can be for APR 2027 pay or later");
            assertThat(raise("PROMOTION_INCREMENT", 11, 2026, "900000").getStatus()).as("a promotion is its own pay type").isEqualTo(Status.PENDING);
            verify(requests, org.mockito.Mockito.times(1)).saveAndFlush(any());
        }

        @Test
        @DisplayName("a spot award is allowed four times in a year: the fifth is refused, and the message lists the four with their amounts and states")
        void fifthSpotAwardIsRefused() {
            alreadyHas("SPOT_AWARD",
                    held(1, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 5, 21), "2000"),
                    held(2, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 6, 21), "3000"),
                    held(3, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 9, 21), "10000"),
                    held(4, "SPOT_AWARD", Status.PENDING, LocalDate.of(2026, 12, 21), "4000"));

            ResponseStatusException e = refusal(() -> award("SPOT_AWARD", "5000", 10, 2026));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("Priya already has 4 of the 4 spot award (recognition) the pay structure allows in 2026-27")
                    .contains("OCT 2026 pay, ₹10,000, in the run").contains("JAN 2027 pay, ₹4,000, waiting for HR")
                    .contains("so the next can be for APR 2027 pay or later");
            verify(requests, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("three spot awards in the year leave room for a fourth")
        void fourthSpotAwardIsAllowed() {
            alreadyHas("SPOT_AWARD",
                    held(1, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 5, 21), "2000"),
                    held(2, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 6, 21), "3000"),
                    held(3, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 9, 21), "10000"));

            assertThat(award("SPOT_AWARD", "5000", 10, 2026).getStatus()).isEqualTo(Status.PENDING);
        }

        @Test
        @DisplayName("what counts is the year the request is for: a full year does not stop one for APRIL 2027 pay")
        void nextYearIsAFreshCount() {
            alreadyHas("FESTIVAL_BONUS", held(1, "FESTIVAL_BONUS", Status.APPLIED, LocalDate.of(2026, 9, 21), "20000"));

            // APR 2027 pay is the cycle opening 21-Mar-2027: the first month of 2027-28, whose window holds none of them
            assertThat(award("FESTIVAL_BONUS", "20000", 4, 2027).getStatus()).isEqualTo(Status.PENDING);
            assertThat(refusal(() -> award("FESTIVAL_BONUS", "20000", 11, 2026)).getReason()).contains("1 of the 1 festival bonus (diwali)");
        }

        @Test
        @DisplayName("what is counted is what is waiting, approved or paid: rejected, cancelled and reversed are not")
        void whichStatusesCount() {
            award("SPOT_AWARD", "5000", 10, 2026);

            ArgumentCaptor<java.util.Collection<Status>> statuses = ArgumentCaptor.forClass(java.util.Collection.class);
            verify(requests).findInWindowByPayType(eq("EMP-P"), eq("SPOT_AWARD"), statuses.capture(), eq(FY_FROM), eq(FY_TO));
            assertThat(statuses.getValue()).containsExactlyInAnyOrder(Status.PENDING, Status.APPROVED, Status.APPLIED);
        }

        @Test
        @DisplayName("a limit of 0 means no limit: the count is never even read")
        void zeroMeansNoLimit() {
            row("SPOT_AWARD").setMaxPerYear(0);

            assertThat(award("SPOT_AWARD", "5000", 10, 2026).getStatus()).isEqualTo(Status.PENDING);
            verify(requests, never()).findInWindowByPayType(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("the limit is read from the structure on every request: Admin lowers a spot award to once a year and the second is refused")
        void theLimitIsTheStructures() {
            alreadyHas("SPOT_AWARD", held(1, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 5, 21), "2000"));
            assertThat(award("SPOT_AWARD", "5000", 10, 2026).getStatus()).as("one of four").isEqualTo(Status.PENDING);

            row("SPOT_AWARD").setMaxPerYear(1);

            assertThat(refusal(() -> award("SPOT_AWARD", "5000", 10, 2026)).getReason()).contains("already has 1 of the 1 spot award");
        }

        // ── places that stay held until freed ───────────────────────────────

        @Test
        @DisplayName("an approved payment whose month closed without taking it (missed) still counts, and says how to free the place")
        void aMissedPaymentStillCountsAndSaysHowToFreeThePlace() {
            row("FESTIVAL_BONUS").setMaxPerYear(2);
            runOf(LocalDate.of(2026, 7, 21), com.ofps.model.PayrollRunStatus.PAID);
            alreadyHas("FESTIVAL_BONUS",
                    held(1, "FESTIVAL_BONUS", Status.APPROVED, LocalDate.of(2026, 7, 21), "10000"),
                    held(2, "FESTIVAL_BONUS", Status.APPROVED, LocalDate.of(2026, 10, 21), "5000"));

            assertThat(refusal(() -> award("FESTIVAL_BONUS", "5000", 12, 2026)).getReason())
                    .contains("AUG 2026 pay, ₹10,000, approved but missed, so it still counts: cancel it to free the place")
                    .contains("NOV 2026 pay, ₹5,000, approved, queued");
        }

        @Test
        @DisplayName("a payment still waiting for HR when its month closed can never be approved: it holds the place, and the refusal says so")
        void aWaitingPaymentInAClosedMonthSaysItIsStuck() {
            row("FESTIVAL_BONUS").setMaxPerYear(2);
            runOf(LocalDate.of(2026, 7, 21), com.ofps.model.PayrollRunStatus.PAID);
            alreadyHas("FESTIVAL_BONUS",
                    held(1, "FESTIVAL_BONUS", Status.PENDING, LocalDate.of(2026, 7, 21), "20000"),
                    held(2, "FESTIVAL_BONUS", Status.PENDING, LocalDate.of(2026, 10, 21), "20000"));

            assertThat(refusal(() -> award("FESTIVAL_BONUS", "5000", 12, 2026)).getReason())
                    .contains("AUG 2026 pay, ₹20,000, waiting for HR, but that month is closed so HR can no longer approve it: "
                            + "cancel it to free the place")
                    .as("the one in a month that is still open is just waiting")
                    .contains("NOV 2026 pay, ₹20,000, waiting for HR)").doesNotContain("NOV 2026 pay, ₹20,000, waiting for HR, but");
        }

        @Test
        @DisplayName("a raise still waiting in a closed month is just waiting: HR can still approve one back-dated, and it pays arrears")
        void aWaitingRaiseInAClosedMonthIsNotStuck() {
            runOf(LocalDate.of(2026, 7, 21), com.ofps.model.PayrollRunStatus.PAID);
            row("PROMOTION_INCREMENT").setMaxPerYear(2);
            alreadyHas("PROMOTION_INCREMENT",
                    held(1, "PROMOTION_INCREMENT", Status.PENDING, LocalDate.of(2026, 7, 21), null),
                    held(2, "PROMOTION_INCREMENT", Status.APPROVED, LocalDate.of(2026, 5, 21), null));

            assertThat(refusal(() -> raise("PROMOTION_INCREMENT", 12, 2026, "900000")).getReason())
                    .contains("AUG 2026 pay, waiting for HR")
                    .doesNotContain("closed so HR can no longer approve it");
        }

        @Test
        @DisplayName("the arrears a raise queues are not limited, and the salary of a skipped month is limited to once for each month")
        void arrearsAreNotLimitedLikeTheOthers() {
            assertThat(structure.get("ARREARS_INCREMENT").limited()).isFalse();
            assertThat(structure.get("ARREARS_SKIPPED_SALARY").maxPerYear()).isEqualTo(12);
        }

        // ── deciding ────────────────────────────────────────────────────────

        private CompensationRequest pending(String payType, long id, LocalDate cycle) {
            CompensationRequest r = held(id, payType, Status.PENDING, cycle, "20000");
            r.setReason("Retention");
            r.setCreatedBy("manager");
            when(requests.lockById(id)).thenReturn(Optional.of(r));
            return r;
        }

        @Test
        @DisplayName("HR cannot approve what would be more than the pay type allows in the year, even though it was within the limit when it was made")
        void approvingOneTooManyIsRefused() {
            pending("FESTIVAL_BONUS", 41, LocalDate.of(2026, 9, 21));
            when(requests.findInWindowByPayType(eq("EMP-P"), eq("FESTIVAL_BONUS"), any(), eq(FY_FROM), eq(FY_TO))).thenReturn(List.of(
                    held(7, "FESTIVAL_BONUS", Status.APPLIED, LocalDate.of(2026, 5, 21), "5000")));

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("Approving this would make Priya's second festival bonus (diwali) in 2026-27, and the pay structure allows 1 a year")
                    .contains("Reject it, or ask for one from APR 2027 pay.");
            verify(requests, never()).save(any());
        }

        @Test
        @DisplayName("deciding counts only what is already approved or paid, and not the request itself")
        void decidingCountsOnlyWhatIsIn() {
            CompensationRequest r = pending("SPOT_AWARD", 41, LocalDate.of(2026, 9, 21));
            when(requests.findInWindowByPayType(eq("EMP-P"), eq("SPOT_AWARD"), any(), eq(FY_FROM), eq(FY_TO))).thenReturn(List.of(
                    held(7, "SPOT_AWARD", Status.APPROVED, LocalDate.of(2026, 5, 21), "5000"), r));

            assertThat(service.approve(41L, "hr.priya", "HR", null, TODAY).getStatus()).isEqualTo(Status.APPROVED);

            ArgumentCaptor<java.util.Collection<Status>> statuses = ArgumentCaptor.forClass(java.util.Collection.class);
            verify(requests).findInWindowByPayType(eq("EMP-P"), eq("SPOT_AWARD"), statuses.capture(), eq(FY_FROM), eq(FY_TO));
            assertThat(statuses.getValue()).containsExactlyInAnyOrder(Status.APPROVED, Status.APPLIED);
        }

        @Test
        @DisplayName("the same holds for a raise: a second annual increment cannot be approved")
        void approvingASecondRaiseIsRefused() {
            pending("ANNUAL_INCREMENT", 41, LocalDate.of(2026, 10, 21));
            when(requests.findInWindowByPayType(eq("EMP-P"), eq("ANNUAL_INCREMENT"), any(), eq(FY_FROM), eq(FY_TO))).thenReturn(List.of(
                    held(7, "ANNUAL_INCREMENT", Status.APPROVED, LocalDate.of(2026, 5, 21), null)));

            assertThat(refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY)).getReason())
                    .contains("Approving this would make Priya's second annual increment (appraisal) in 2026-27");
            verify(incrementService, never()).apply(any(), anyString(), any());
        }

        // ── what the screens ask ────────────────────────────────────────────

        @Test
        @DisplayName("HR's card: a waiting request is placed after what is already approved or paid in its year, and not after other waiting ones")
        void positionIfApproved() {
            CompensationRequest waiting = held(41, "SPOT_AWARD", Status.PENDING, LocalDate.of(2026, 12, 21), "10000");
            // the query only returns approved and paid ones, so a second waiting request never moves this one back
            alreadyHas("SPOT_AWARD", held(1, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 9, 21), "10000"));

            assertThat(service.positionIfApproved(waiting)).as("one is in already").isEqualTo(2);

            ArgumentCaptor<java.util.Collection<Status>> statuses = ArgumentCaptor.forClass(java.util.Collection.class);
            verify(requests).findInWindowByPayType(eq("EMP-P"), eq("SPOT_AWARD"), statuses.capture(), eq(FY_FROM), eq(FY_TO));
            assertThat(statuses.getValue()).containsExactlyInAnyOrder(Status.APPROVED, Status.APPLIED);
        }

        @Test
        @DisplayName("the first of the year is the 1st, itself is never counted, and a later year starts again")
        void positionStartsAtOneAndIgnoresItself() {
            CompensationRequest waiting = held(41, "ANNUAL_INCREMENT", Status.PENDING, LocalDate.of(2026, 12, 21), null);
            alreadyHas("ANNUAL_INCREMENT", waiting);
            assertThat(service.positionIfApproved(waiting)).as("alone, even if the window returns it").isEqualTo(1);

            CompensationRequest nextYear = held(42, "ANNUAL_INCREMENT", Status.PENDING, LocalDate.of(2027, 3, 21), null);
            assertThat(service.positionIfApproved(nextYear)).as("APR 2027 pay is a window with none").isEqualTo(1);
        }

        @Test
        @DisplayName("with more already in than the limit (it was lowered), the position says so: that is a request HR cannot approve")
        void positionPastTheLimit() {
            CompensationRequest waiting = held(41, "SPOT_AWARD", Status.PENDING, LocalDate.of(2026, 12, 21), "10000");
            alreadyHas("SPOT_AWARD",
                    held(1, "SPOT_AWARD", Status.APPLIED, LocalDate.of(2026, 5, 21), "5000"),
                    held(2, "SPOT_AWARD", Status.APPROVED, LocalDate.of(2026, 9, 21), "5000"));

            assertThat(service.positionIfApproved(waiting)).isEqualTo(3);
        }

        @Test
        @DisplayName("a request from before pay types existed is counted under the type its kind falls back to")
        void anOldRequestFallsBackToItsKindsType() {
            CompensationRequest old = new CompensationRequest();
            old.setKind(Kind.BONUS);
            assertThat(CompensationStructure.codeOf(old)).isEqualTo("PERFORMANCE_BONUS");
            old.setKind(Kind.ARREARS);
            old.setSource(CompensationRequest.SOURCE_INCREMENT);
            assertThat(CompensationStructure.codeOf(old)).isEqualTo("ARREARS_INCREMENT");
            old.setSource(CompensationRequest.SOURCE_MANAGER);
            assertThat(CompensationStructure.codeOf(old)).isEqualTo("ARREARS_SKIPPED_SALARY");
            old.setKind(Kind.INCREMENT);
            assertThat(CompensationStructure.codeOf(old)).isEqualTo("ANNUAL_INCREMENT");
        }
    }

    @Nested
    @DisplayName("a raise reversed before that was removed")
    class Revoking {

        private CompensationRequest approvedRaise() {
            CompensationRequest r = new CompensationRequest();
            r.setId(41L);
            r.setKind(Kind.INCREMENT);
            r.setEmployeeId("EMP-P");
            r.setEmployeeName("Priya");
            r.setOldAnnualCtc(new BigDecimal("720000"));
            r.setNewAnnualCtc(new BigDecimal("900000"));
            r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
            r.setReason("Annual review");
            r.setStatus(Status.APPROVED);
            r.setCreatedBy("manager");
            r.setReviewedBy("hr.priya");
            when(requests.lockById(41L)).thenReturn(Optional.of(r));
            return r;
        }

        @Test
        @DisplayName("a reversed raise can no longer be cancelled by its maker, and is not a held place in the year")
        void aReversedRaiseIsNotCancellableAndFreesItsPlace() {
            CompensationRequest r = approvedRaise();
            r.setStatus(Status.REVOKED);

            assertThat(CompensationRequestService.isCancellableBy(r, "manager")).isFalse();
        }
    }

    @Nested
    @DisplayName("who can withdraw what (the rule behind Cancel)")
    class WhoCanCancel {

        private CompensationRequest of(Kind kind, Status status, String source, String maker) {
            CompensationRequest r = new CompensationRequest();
            r.setKind(kind);
            r.setStatus(status);
            r.setSource(source);
            r.setCreatedBy(maker);
            return r;
        }

        @Test
        @DisplayName("the maker can withdraw a request that waits for HR, a raise or a payment")
        void pending() {
            assertThat(CompensationRequestService.isCancellableBy(of(Kind.INCREMENT, Status.PENDING, "MANAGER", "manager"), "manager")).isTrue();
            assertThat(CompensationRequestService.isCancellableBy(of(Kind.BONUS, Status.PENDING, "MANAGER", "manager"), "manager")).isTrue();
        }

        @Test
        @DisplayName("and a payment that is approved but not yet in a run, but never a raise that is already in effect")
        void queued() {
            assertThat(CompensationRequestService.isCancellableBy(of(Kind.BONUS, Status.APPROVED, "MANAGER", "manager"), "manager")).isTrue();
            assertThat(CompensationRequestService.isCancellableBy(of(Kind.INCREMENT, Status.APPROVED, "MANAGER", "manager"), "manager")).isFalse();
        }

        @Test
        @DisplayName("not once it is in a run, decided, or closed")
        void notAfterwards() {
            for (Status s : List.of(Status.APPLIED, Status.REJECTED, Status.CANCELLED)) {
                assertThat(CompensationRequestService.isCancellableBy(of(Kind.BONUS, s, "MANAGER", "manager"), "manager")).as(s.name()).isFalse();
            }
        }

        @Test
        @DisplayName("not by anyone else, and not the arrears an approved raise produced")
        void notByOthers() {
            assertThat(CompensationRequestService.isCancellableBy(of(Kind.BONUS, Status.PENDING, "MANAGER", "manager"), "someone.else")).isFalse();
            assertThat(CompensationRequestService.isCancellableBy(of(Kind.BONUS, Status.PENDING, "MANAGER", "manager"), null)).isFalse();
            assertThat(CompensationRequestService.isCancellableBy(of(Kind.ARREARS, Status.APPROVED, "INCREMENT", "hr.priya"), "hr.priya")).isFalse();
        }
    }

    // ═══ reading ═════════════════════════════════════════════════════════════════════════════

    // ═══ two decisions at once ═══════════════════════════════════════════════════════════════

    /**
     * Found on a real stack: two HR approvals of one payment at the same moment both returned 200 and wrote two ledger rows, and an
     * approval against a rejection both returned 200 and left the ledger saying both. The row was locked, but the web request had
     * already read the request (the endpoints do, to check whose pay it is), so the lock handed back that older copy. The service now
     * reads the state again after taking the lock; these tests stand in for the persistence context by having the refresh show what the
     * OTHER decision did.
     */
    @Nested
    @DisplayName("two decisions at once")
    class TwoDecisionsAtOnce {

        private jakarta.persistence.EntityManager em;
        private CompensationRequest r;

        @BeforeEach
        void aWaitingPaymentAsThisRequestReadIt() {
            em = mock(jakarta.persistence.EntityManager.class);
            ReflectionTestUtils.setField(service, "entityManager", em);
            r = new CompensationRequest();
            r.setId(41L);
            r.setKind(Kind.BONUS);
            r.setPayType("SPOT_AWARD");
            r.setEmployeeId("EMP-P");
            r.setEmployeeName("Priya");
            r.setAmount(new BigDecimal("2500"));
            r.setEffectiveFrom(OCT_CYCLE);
            r.setReason("Probe");
            r.setStatus(Status.PENDING);
            r.setCreatedBy("manager");
            when(requests.lockById(41L)).thenReturn(Optional.of(r));
        }

        /** Another decision was made while this one waited for the lock: after the refresh the row says so. */
        private void theOtherDecisionWasFirst(Status now) {
            org.mockito.Mockito.doAnswer(i -> {
                r.setStatus(now);
                r.setReviewedBy("hr.sam");
                return null;
            }).when(em).refresh(r);
        }

        private void nothingWasDone() {
            verify(requests, never()).save(any());
            org.mockito.Mockito.verifyNoInteractions(approvalHistory);
            org.mockito.Mockito.verifyNoInteractions(events);
        }

        /** The lock, then the second read: in that order, once, for one operation. */
        private void lockedThenRefreshed(Runnable operation) {
            org.mockito.Mockito.clearInvocations(requests, em);
            operation.run();
            org.mockito.InOrder order = org.mockito.Mockito.inOrder(requests, em);
            order.verify(requests).lockById(41L);
            order.verify(em).refresh(r);
        }

        @Test
        @DisplayName("every change of a request starts by locking its row and then reading it again, in that order")
        void lockThenRefresh() {
            lockedThenRefreshed(() -> service.approve(41L, "hr.priya", "HR", null, TODAY));

            r.setStatus(Status.PENDING);
            lockedThenRefreshed(() -> service.reject(41L, "hr.priya", "HR", "No"));

            r.setStatus(Status.PENDING);
            lockedThenRefreshed(() -> service.cancel(41L, "manager"));
        }

        @Test
        @DisplayName("an approval that comes second is refused: the request was already approved")
        void secondApprovalIsRefused() {
            theOtherDecisionWasFirst(Status.APPROVED);

            ResponseStatusException e = refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("already been approved");
            nothingWasDone();
        }

        @Test
        @DisplayName("a rejection that comes after an approval is refused, and an approval after a rejection too")
        void approvalAgainstRejection() {
            theOtherDecisionWasFirst(Status.APPROVED);
            assertThat(refusal(() -> service.reject(41L, "hr.priya", "HR", "No")).getReason()).contains("already been approved");

            r.setStatus(Status.PENDING);
            theOtherDecisionWasFirst(Status.REJECTED);
            assertThat(refusal(() -> service.approve(41L, "hr.priya", "HR", null, TODAY)).getReason()).contains("already been rejected");
            nothingWasDone();
        }

        @Test
        @DisplayName("a withdrawal that comes after a run took the payment is refused: its line is the thing to remove now")
        void withdrawalAfterTheRunTookIt() {
            theOtherDecisionWasFirst(Status.APPLIED);

            ResponseStatusException e = refusal(() -> service.cancel(41L, "manager"));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getReason()).contains("remove its line");
            verify(requests, never()).save(any());
        }
    }

    @Nested
    @DisplayName("reading")
    class Reading {

        private CompensationRequest request(long id, String employeeId, String createdBy, LocalDateTime at) {
            CompensationRequest r = new CompensationRequest();
            r.setId(id);
            r.setEmployeeId(employeeId);
            r.setCreatedBy(createdBy);
            r.setCreatedAt(at);
            return r;
        }

        @Test
        @DisplayName("a manager sees requests about their team plus anything they made, once each, newest first")
        void managerView() {
            CompensationRequest aboutTeam = request(1, "EMP-1", "other.manager", LocalDateTime.of(2026, 10, 1, 9, 0));
            CompensationRequest madeByMe = request(2, "EMP-GONE", "manager", LocalDateTime.of(2026, 10, 3, 9, 0));
            CompensationRequest both = request(3, "EMP-1", "manager", LocalDateTime.of(2026, 10, 2, 9, 0));
            when(requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(List.of("EMP-1"))).thenReturn(List.of(both, aboutTeam));
            when(requests.findByCreatedByAndDeletedAtIsNullOrderByCreatedAtDesc("manager")).thenReturn(List.of(madeByMe, both));

            assertThat(service.listForManager("manager", List.of("EMP-1"))).extracting(CompensationRequest::getId)
                    .containsExactly(2L, 3L, 1L);
        }

        @Test
        @DisplayName("a manager with no team still sees what they made")
        void managerWithoutATeam() {
            CompensationRequest mine = request(5, "EMP-9", "manager", LocalDateTime.now());
            when(requests.findByCreatedByAndDeletedAtIsNullOrderByCreatedAtDesc("manager")).thenReturn(List.of(mine));
            assertThat(service.listForManager("manager", List.of())).containsExactly(mine);
            verify(requests, never()).findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(any());
        }

        @Test
        @DisplayName("arrears are looked up once for a whole list, and only for approved increments")
        void arrearsBySource() {
            CompensationRequest approved = request(1, "EMP-1", "manager", LocalDateTime.now());
            approved.setKind(Kind.INCREMENT);
            approved.setStatus(Status.APPROVED);
            CompensationRequest pending = request(2, "EMP-2", "manager", LocalDateTime.now());
            pending.setKind(Kind.INCREMENT);
            pending.setStatus(Status.PENDING);
            CompensationRequest bonus = request(3, "EMP-3", "manager", LocalDateTime.now());
            bonus.setKind(Kind.BONUS);
            bonus.setStatus(Status.APPROVED);
            CompensationRequest arrears = new CompensationRequest();
            arrears.setId(9L);
            arrears.setSourceRequestId(1L);
            when(requests.findBySourceRequestIdInAndDeletedAtIsNull(List.of(1L))).thenReturn(List.of(arrears));

            assertThat(service.arrearsBySource(List.of(approved, pending, bonus))).containsOnlyKeys(1L);
            assertThat(service.arrearsBySource(List.of(pending, bonus))).isEmpty();
            verify(requests, org.mockito.Mockito.times(1)).findBySourceRequestIdInAndDeletedAtIsNull(any());
        }

        @Test
        @DisplayName("the HR queue is one status, or everything")
        void hrQueue() {
            service.queue(Status.PENDING);
            verify(requests).findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(Status.PENDING);
            service.queue(null);
            verify(requests).findByDeletedAtIsNullOrderByCreatedAtDesc();
        }
    }
    // ═══ HR or Admin adds a payment straight into a run ═══════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("the Admin asking for a payment from a payroll run: a request for HR, never paid on the spot")
    class ProposingInTheRun {

        private final java.util.UUID RUN = java.util.UUID.randomUUID();
        private final LocalDate OCT_CYCLE = LocalDate.of(2026, 9, 21);
        private PayrollComputationService computation;

        @BeforeEach
        void theRunIsInReview() {
            computation = mock(PayrollComputationService.class);
            ReflectionTestUtils.setField(service, "computation", computation);
            com.ofps.model.PayrollRun run = new com.ofps.model.PayrollRun();
            run.setId(RUN);
            run.setCycleStart(OCT_CYCLE);
            run.setPeriodLabel("OCT 2026");
            run.setStatus(com.ofps.model.PayrollRunStatus.MANAGER_REVIEW);
            when(computation.runForManualPayment(RUN, "EMP-P")).thenReturn(run);
        }

        private CompensationRequest ask(Kind kind, String payType, String amount) {
            return service.proposeInRun("admin", RUN, "EMP-P", kind, payType, new BigDecimal(amount), "Great quarter", TODAY);
        }

        @Test
        @DisplayName("it waits for HR, for the run's pay month: nothing is applied, approved or queued, and HR is told")
        void itWaitsForHr() {
            CompensationRequest r = ask(Kind.BONUS, "SPOT_AWARD", "5000");

            assertThat(r.getStatus()).isEqualTo(Status.PENDING);
            assertThat(r.getPayType()).isEqualTo("SPOT_AWARD");
            assertThat(r.getEffectiveFrom()).as("the run's pay month").isEqualTo(OCT_CYCLE);
            assertThat(r.getCreatedBy()).isEqualTo("admin");
            assertThat(r.getReviewedBy()).isNull();
            verify(computation, never()).applyAdjustments(any(), any(), any(), any(), any(), any());
            org.mockito.Mockito.verifyNoInteractions(approvalHistory);
            assertThat(published(CompensationQueuedEvent.class)).as("nothing reaches the run before HR approves it").isEmpty();
            assertThat(published(CompensationNotice.class)).singleElement()
                    .satisfies(n -> assertThat(n.type()).isEqualTo(CompensationNotice.Type.NEEDS_DECISION));
        }

        @Test
        @DisplayName("it is checked like any request: the pay type's range holds (it used to be skipped here)")
        void theRangeHolds() {
            // a spot award is ₹1,000 to ₹10,000
            assertThat(refusal(() -> ask(Kind.BONUS, "SPOT_AWARD", "50000")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            verify(requests, never()).saveAndFlush(any(CompensationRequest.class));
        }

        @Test
        @DisplayName("the run's own refusal is passed on: a run not in review, or a person not on it")
        void theRunsRefusalIsPassedOn() {
            when(computation.runForManualPayment(RUN, "EMP-P")).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT,
                    "Adjustments allowed only in MANAGER_REVIEW. Current: APPROVED"));

            assertThat(refusal(() -> ask(Kind.BONUS, "SPOT_AWARD", "5000")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            verify(requests, never()).saveAndFlush(any(CompensationRequest.class));
        }

        @Test
        @DisplayName("only a payment is asked for this way, not a raise")
        void onlyAPayment() {
            assertThat(refusal(() -> ask(Kind.INCREMENT, null, "5000")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
    }

}
