package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollRecord;
import com.ofps.repository.PayrollAdjustmentRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.PayrollComputationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA CRITICAL bug found 2026-08-21 during Manager Approvals testing: addAdjustment and
 * removeAdjustment had ONLY the class-level role check (MANAGER/HR/ADMIN) — unlike the
 * sibling approve/reject endpoints (WizardApprovalController), which correctly gate on
 * AuthorizationService.canManageDepartment, NOTHING here checked whether the target
 * employee actually reported to the calling manager. Any authenticated MANAGER could add
 * a BONUS/INCENTIVE/ARREARS adjustment for — or delete any adjustment belonging to — any
 * employee in any department in any run during MANAGER_REVIEW. Fixed by gating both
 * endpoints on AuthorizationService.canManageEmployee (ADMIN/HR pass unconditionally;
 * MANAGER only for their own reports).
 */
class PayrollAdjustmentControllerTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollAdjustmentController ctrl;
    private PayrollComputationService computationService;
    private PayrollAdjustmentRepository adjustmentRepository;
    private AuthorizationService authz;
    private com.ofps.service.CompensationQueue compensationQueue;
    private com.ofps.service.CompensationRequestService compensationRequests;

    @BeforeEach
    void setUp() {
        computationService = mock(PayrollComputationService.class);
        adjustmentRepository = mock(PayrollAdjustmentRepository.class);
        authz = mock(AuthorizationService.class);

        ctrl = new PayrollAdjustmentController();
        ReflectionTestUtils.setField(ctrl, "computationService", computationService);
        ReflectionTestUtils.setField(ctrl, "adjustmentRepository", adjustmentRepository);
        ReflectionTestUtils.setField(ctrl, "authz", authz);
        compensationQueue = mock(com.ofps.service.CompensationQueue.class);
        when(compensationQueue.requestForLine(any())).thenReturn(java.util.Optional.empty());
        ReflectionTestUtils.setField(ctrl, "compensationQueue", compensationQueue);
        compensationRequests = mock(com.ofps.service.CompensationRequestService.class);
        ReflectionTestUtils.setField(ctrl, "compensationRequests", compensationRequests);
        when(authz.primaryRole(any())).thenReturn("HR");
        when(computationService.recordOf(any(), anyString())).thenReturn(new PayrollRecord());
    }

    /** Nothing was added to the run, by either route. */
    private void verifyNothingAdded() {
        verify(compensationRequests, never()).proposeInRun(any(), any(), any(), any(), any(), any(), any(), any());
        verify(computationService, never()).applyAdjustments(any(), any(), any(), any(), any(), any());
    }

    private Authentication managerAuth() {
        return new UsernamePasswordAuthenticationToken("manager1", "pw", java.util.List.of());
    }

    /** The caller is the Admin: the only role that may ask for a payment from a run, and it then waits for HR. */
    private void callerIsAdmin() {
        when(authz.hasAnyRole(any(), eq("ADMIN"))).thenReturn(true);
    }

    private Authentication adminAuth() {
        return new UsernamePasswordAuthenticationToken("admin1", "pw", java.util.List.of());
    }

    /** What proposeInRun hands back: a request waiting for HR. */
    private com.ofps.model.CompensationRequest waiting(com.ofps.model.CompensationRequest.Kind kind) {
        com.ofps.model.CompensationRequest r = new com.ofps.model.CompensationRequest();
        r.setId(41L);
        r.setKind(kind);
        r.setEmployeeId("EMP-1");
        r.setEmployeeName("Priya");
        r.setAmount(new BigDecimal("5000"));
        r.setEffectiveFrom(java.time.LocalDate.of(2026, 9, 21));
        r.setStatus(com.ofps.model.CompensationRequest.Status.PENDING);
        return r;
    }

    private Map<String, Object> validAdjustmentBody(String employeeId) {
        return Map.of("employeeId", employeeId, "type", "BONUS", "amount", "5000", "reason", "Great quarter");
    }

    @Test
    @DisplayName("the Admin asks only for the people the Admin proposes for (HR staff, managers, the Admin's reports)")
    void addAdjustment_refusesSomeoneTheAdminDoesNotProposeFor() {
        callerIsAdmin();
        when(authz.canProposePayFor(any(), eq("EMP-OTHER"))).thenReturn(false);

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.addAdjustment(RUN_ID, validAdjustmentBody("EMP-OTHER"), adminAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).contains("HR staff, managers").contains("reporting manager");
        verifyNothingAdded();
    }

    // Found 2026-10-18: a manager's own employee row reports to their own email, so the ownership check passed for their own id
    // and they could add a bonus to themselves while approving their department's payroll. Nobody adds to their own pay.
    @Test
    void addAdjustment_refusesTheCallersOwnPay_withAMessageThatSaysWhy() {
        callerIsAdmin();
        when(authz.canProposePayFor(any(), eq("EMP-DEMO-ADMIN"))).thenReturn(false);
        when(authz.isSelf(any(), eq("EMP-DEMO-ADMIN"))).thenReturn(true);

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.addAdjustment(RUN_ID, validAdjustmentBody("EMP-DEMO-ADMIN"), adminAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).contains("your own pay");
        verifyNothingAdded();
    }

    @Test
    @DisplayName("HR cannot add a payment to a run: HR decides payments, so it does not add them (2026-12-08)")
    void addAdjustment_hrIsRefused() {
        when(authz.hasAnyRole(any(), eq("HR"))).thenReturn(true);
        when(authz.canProposePayFor(any(), eq("EMP-1"))).thenReturn(true);

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.addAdjustment(RUN_ID, validAdjustmentBody("EMP-1"),
                new UsernamePasswordAuthenticationToken("hr1", "pw", java.util.List.of()));

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).isEqualTo(PayrollAdjustmentController.HR_DECIDES_PAYMENTS);
        verifyNothingAdded();
    }

    @Test
    @DisplayName("what the Admin asks for waits for HR: 202, nothing is applied to the run, and the answer says so")
    void addAdjustment_adminsPaymentWaitsForHr() {
        callerIsAdmin();
        when(authz.canProposePayFor(any(), eq("EMP-1"))).thenReturn(true);
        when(compensationRequests.proposeInRun(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(waiting(com.ofps.model.CompensationRequest.Kind.BONUS));

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.addAdjustment(RUN_ID, validAdjustmentBody("EMP-1"), adminAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(202);
        assertThat(resp.getBody().getMessage()).contains("is with HR for approval").contains("joins this payroll run once HR approves it");
        assertThat(resp.getBody().getData()).isNull();
        verify(compensationRequests).proposeInRun(eq("admin1"), eq(RUN_ID), eq("EMP-1"),
                eq(com.ofps.model.CompensationRequest.Kind.BONUS), isNull(), eq(new BigDecimal("5000")), eq("Great quarter"), any());
        verify(computationService, never()).applyAdjustments(any(), any(), any(), any(), any(), any());
        verify(computationService, never()).recordOf(any(), anyString());
    }

    @Test
    void removeAdjustment_refusesAnAdjustmentBelongingToAnotherManagersReport() {
        PayrollAdjustment existing = new PayrollAdjustment();
        existing.setId(42L);
        existing.setEmployeeId("EMP-OTHER");
        when(adjustmentRepository.findById(42L)).thenReturn(Optional.of(existing));
        when(authz.canAdjustPayOf(any(), eq("EMP-OTHER"))).thenReturn(false);

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.removeAdjustment(RUN_ID, 42L, managerAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        verify(computationService, never()).removeAdjustment(any(), any(), any());
    }

    @Test
    void removeAdjustment_refusesALineOnTheCallersOwnPay() {
        PayrollAdjustment existing = new PayrollAdjustment();
        existing.setId(43L);
        existing.setEmployeeId("EMP-DEMO-MGR");
        when(adjustmentRepository.findById(43L)).thenReturn(Optional.of(existing));
        when(authz.canAdjustPayOf(any(), eq("EMP-DEMO-MGR"))).thenReturn(false);
        when(authz.isSelf(any(), eq("EMP-DEMO-MGR"))).thenReturn(true);

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.removeAdjustment(RUN_ID, 43L, managerAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).contains("your own pay");
        verify(computationService, never()).removeAdjustment(any(), any(), any());
    }

    @Test
    void removeAdjustment_unknownAdjustmentId_returns404WithoutCallingTheService() {
        when(adjustmentRepository.findById(99L)).thenReturn(Optional.empty());

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.removeAdjustment(RUN_ID, 99L, managerAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
        verify(computationService, never()).removeAdjustment(any(), any(), any());
    }

    @Test
    void removeAdjustment_allowsRemovingAGenuineDirectReportsAdjustment() {
        PayrollAdjustment existing = new PayrollAdjustment();
        existing.setId(7L);
        existing.setEmployeeId("EMP-1");
        when(adjustmentRepository.findById(7L)).thenReturn(Optional.of(existing));
        when(authz.canAdjustPayOf(any(), eq("EMP-1"))).thenReturn(true);
        when(computationService.removeAdjustment(eq(RUN_ID), eq(7L), anyString()))
                .thenReturn(new PayrollRecord());

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.removeAdjustment(RUN_ID, 7L, managerAuth());

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        verify(computationService).removeAdjustment(eq(RUN_ID), eq(7L), anyString());
    }

    // ── listAdjustments — found 2026-08-23, same class of bug as addAdjustment/
    // removeAdjustment above but never fixed alongside them: this GET had no ownership
    // check at all, so a MANAGER could read any employee's adjustments (amount + reason)
    // by passing ?employeeId=<anyone>, or the whole run's adjustments by omitting it. ──

    @Test
    void listAdjustments_withEmployeeId_refusesAnEmployeeNotOnThisManagersTeam() {
        when(authz.canManageEmployee(any(), eq("EMP-OTHER"))).thenReturn(false);

        ResponseEntity<ApiResponse<List<PayrollAdjustment>>> resp =
                ctrl.listAdjustments(RUN_ID, "EMP-OTHER", managerAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        verify(adjustmentRepository, never()).findByRunIdAndEmployeeId(any(), any());
    }

    /** A manager who approves their own pay is not their own report, and must still see the line they may remove. */
    @Test
    void listAdjustments_includesTheCallersOwnLinesWhenTheyMayChangeThem() {
        PayrollAdjustment own = new PayrollAdjustment();
        own.setEmployeeId("EMP-MGR");
        PayrollAdjustment other = new PayrollAdjustment();
        other.setEmployeeId("EMP-OTHER");
        when(adjustmentRepository.findByRunId(RUN_ID)).thenReturn(List.of(own, other));
        when(authz.canAdjustPayOf(any(), eq("EMP-MGR"))).thenReturn(true);

        ResponseEntity<ApiResponse<List<PayrollAdjustment>>> resp = ctrl.listAdjustments(RUN_ID, null, managerAuth());

        assertThat(resp.getBody().getData()).containsExactly(own);
    }

    @Test
    void listAdjustments_withEmployeeId_allowsAGenuineDirectReport() {
        when(authz.canManageEmployee(any(), eq("EMP-1"))).thenReturn(true);
        PayrollAdjustment row = new PayrollAdjustment();
        row.setEmployeeId("EMP-1");
        when(adjustmentRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(List.of(row));

        ResponseEntity<ApiResponse<List<PayrollAdjustment>>> resp =
                ctrl.listAdjustments(RUN_ID, "EMP-1", managerAuth());

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().getData()).hasSize(1);
    }

    @Test
    void listAdjustments_withoutEmployeeId_managerOnlySeesOwnReportsAdjustments() {
        PayrollAdjustment mine = new PayrollAdjustment();
        mine.setEmployeeId("EMP-1");
        PayrollAdjustment other = new PayrollAdjustment();
        other.setEmployeeId("EMP-OTHER");
        when(adjustmentRepository.findByRunId(RUN_ID)).thenReturn(List.of(mine, other));
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(authz.canManageEmployee(any(), eq("EMP-1"))).thenReturn(true);
        when(authz.canManageEmployee(any(), eq("EMP-OTHER"))).thenReturn(false);

        ResponseEntity<ApiResponse<List<PayrollAdjustment>>> resp =
                ctrl.listAdjustments(RUN_ID, null, managerAuth());

        assertThat(resp.getBody().getData()).extracting(PayrollAdjustment::getEmployeeId)
                .containsExactly("EMP-1");
    }

    @Test
    void listAdjustments_withoutEmployeeId_adminSeesEveryEmployeesAdjustments() {
        PayrollAdjustment a = new PayrollAdjustment();
        a.setEmployeeId("EMP-1");
        PayrollAdjustment b = new PayrollAdjustment();
        b.setEmployeeId("EMP-2");
        when(adjustmentRepository.findByRunId(RUN_ID)).thenReturn(List.of(a, b));
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);

        ResponseEntity<ApiResponse<List<PayrollAdjustment>>> resp = ctrl.listAdjustments(RUN_ID, null,
                new UsernamePasswordAuthenticationToken("admin1", "pw", java.util.List.of()));

        assertThat(resp.getBody().getData()).hasSize(2);
        verify(authz, never()).canManageEmployee(any(), any());
    }

    // ── a line that came from a compensation request ──────────────────────────

    private PayrollAdjustment line(long id, String employeeId) {
        PayrollAdjustment a = new PayrollAdjustment();
        a.setId(id);
        a.setRunId(RUN_ID);
        a.setEmployeeId(employeeId);
        a.setType(PayrollAdjustment.AdjustmentType.ARREARS);
        a.setAmount(new BigDecimal("29032"));
        return a;
    }

    private com.ofps.model.CompensationRequest originOf(long requestId, String source) {
        com.ofps.model.CompensationRequest r = new com.ofps.model.CompensationRequest();
        r.setId(requestId);
        r.setSource(source);
        return r;
    }

    @Test
    @DisplayName("a manager cannot remove the arrears an approved raise produced: that would quietly underpay the raise")
    void managerCannotRemoveIncrementArrears() {
        when(adjustmentRepository.findById(5L)).thenReturn(Optional.of(line(5, "EMP-P")));
        when(authz.canAdjustPayOf(any(), eq("EMP-P"))).thenReturn(true);
        when(compensationQueue.requestForLine(5L))
                .thenReturn(Optional.of(originOf(30, com.ofps.model.CompensationRequest.SOURCE_INCREMENT)));
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.removeAdjustment(RUN_ID, 5L, managerAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).contains("Ask HR");
        verify(computationService, never()).removeAdjustment(any(), any(), anyString());
    }

    @Test
    @DisplayName("HR and Admin can, because the raise's arrears are theirs to change")
    void hrCanRemoveIncrementArrears() {
        when(adjustmentRepository.findById(5L)).thenReturn(Optional.of(line(5, "EMP-P")));
        when(authz.canAdjustPayOf(any(), eq("EMP-P"))).thenReturn(true);
        when(compensationQueue.requestForLine(5L))
                .thenReturn(Optional.of(originOf(30, com.ofps.model.CompensationRequest.SOURCE_INCREMENT)));
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);
        when(computationService.removeAdjustment(eq(RUN_ID), eq(5L), anyString())).thenReturn(new PayrollRecord());

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.removeAdjustment(RUN_ID, 5L, managerAuth());

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().getMessage()).contains("request #30 withdrawn with it");
    }

    @Test
    @DisplayName("a manager can remove a line from their own request; the request is withdrawn with it and the message says so")
    void managerCanRemoveTheirOwnQueuedPayment() {
        when(adjustmentRepository.findById(6L)).thenReturn(Optional.of(line(6, "EMP-P")));
        when(authz.canAdjustPayOf(any(), eq("EMP-P"))).thenReturn(true);
        when(compensationQueue.requestForLine(6L))
                .thenReturn(Optional.of(originOf(31, com.ofps.model.CompensationRequest.SOURCE_MANAGER)));
        when(computationService.removeAdjustment(eq(RUN_ID), eq(6L), anyString())).thenReturn(new PayrollRecord());

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.removeAdjustment(RUN_ID, 6L, managerAuth());

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().getMessage()).contains("request #31 withdrawn with it");
    }

    @Test
    @DisplayName("HR is told when a manager takes an approved payment's line out of the run, and told who; nothing else is announced")
    void hrIsToldWhenAManagerWithdrawsAnApprovedPayment() {
        when(adjustmentRepository.findById(6L)).thenReturn(Optional.of(line(6, "EMP-P")));
        when(authz.canAdjustPayOf(any(), eq("EMP-P"))).thenReturn(true);
        com.ofps.model.CompensationRequest origin = originOf(31, com.ofps.model.CompensationRequest.SOURCE_MANAGER);
        when(compensationQueue.requestForLine(6L)).thenReturn(Optional.of(origin));
        when(computationService.removeAdjustment(eq(RUN_ID), eq(6L), anyString())).thenReturn(new PayrollRecord());

        ctrl.removeAdjustment(RUN_ID, 6L, managerAuth());

        verify(compensationRequests).announceWithdrawn(origin, "manager1");
    }

    @Test
    @DisplayName("HR or Admin removing the line themselves is not announced to HR, and neither is a line that came from no request")
    void noAnnouncementWhenHrRemovesItOrThereIsNoRequest() {
        when(adjustmentRepository.findById(6L)).thenReturn(Optional.of(line(6, "EMP-P")));
        when(adjustmentRepository.findById(8L)).thenReturn(Optional.of(line(8, "EMP-P")));
        when(authz.canAdjustPayOf(any(), eq("EMP-P"))).thenReturn(true);
        when(compensationQueue.requestForLine(6L))
                .thenReturn(Optional.of(originOf(31, com.ofps.model.CompensationRequest.SOURCE_MANAGER)));
        when(computationService.removeAdjustment(any(), any(), anyString())).thenReturn(new PayrollRecord());

        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);        // HR removes an approved payment's line
        ctrl.removeAdjustment(RUN_ID, 6L, managerAuth());
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);       // a manager removes a hand-typed line (no request)
        ctrl.removeAdjustment(RUN_ID, 8L, managerAuth());

        verify(compensationRequests, never()).announceWithdrawn(any(), anyString());
    }

    @Test
    @DisplayName("a removal that is refused announces nothing")
    void noAnnouncementForARefusedRemoval() {
        when(adjustmentRepository.findById(5L)).thenReturn(Optional.of(line(5, "EMP-P")));
        when(authz.canAdjustPayOf(any(), eq("EMP-P"))).thenReturn(true);
        when(compensationQueue.requestForLine(5L))
                .thenReturn(Optional.of(originOf(30, com.ofps.model.CompensationRequest.SOURCE_INCREMENT)));
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);

        ctrl.removeAdjustment(RUN_ID, 5L, managerAuth());                              // 403: the raise's arrears are HR's

        verify(compensationRequests, never()).announceWithdrawn(any(), anyString());
    }

    // ── the list says which lines the caller may remove (found on a real stack: the screen offered Remove on lines the server
    //    then refused) ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("the list tells a manager which lines they cannot remove: the raise's arrears, but not a hand-typed line or one from their own request")
    void listMarksWhatAManagerMayRemove() {
        PayrollAdjustment raiseArrears = line(5, "EMP-1");
        PayrollAdjustment mine = line(6, "EMP-1");
        PayrollAdjustment handTyped = line(7, "EMP-1");
        when(authz.canManageEmployee(any(), eq("EMP-1"))).thenReturn(true);
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(adjustmentRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(List.of(raiseArrears, mine, handTyped));
        when(compensationQueue.requestForLine(5L))
                .thenReturn(Optional.of(originOf(30, com.ofps.model.CompensationRequest.SOURCE_INCREMENT)));
        when(compensationQueue.requestForLine(6L))
                .thenReturn(Optional.of(originOf(31, com.ofps.model.CompensationRequest.SOURCE_MANAGER)));

        List<PayrollAdjustment> shown = ctrl.listAdjustments(RUN_ID, "EMP-1", managerAuth()).getBody().getData();

        assertThat(shown).extracting(PayrollAdjustment::getId, PayrollAdjustment::getCanRemove)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(5L, false), org.assertj.core.groups.Tuple.tuple(6L, true),
                        org.assertj.core.groups.Tuple.tuple(7L, true));
    }

    @Test
    @DisplayName("HR and Admin are told they can remove every line, the raise's arrears included, without asking the queue")
    void listMarksEverythingRemovableForHr() {
        PayrollAdjustment raiseArrears = line(5, "EMP-1");
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);
        when(adjustmentRepository.findByRunId(RUN_ID)).thenReturn(List.of(raiseArrears));
        when(compensationQueue.requestForLine(5L))
                .thenReturn(Optional.of(originOf(30, com.ofps.model.CompensationRequest.SOURCE_INCREMENT)));

        List<PayrollAdjustment> shown = ctrl.listAdjustments(RUN_ID, null,
                new UsernamePasswordAuthenticationToken("hr1", "pw", java.util.List.of())).getBody().getData();

        assertThat(shown).extracting(PayrollAdjustment::getCanRemove).containsExactly(true);
    }

    @Test
    @DisplayName("the list and the removal agree: a line the list says cannot be removed is refused when removal is tried")
    void listAndRemovalAgree() {
        PayrollAdjustment raiseArrears = line(5, "EMP-1");
        when(authz.canManageEmployee(any(), eq("EMP-1"))).thenReturn(true);
        when(authz.canAdjustPayOf(any(), eq("EMP-1"))).thenReturn(true);
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(adjustmentRepository.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(List.of(raiseArrears));
        when(adjustmentRepository.findById(5L)).thenReturn(Optional.of(raiseArrears));
        when(compensationQueue.requestForLine(5L))
                .thenReturn(Optional.of(originOf(30, com.ofps.model.CompensationRequest.SOURCE_INCREMENT)));

        boolean offered = ctrl.listAdjustments(RUN_ID, "EMP-1", managerAuth()).getBody().getData().get(0).getCanRemove();
        int status = ctrl.removeAdjustment(RUN_ID, 5L, managerAuth()).getStatusCode().value();

        assertThat(offered).isFalse();
        assertThat(status).isEqualTo(403);
    }

    // ── a manager adds payments in Compensation, not in the run ───────────────

    @Test
    @DisplayName("a manager cannot type a payment into a run: refused with where to do it instead, and nothing is applied")
    void managerCannotAddAPaymentToARun() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(authz.canAdjustPayOf(any(), eq("EMP-1"))).thenReturn(true);

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.addAdjustment(RUN_ID, validAdjustmentBody("EMP-1"), managerAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).isEqualTo(PayrollAdjustmentController.MANAGERS_USE_COMPENSATION)
                .contains("Compensation").contains("Bonus & allowances").contains("joins this run");
        verifyNothingAdded();
    }

    @Test
    @DisplayName("every kind is refused for a manager, a bonus, a performance allowance and arrears alike")
    void managerIsRefusedForEveryKind() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(authz.canAdjustPayOf(any(), eq("EMP-1"))).thenReturn(true);

        for (String type : List.of("BONUS", "INCENTIVE", "ARREARS")) {
            ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.addAdjustment(RUN_ID,
                    Map.of("employeeId", "EMP-1", "type", type, "amount", "100", "reason", "x"), managerAuth());
            assertThat(resp.getStatusCode().value()).as(type).isEqualTo(403);
        }
        verifyNothingAdded();
    }

    @Test
    @DisplayName("each type is asked for as the kind of request it is: a performance allowance is the INCENTIVE line")
    void theTypeBecomesTheKindOfRequest() {
        callerIsAdmin();
        when(authz.canProposePayFor(any(), eq("EMP-1"))).thenReturn(true);
        when(compensationRequests.proposeInRun(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(waiting(com.ofps.model.CompensationRequest.Kind.BONUS));

        for (String[] pair : new String[][]{{"BONUS", "BONUS"}, {"INCENTIVE", "PERFORMANCE_ALLOWANCE"}, {"ARREARS", "ARREARS"}}) {
            ctrl.addAdjustment(RUN_ID, Map.of("employeeId", "EMP-1", "type", pair[0], "amount", "100", "reason", "x"), adminAuth());
            verify(compensationRequests).proposeInRun(any(), eq(RUN_ID), eq("EMP-1"),
                    eq(com.ofps.model.CompensationRequest.Kind.valueOf(pair[1])), isNull(), any(), any(), any());
        }
    }

    @Test
    @DisplayName("the pay type named is passed on, so a spot award counts as a spot award and not as the performance bonus; a blank one is none")
    void thePayTypeIsPassedOn() {
        callerIsAdmin();
        when(authz.canProposePayFor(any(), eq("EMP-1"))).thenReturn(true);
        when(compensationRequests.proposeInRun(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(waiting(com.ofps.model.CompensationRequest.Kind.BONUS));

        ctrl.addAdjustment(RUN_ID, Map.of("employeeId", "EMP-1", "type", "BONUS", "payType", " SPOT_AWARD ", "amount", "5000", "reason", "x"),
                adminAuth());
        ctrl.addAdjustment(RUN_ID, Map.of("employeeId", "EMP-1", "type", "BONUS", "payType", "  ", "amount", "5000", "reason", "x"), adminAuth());

        verify(compensationRequests).proposeInRun(any(), eq(RUN_ID), eq("EMP-1"), eq(com.ofps.model.CompensationRequest.Kind.BONUS),
                eq("SPOT_AWARD"), any(), any(), any());
        verify(compensationRequests).proposeInRun(any(), eq(RUN_ID), eq("EMP-1"), eq(com.ofps.model.CompensationRequest.Kind.BONUS),
                isNull(), any(), any(), any());
    }

    @Test
    @DisplayName("an unknown run is not found (404), not a server failure")
    void anUnknownRunIsNotFound() {
        callerIsAdmin();
        when(authz.canProposePayFor(any(), eq("EMP-1"))).thenReturn(true);
        when(compensationRequests.proposeInRun(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new com.ofps.exception.ResourceNotFoundException("PayrollRun not found: " + RUN_ID));

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.addAdjustment(RUN_ID, validAdjustmentBody("EMP-1"), adminAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
        assertThat(resp.getBody().getMessage()).isEqualTo("That payroll run does not exist.");
    }

    @Test
    @DisplayName("a payment over the yearly limit is refused the way Compensation refuses it, with the service's own words")
    void aRefusalFromTheServiceIsPassedOn() {
        callerIsAdmin();
        when(authz.canProposePayFor(any(), eq("EMP-1"))).thenReturn(true);
        when(compensationRequests.proposeInRun(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                        "Priya already has 2 bonuses in 2026-27. The limit is 2 a year."));

        ResponseEntity<ApiResponse<PayrollRecord>> resp = ctrl.addAdjustment(RUN_ID, validAdjustmentBody("EMP-1"), adminAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(409);
        assertThat(resp.getBody().getMessage()).isEqualTo("Priya already has 2 bonuses in 2026-27. The limit is 2 a year.");
        verify(computationService, never()).recordOf(any(), anyString());
    }

}
