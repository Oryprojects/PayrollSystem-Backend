package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.dto.ApiResponse;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.repository.EmployeeRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.CompensationRequestService;
import com.ofps.service.CompensationStructure;
import com.ofps.service.PayStructureFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HR's queue. The service owns "the maker never decides"; the controller owns "nobody decides a request about their own pay" and
 * passes the reviewer's name and role through so the ledger names who decided and in what capacity.
 */
class HrCompensationRequestControllerTest {

    private HrCompensationRequestController ctrl;
    private CompensationRequestService service;
    private AuthorizationService authz;
    private EmployeeRepository employeeRepository;
    private com.ofps.repository.CompensationRequestRepository requests;
    private com.ofps.repository.PayrollRunRepository runRepository;
    private com.ofps.service.PayableCycles payable;
    private com.ofps.service.IncrementArrearsService arrears;
    private List<com.ofps.model.CompensationPayType> payTypeRows;

    private final Authentication hr = new UsernamePasswordAuthenticationToken("hr.priya", "pw", List.of());

    @BeforeEach
    void setUp() {
        service = mock(CompensationRequestService.class);
        authz = mock(AuthorizationService.class);
        employeeRepository = mock(EmployeeRepository.class);
        ctrl = new HrCompensationRequestController();
        ReflectionTestUtils.setField(ctrl, "service", service);
        ReflectionTestUtils.setField(ctrl, "authz", authz);
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employeeRepository);
        requests = mock(com.ofps.repository.CompensationRequestRepository.class);
        ReflectionTestUtils.setField(ctrl, "requests", requests);
        runRepository = mock(com.ofps.repository.PayrollRunRepository.class);
        payable = new com.ofps.service.PayableCycles();
        ReflectionTestUtils.setField(payable, "runRepository", runRepository);
        ReflectionTestUtils.setField(payable, "payPeriodCalculator", new com.ofps.service.PayPeriodCalculator());
        ReflectionTestUtils.setField(ctrl, "payableCycles", payable);
        arrears = mock(com.ofps.service.IncrementArrearsService.class);
        var nothingOwed = new com.ofps.service.IncrementArrearsService.Plan(List.of(), com.ofps.common.Money.zero(), LocalDate.of(2026, 9, 21));
        when(arrears.plan(anyString(), any(), any(), any(), any())).thenReturn(nothingOwed);
        when(arrears.plan(anyString(), any(), any(), any(), any(), any())).thenReturn(nothingOwed);
        ReflectionTestUtils.setField(ctrl, "arrearsService", arrears);
        payTypeRows = PayStructureFixture.seed();
        ReflectionTestUtils.setField(ctrl, "structure", PayStructureFixture.structure(PayStructureFixture.repository(payTypeRows),
                mock(com.ofps.repository.CompanySettingsRepository.class), mock(com.ofps.service.AuditLogService.class), null));
        when(authz.primaryRole(hr)).thenReturn("HR");
    }

    private CompensationRequest increment(long id, Status status) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(Kind.INCREMENT);
        r.setEmployeeId("EMP-P");
        r.setEmployeeName("Priya");
        r.setOldAnnualCtc(new BigDecimal("720000"));
        r.setNewAnnualCtc(new BigDecimal("900000"));
        r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        r.setReason("Annual review");
        r.setStatus(status);
        r.setCreatedBy("manager");
        when(service.get(id)).thenReturn(r);
        return r;
    }

    /** The stubbing of an approval by HR, whichever months were chosen. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private org.mockito.stubbing.OngoingStubbing<CompensationRequest> approveCall(long id, String note) {
        return when(service.approve(eq(id), eq("hr.priya"), eq("HR"), note == null ? isNull() : eq(note), any(java.util.Set.class), any(LocalDate.class)));
    }

    private void employeeNowOn(String ctc) {
        Employee e = new Employee();
        e.setEmployeeId("EMP-P");
        e.setAnnualCtc(new BigDecimal(ctc));
        when(employeeRepository.findByEmployeeId("EMP-P")).thenReturn(Optional.of(e));
    }

    @Test
    @DisplayName("approving passes the reviewer's name and role through, so the ledger can name who decided and as what")
    void approve() {
        CompensationRequest r = increment(41, Status.PENDING);
        r.setStatus(Status.APPROVED);
        approveCall(41L, "Matches the appraisal").thenReturn(r);
        HrCompensationRequestController.ReviewRequest req = new HrCompensationRequestController.ReviewRequest();
        req.note = "Matches the appraisal";

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.approve(41L, req, hr);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().getData()).containsEntry("status", Status.APPROVED);
        verify(service).approve(eq(41L), eq("hr.priya"), eq("HR"), eq("Matches the appraisal"), eq(java.util.Set.of()), any(LocalDate.class));
    }

    private CompensationRequest arrearsFor(long id, String amount, Status status) {
        CompensationRequest a = new CompensationRequest();
        a.setId(id);
        a.setKind(Kind.ARREARS);
        a.setAmount(new BigDecimal(amount));
        a.setEffectiveFrom(LocalDate.of(2026, 9, 21));
        a.setStatus(status);
        return a;
    }

    @Test
    @DisplayName("approving a back-dated raise tells the approver how much arrears it queued and for which pay month (found on a real stack: it only said 'Approved.')")
    void approvingARaiseSaysWhatArrearsItQueued() {
        CompensationRequest r = increment(41, Status.PENDING);
        r.setStatus(Status.APPROVED);
        approveCall(41L, null).thenReturn(r);
        when(service.arrearsBySource(List.of(r))).thenReturn(Map.of(41L, List.of(arrearsFor(55, "19355", Status.APPROVED))));

        assertThat(ctrl.approve(41L, null, hr).getBody().getMessage())
                .isEqualTo("Approved. Arrears of ₹19,355 will be paid with OCT 2026 pay.");
    }

    @Test
    @DisplayName("the message reads the same whether or not the pay month's run has already taken the arrears (the request may still hold the "
            + "rows as they were before it did, so it must not claim either)")
    void theMessageDoesNotDependOnWhetherTheRunHasTakenThem() {
        CompensationRequest r = increment(41, Status.PENDING);
        r.setStatus(Status.APPROVED);
        approveCall(41L, null).thenReturn(r);

        when(service.arrearsBySource(List.of(r))).thenReturn(Map.of(41L, List.of(arrearsFor(55, "19355", Status.APPROVED))));
        String waiting = ctrl.approve(41L, null, hr).getBody().getMessage();
        when(service.arrearsBySource(List.of(r))).thenReturn(Map.of(41L, List.of(arrearsFor(55, "19355", Status.APPLIED))));
        String inTheRun = ctrl.approve(41L, null, hr).getBody().getMessage();

        assertThat(inTheRun).isEqualTo(waiting).doesNotContain("queued").doesNotContain("in the");
    }

    @Test
    @DisplayName("arrears split over more than one entry are added up")
    void arrearsAreAddedUp() {
        assertThat(HrCompensationRequestController.approvedMessage(
                List.of(arrearsFor(55, "9355", Status.APPROVED), arrearsFor(56, "10000", Status.APPROVED))))
                .isEqualTo("Approved. Arrears of ₹19,355 will be paid with OCT 2026 pay.");
    }

    @Test
    @DisplayName("an approval that queued nothing just says Approved.")
    void approvingWithNoArrears() {
        CompensationRequest r = increment(41, Status.PENDING);
        r.setStatus(Status.APPROVED);
        approveCall(41L, null).thenReturn(r);

        assertThat(ctrl.approve(41L, null, hr).getBody().getMessage()).isEqualTo("Approved.");
        assertThat(HrCompensationRequestController.approvedMessage(null)).isEqualTo("Approved.");
        assertThat(HrCompensationRequestController.approvedMessage(List.of())).isEqualTo("Approved.");
    }

    @Test
    @DisplayName("approving needs no note; a request without a body is fine")
    void approveWithoutABody() {
        CompensationRequest r = increment(41, Status.PENDING);
        approveCall(41L, null).thenReturn(r);

        assertThat(ctrl.approve(41L, null, hr).getStatusCode().is2xxSuccessful()).isTrue();
    }

    @Test
    @DisplayName("rejecting forwards the reason, which the service insists on")
    void reject() {
        CompensationRequest r = increment(41, Status.PENDING);
        r.setStatus(Status.REJECTED);
        when(service.reject(41L, "hr.priya", "HR", "Not in budget")).thenReturn(r);
        HrCompensationRequestController.ReviewRequest req = new HrCompensationRequestController.ReviewRequest();
        req.reason = "Not in budget";

        assertThat(ctrl.reject(41L, req, hr).getBody().getData()).containsEntry("status", Status.REJECTED);
        verify(service).reject(41L, "hr.priya", "HR", "Not in budget");
    }

    @Test
    @DisplayName("nobody decides a request about their own pay, approve or reject, whatever their role")
    void cannotDecideARequestAboutYourself() {
        increment(41, Status.PENDING);
        when(authz.isSelf(hr, "EMP-P")).thenReturn(true);

        ResponseEntity<ApiResponse<Map<String, Object>>> approved = ctrl.approve(41L, null, hr);
        ResponseEntity<ApiResponse<Map<String, Object>>> rejected = ctrl.reject(41L, new HrCompensationRequestController.ReviewRequest(), hr);

        assertThat(approved.getStatusCode().value()).isEqualTo(403);
        assertThat(rejected.getStatusCode().value()).isEqualTo(403);
        assertThat(approved.getBody().getMessage()).contains("your own pay");
        verify(service, never()).approve(any(), anyString(), anyString(), any(), any(), any());
        verify(service, never()).reject(any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("the queue flags an open increment whose employee's CTC has moved since it was proposed")
    void queueFlagsAStaleProposal() {
        CompensationRequest pending = increment(41, Status.PENDING);
        when(service.queue(Status.PENDING)).thenReturn(List.of(pending));

        employeeNowOn("720000");
        Map<String, Object> fresh = ctrl.queue("pending", null).getBody().getData().get(0);
        assertThat(fresh).containsEntry("stale", false);
        assertThat((BigDecimal) fresh.get("currentAnnualCtc")).isEqualByComparingTo("720000");

        employeeNowOn("780000");
        Map<String, Object> stale = ctrl.queue("pending", null).getBody().getData().get(0);
        assertThat(stale).containsEntry("stale", true);
        assertThat((BigDecimal) stale.get("currentAnnualCtc")).isEqualByComparingTo("780000");
    }

    @Test
    @DisplayName("an approved back-dated raise shows the arrears it queued, with the pay month they will be paid in")
    void approvedRaiseShowsItsArrears() {
        CompensationRequest done = increment(40, Status.APPROVED);
        CompensationRequest arrears = new CompensationRequest();
        arrears.setId(55L);
        arrears.setKind(Kind.ARREARS);
        arrears.setAmount(new BigDecimal("29032"));
        arrears.setEffectiveFrom(LocalDate.of(2026, 9, 21));
        arrears.setStatus(Status.APPROVED);
        when(service.queue(null)).thenReturn(List.of(done));
        when(service.arrearsBySource(List.of(done))).thenReturn(Map.of(40L, List.of(arrears)));

        Map<String, Object> view = ctrl.queue(null, null).getBody().getData().get(0);

        List<?> shown = (List<?>) view.get("arrears");
        assertThat(shown).hasSize(1);
        Map<?, ?> a = (Map<?, ?>) shown.get(0);
        assertThat(a.get("payMonth")).isEqualTo("OCT 2026");
        assertThat((BigDecimal) a.get("amount")).isEqualByComparingTo("29032");
        assertThat(a.get("status")).isEqualTo(Status.APPROVED);
    }

    @Test
    @DisplayName("a decided request carries no stale flag: there is nothing left to judge")
    void decidedRequestsHaveNoContext() {
        CompensationRequest done = increment(40, Status.APPROVED);
        when(service.queue(null)).thenReturn(List.of(done));

        assertThat(ctrl.queue(null, null).getBody().getData().get(0)).doesNotContainKeys("stale", "currentAnnualCtc");
    }

    @Test
    @DisplayName("the queue filters by kind, and an unknown status or kind is a 400")
    void queueFilters() {
        CompensationRequest pending = increment(41, Status.PENDING);
        when(service.queue(null)).thenReturn(List.of(pending));

        assertThat(ctrl.queue(null, "increment").getBody().getData()).hasSize(1);
        assertThat(ctrl.queue(null, "bonus").getBody().getData()).isEmpty();
        assertThatThrownBy(() -> ctrl.queue("nonsense", null)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> ctrl.queue(null, "nonsense")).isInstanceOf(ResponseStatusException.class);
    }

    // ── payments in the queue ─────────────────────────────────────────────────

    private CompensationRequest payment(long id, Status status, String amount, LocalDate cycle) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(Kind.BONUS);
        r.setEmployeeId("EMP-P");
        r.setEmployeeName("Priya");
        r.setAmount(new BigDecimal(amount));
        r.setEffectiveFrom(cycle);
        r.setReason("Retention");
        r.setStatus(status);
        r.setCreatedBy("manager");
        return r;
    }

    @Test
    @DisplayName("a payment waiting for HR shows what the person has coming that month in all, and no approval amount: nothing is approved by one")
    void pendingPaymentShowsTheMonthsTotal() {
        CompensationRequest pending = payment(70, Status.PENDING, "20000", LocalDate.of(2026, 9, 21));
        CompensationRequest earlier = payment(69, Status.APPROVED, "10000", LocalDate.of(2026, 9, 21));
        when(service.queue(Status.PENDING)).thenReturn(List.of(pending));
        when(requests.committedAdjustmentsFor("EMP-P", LocalDate.of(2026, 9, 21))).thenReturn(List.of(earlier, pending));

        Map<String, Object> row = ctrl.queue("PENDING", null).getBody().getData().get(0);

        assertThat((BigDecimal) row.get("monthTotal")).isEqualByComparingTo("30000");
        assertThat(row).doesNotContainKeys("threshold", "autoApproved").doesNotContainKey("currentAnnualCtc");
    }

    @Test
    @DisplayName("an approved payment whose month was signed off without it is flagged for HR to deal with")
    void approvedPaymentThatMissedItsMonth() {
        PayrollRun signedOff = new PayrollRun();
        signedOff.setCycleStart(LocalDate.of(2026, 8, 21));
        signedOff.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        when(runRepository.findAll()).thenReturn(List.of(signedOff));
        when(service.queue(Status.APPROVED)).thenReturn(List.of(payment(71, Status.APPROVED, "5000", LocalDate.of(2026, 8, 21))));

        Map<String, Object> row = ctrl.queue("APPROVED", null).getBody().getData().get(0);

        assertThat(row).containsEntry("missed", true).containsEntry("runStatus", "PAID");
    }

    /** A pay month that is still open whenever the test runs: the 21st of next month (a fixed 2026 date went stale on 20 Nov 2026). */
    private static LocalDate openMonthStart() {
        return LocalDate.now().plusMonths(1).withDayOfMonth(21);
    }

    @Test
    @DisplayName("a payment still waiting when its month was signed off is flagged, because approving it will be refused")
    void waitingPaymentWhoseMonthClosed() {
        PayrollRun signedOff = new PayrollRun();
        signedOff.setCycleStart(LocalDate.of(2026, 8, 21));
        signedOff.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        when(runRepository.findAll()).thenReturn(List.of(signedOff));
        when(service.queue(Status.PENDING)).thenReturn(List.of(
                payment(72, Status.PENDING, "50000", LocalDate.of(2026, 8, 21)),
                payment(73, Status.PENDING, "50000", openMonthStart())));

        List<Map<String, Object>> rows = ctrl.queue("PENDING", null).getBody().getData();

        assertThat(rows.get(0)).containsEntry("missed", true).doesNotContainKey("runStatus");
        assertThat(rows.get(1)).as("its month is still open").containsEntry("missed", false);
    }

    @Test
    @DisplayName("the HR sidebar badge is the number of requests waiting for a decision")
    void pendingCount() {
        when(service.pendingCount()).thenReturn(3L);

        assertThat(ctrl.pendingCount().getBody().getData()).containsEntry("count", 3L);
    }

    // ── what approving a back-dated raise would cost ──────────────────────────

    @Test
    @DisplayName("a pending raise that starts in a month already paid shows the arrears approving it would queue, month by month")
    void pendingRaiseShowsItsArrears() {
        CompensationRequest r = increment(80, Status.PENDING);
        r.setEffectiveFrom(LocalDate.of(2026, 7, 21));
        when(service.queue(Status.PENDING)).thenReturn(List.of(r));
        employeeNowOn("720000");
        when(arrears.plan("EMP-P", new BigDecimal("720000"), new BigDecimal("900000"), LocalDate.of(2026, 7, 21), LocalDate.now()))
                .thenReturn(new com.ofps.service.IncrementArrearsService.Plan(List.of(
                        new com.ofps.service.IncrementArrearsService.CycleArrears(LocalDate.of(2026, 7, 21), "AUG 2026",
                                new BigDecimal("60000"), new BigDecimal("15000"), null),
                        new com.ofps.service.IncrementArrearsService.CycleArrears(LocalDate.of(2026, 8, 21), "SEP 2026",
                                new BigDecimal("56129"), new BigDecimal("14032"), null, new BigDecimal("640000"))),
                        new BigDecimal("29032"), LocalDate.of(2026, 9, 21)));

        Map<String, Object> row = ctrl.queue("PENDING", null).getBody().getData().get(0);

        @SuppressWarnings("unchecked")
        Map<String, Object> preview = (Map<String, Object>) row.get("arrearsPreview");
        assertThat((BigDecimal) preview.get("total")).isEqualByComparingTo("29032");
        assertThat(preview.get("payMonth")).isEqualTo("OCT 2026");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cycles = (List<Map<String, Object>>) preview.get("cycles");
        assertThat(cycles).extracting(c -> c.get("payMonth")).containsExactly("AUG 2026", "SEP 2026");
        assertThat((BigDecimal) cycles.get(1).get("arrears")).isEqualByComparingTo("14032");
        assertThat(cycles.get(0).get("paidAt")).as("paid at the CTC the raise starts from: nothing to add").isNull();
        assertThat((BigDecimal) cycles.get(1).get("paidAt")).as("a month an earlier raise made up part of says what it was paid at")
                .isEqualByComparingTo("640000");
    }

    @Test
    @DisplayName("a raise back to months OFPS has no payroll for names them, even when there are no arrears at all")
    void previewNamesMonthsWithNoPayroll() {
        CompensationRequest r = increment(83, Status.PENDING);
        r.setEffectiveFrom(LocalDate.of(2025, 10, 21));
        when(service.queue(Status.PENDING)).thenReturn(List.of(r));
        employeeNowOn("720000");
        when(arrears.plan("EMP-P", new BigDecimal("720000"), new BigDecimal("900000"), LocalDate.of(2025, 10, 21), LocalDate.now()))
                .thenReturn(new com.ofps.service.IncrementArrearsService.Plan(List.of(), Money.zero(), LocalDate.of(2026, 9, 21),
                        List.of("NOV 2025", "DEC 2025")));

        Map<String, Object> row = ctrl.queue("PENDING", null).getBody().getData().get(0);

        @SuppressWarnings("unchecked")
        Map<String, Object> preview = (Map<String, Object>) row.get("arrearsPreview");
        assertThat(preview.get("noRecordMonths")).isEqualTo(List.of("NOV 2025", "DEC 2025"));
        assertThat((BigDecimal) preview.get("total")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("approving says which months nothing was queued for, with or without arrears for the others")
    void approvalMessageNamesMonthsWithNoPayroll() {
        CompensationRequest r = increment(41, Status.PENDING);
        approveCall(41L, null).thenReturn(r);
        when(arrears.plan("EMP-P", new BigDecimal("720000"), new BigDecimal("900000"), LocalDate.of(2026, 10, 21), LocalDate.now(), java.util.Set.of()))
                .thenReturn(new com.ofps.service.IncrementArrearsService.Plan(List.of(), Money.zero(), LocalDate.of(2026, 9, 21),
                        List.of("NOV 2025", "DEC 2025")));

        assertThat(ctrl.approve(41L, null, hr).getBody().getMessage())
                .isEqualTo("Approved. Nothing was queued for NOV 2025 and DEC 2025: there is no payroll record for them.");
    }

    @Test
    @DisplayName("the approval message: arrears and the months left out, one month or several")
    void approvedMessageWithMonthsLeftOut() {
        List<CompensationRequest> some = List.of(arrearsFor(55, "83692", Status.APPROVED));

        assertThat(HrCompensationRequestController.approvedMessage(some, List.of("NOV 2025", "DEC 2025")))
                .isEqualTo("Approved. Arrears of ₹83,692 will be paid with OCT 2026 pay. "
                        + "Nothing was queued for NOV 2025 and DEC 2025: there is no payroll record for them.");
        assertThat(HrCompensationRequestController.approvedMessage(some, List.of("AUG 2026")))
                .endsWith("Nothing was queued for AUG 2026: there is no payroll record for it.");
        assertThat(HrCompensationRequestController.approvedMessage(null, List.of("A 1", "B 2", "C 3")))
                .isEqualTo("Approved. Nothing was queued for A 1, B 2 and C 3: there is no payroll record for them.");
        assertThat(HrCompensationRequestController.approvedMessage(some, List.of()))
                .isEqualTo(HrCompensationRequestController.approvedMessage(some));
    }

    @Test
    @DisplayName("a request waiting for a decision says which one of the year it would be under its pay type's limit, so the reviewer does not count")
    void pendingRequestSaysWhereItStandsInTheYear() {
        CompensationRequest r = increment(84, Status.PENDING);
        r.setPayType("PROMOTION_INCREMENT");
        payTypeRows.stream().filter(t -> t.getCode().equals("PROMOTION_INCREMENT")).findFirst().orElseThrow().setMaxPerYear(2);
        when(service.queue(Status.PENDING)).thenReturn(List.of(r));
        employeeNowOn("720000");
        when(service.positionIfApproved(r)).thenReturn(2);

        Map<String, Object> row = ctrl.queue("PENDING", null).getBody().getData().get(0);

        assertThat(row).containsEntry("financialYear", "2026-27").containsEntry("yearlyLimit", 2).containsEntry("yearlyPosition", 2);
    }

    @Test
    @DisplayName("with no yearly limit for the pay type, or once it is decided, nothing about the year is added")
    void noYearlyContextWithoutALimitOrOnceDecided() {
        CompensationRequest waiting = increment(85, Status.PENDING);
        payTypeRows.stream().filter(t -> t.getCode().equals("ANNUAL_INCREMENT")).findFirst().orElseThrow().setMaxPerYear(0);
        when(service.queue(Status.PENDING)).thenReturn(List.of(waiting));
        employeeNowOn("720000");
        assertThat(ctrl.queue("PENDING", null).getBody().getData().get(0)).doesNotContainKeys("yearlyLimit", "yearlyPosition", "financialYear");

        payTypeRows.stream().filter(t -> t.getCode().equals("ANNUAL_INCREMENT")).findFirst().orElseThrow().setMaxPerYear(2);
        CompensationRequest decided = increment(86, Status.APPROVED);
        when(service.queue(Status.APPROVED)).thenReturn(List.of(decided));
        assertThat(ctrl.queue("APPROVED", null).getBody().getData().get(0)).doesNotContainKeys("yearlyLimit", "yearlyPosition");
    }

    @Test
    @DisplayName("every request names its pay type with the range and the limit the structure gives it")
    void everyRequestCarriesItsPayType() {
        CompensationRequest spot = payment(90, Status.PENDING, "5000", LocalDate.of(2026, 9, 21));
        spot.setPayType("SPOT_AWARD");
        CompensationRequest old = payment(91, Status.APPROVED, "5000", LocalDate.of(2026, 9, 21));     // from before pay types: its kind's
        when(service.queue(null)).thenReturn(List.of(spot, old));

        List<Map<String, Object>> rows = ctrl.queue(null, null).getBody().getData();

        assertThat(rows.get(0)).containsEntry("payType", "SPOT_AWARD").containsEntry("payTypeLabel", "Spot award (recognition)")
                .containsEntry("payTypeRange", "₹1,000 to ₹10,000").containsEntry("payTypeLimit", "4 a year");
        assertThat(rows.get(1)).containsEntry("payType", "PERFORMANCE_BONUS").containsEntry("payTypeLabel", "Annual performance bonus (variable pay)")
                .containsEntry("payTypeRange", "5% to 20% of annual CTC").containsEntry("payTypeLimit", "once a year");
    }

    @Test
    @DisplayName("the salary of a skipped month says which month it is for, so HR does not have to read the reason to find out")
    void aSkippedSalaryNamesItsMonth() {
        CompensationRequest r = payment(92, Status.PENDING, "30000", LocalDate.of(2026, 9, 21));
        r.setKind(Kind.ARREARS);
        r.setPayType("ARREARS_SKIPPED_SALARY");
        r.setRelatesFrom(LocalDate.of(2026, 7, 21));
        r.setRelatesTo(LocalDate.of(2026, 7, 21));
        when(service.queue(Status.PENDING)).thenReturn(List.of(r));

        Map<String, Object> row = ctrl.queue("PENDING", null).getBody().getData().get(0);

        assertThat(row).containsEntry("payType", "ARREARS_SKIPPED_SALARY").containsEntry("relatesFrom", "AUG 2026").containsEntry("relatesTo", "AUG 2026");
    }

    // ── skipped months and the financial years of arrears, in the approval dialog ──────────────────────

    @Test
    @DisplayName("the preview offers the months with no payroll as choices, each worth a whole month at the new pay, and splits what is owed by financial year")
    void previewOffersSkippedMonthsAndSplitsByYear() {
        CompensationRequest r = increment(87, Status.PENDING);
        r.setEffectiveFrom(LocalDate.of(2026, 1, 21));            // FEB 2026 pay, in 2025-26
        when(service.queue(Status.PENDING)).thenReturn(List.of(r));
        employeeNowOn("720000");
        var plan = new com.ofps.service.IncrementArrearsService.Plan(List.of(
                new com.ofps.service.IncrementArrearsService.CycleArrears(LocalDate.of(2026, 2, 21), "MAR 2026",
                        new BigDecimal("60000"), new BigDecimal("15000"), null),
                new com.ofps.service.IncrementArrearsService.CycleArrears(LocalDate.of(2026, 3, 21), "APR 2026",
                        new BigDecimal("60000"), new BigDecimal("15000"), null)),
                new BigDecimal("30000"), LocalDate.of(2026, 9, 21), List.of("FEB 2026"), List.of(LocalDate.of(2026, 1, 21)));
        when(arrears.plan("EMP-P", new BigDecimal("720000"), new BigDecimal("900000"), LocalDate.of(2026, 1, 21), LocalDate.now()))
                .thenReturn(plan);
        // what a whole month is worth in FEB 2026 is the arrears service's to say (priced the old way, before the CTC rule)
        when(arrears.wholeMonthAmount(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(new BigDecimal("900000")),
                org.mockito.ArgumentMatchers.eq(LocalDate.of(2026, 1, 21)))).thenReturn(new BigDecimal("75000"));

        @SuppressWarnings("unchecked")
        Map<String, Object> preview = (Map<String, Object>) ctrl.queue("PENDING", null).getBody().getData().get(0).get("arrearsPreview");

        assertThat((BigDecimal) preview.get("wholeMonthAmount")).as("the first skipped month's whole month").isEqualByComparingTo("75000");
        assertThat(preview.get("payFinancialYear")).isEqualTo("2026-27");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> choices = (List<Map<String, Object>>) preview.get("noRecordCycles");
        assertThat(choices).hasSize(1);
        assertThat(choices.get(0)).containsEntry("cycleStart", LocalDate.of(2026, 1, 21)).containsEntry("payMonth", "FEB 2026")
                .containsEntry("financialYear", "2025-26");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byYear = (List<Map<String, Object>>) preview.get("byFinancialYear");
        assertThat(byYear).extracting(m -> m.get("financialYear")).containsExactly("2025-26", "2026-27");
        assertThat(byYear.get(0)).containsEntry("earlierYear", true);
        assertThat((BigDecimal) byYear.get(0).get("amount")).isEqualByComparingTo("15000");
        assertThat(byYear.get(1)).containsEntry("earlierYear", false);
        assertThat((BigDecimal) preview.get("earlierYearAmount")).isEqualByComparingTo("15000");
    }

    @Test
    @DisplayName("the months HR ticked are passed to the approval, and the message says a whole month was included for each")
    void approvingWithSkippedMonths() {
        CompensationRequest r = increment(41, Status.PENDING);
        java.util.Set<LocalDate> months = new java.util.TreeSet<>(List.of(LocalDate.of(2025, 11, 21), LocalDate.of(2025, 12, 21)));
        when(service.approve(eq(41L), eq("hr.priya"), eq("HR"), isNull(), eq(months), any(LocalDate.class))).thenAnswer(i -> {
            r.setStatus(Status.APPROVED);          // still open when the controller reads the plan, approved once the service has run
            return r;
        });
        when(service.arrearsBySource(List.of(r))).thenReturn(Map.of(41L, List.of(arrearsFor(55, "150000", Status.APPROVED))));
        HrCompensationRequestController.ReviewRequest req = new HrCompensationRequestController.ReviewRequest();
        req.fullMonths = List.of("2025-12-21", " 2025-11-21 ");

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.approve(41L, req, hr);

        assertThat(resp.getBody().getMessage()).isEqualTo("Approved. Arrears of ₹1,50,000 will be paid with OCT 2026 pay. "
                + "A whole month at the new pay was included for DEC 2025 and JAN 2026, whose salary was skipped.");   // the cycles opening 21-Nov and 21-Dec
        verify(arrears).plan(eq("EMP-P"), any(), any(), any(), any(), eq(months));
    }

    @Test
    @DisplayName("a month that is not a date is a 400 before anything is decided, not quietly dropped")
    void aBadMonthIsRefused() {
        increment(41, Status.PENDING);
        HrCompensationRequestController.ReviewRequest req = new HrCompensationRequestController.ReviewRequest();
        req.fullMonths = List.of("November");

        assertThatThrownBy(() -> ctrl.approve(41L, req, hr)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("is not a month");
        verify(service, never()).approve(any(), anyString(), anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("the approval message with chosen months: with arrears for the others, or alone")
    void approvedMessageWithSkippedMonths() {
        List<CompensationRequest> some = List.of(arrearsFor(55, "83692", Status.APPROVED));

        assertThat(HrCompensationRequestController.approvedMessage(some, List.of(), List.of("NOV 2025")))
                .isEqualTo("Approved. Arrears of ₹83,692 will be paid with OCT 2026 pay. A whole month at the new pay was included for NOV 2025, whose salary was skipped.");
        assertThat(HrCompensationRequestController.approvedMessage(null, List.of("DEC 2025"), List.of("NOV 2025")))
                .isEqualTo("Approved. A whole month at the new pay was included for NOV 2025, whose salary was skipped. "
                        + "Nothing was queued for DEC 2025: there is no payroll record for it.");
        assertThat(HrCompensationRequestController.approvedMessage(some, List.of(), List.of()))
                .isEqualTo(HrCompensationRequestController.approvedMessage(some));
    }

    @Test
    @DisplayName("a raise that starts in an open month has no arrears to show")
    void noArrearsNoPreview() {
        CompensationRequest r = increment(81, Status.PENDING);
        when(service.queue(Status.PENDING)).thenReturn(List.of(r));
        employeeNowOn("720000");

        Map<String, Object> row = ctrl.queue("PENDING", null).getBody().getData().get(0);

        assertThat(row).doesNotContainKey("arrearsPreview");
    }

    @Test
    @DisplayName("only a request still waiting for a decision gets a preview")
    void decidedRequestsGetNone() {
        CompensationRequest r = increment(82, Status.APPROVED);
        when(service.queue(Status.APPROVED)).thenReturn(List.of(r));

        Map<String, Object> row = ctrl.queue("APPROVED", null).getBody().getData().get(0);

        assertThat(row).doesNotContainKey("arrearsPreview");
        org.mockito.Mockito.verifyNoInteractions(arrears);
    }

    @Test
    @DisplayName("the view of a raise reversed before that was removed still names who reversed it, when and why")
    void theViewCarriesTheReversal() {
        CompensationRequest r = increment(41, Status.REVOKED);
        r.setRevokedBy("hr.sam");
        r.setRevokedAt(java.time.LocalDateTime.of(2026, 10, 20, 10, 0));
        r.setRevokeReason("Wrong person");

        Map<String, Object> view = CompensationRequestView.of(r);

        assertThat(view).containsEntry("revokedBy", "hr.sam").containsEntry("revokeReason", "Wrong person")
                .containsEntry("status", Status.REVOKED);
        assertThat(view.get("revokedAt")).isEqualTo(java.time.LocalDateTime.of(2026, 10, 20, 10, 0));
    }
}
