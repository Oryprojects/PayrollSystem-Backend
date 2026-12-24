package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.TaxDeclaration;
import com.ofps.model.TaxRegimeChangeRequest;
import com.ofps.model.TaxRegimeHistory;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.repository.TaxRegimeChangeRequestRepository;
import com.ofps.repository.TaxRegimeHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.ArrayList;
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
 * The employee-initiated / HR-approved regime-change flow: reason required on request and on reject, only a PENDING
 * request can be approved / rejected / cancelled, ONE undecided request per employee at a time (in whatever
 * financial year it was filed), and an approval changes the regime now - stamped in the regime history - no matter
 * which financial year the request was filed in. Self-service direct edit is blocked elsewhere
 * (TaxDeclarationController.saveDeclaration); this request is how an employee asks for a switch.
 */
class TaxRegimeChangeRequestServiceTest {

    private TaxRegimeChangeRequestService svc;
    private TaxRegimeChangeRequestRepository repo;
    private EmployeeRepository employeeRepository;
    private TaxDeclarationRepository taxDeclarationRepository;
    private TaxRegimeHistoryRepository historyRepository;
    private final List<TaxRegimeHistory> history = new ArrayList<>();

    private Employee employee(String id, String regime) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setTaxRegime(regime);
        return e;
    }

    private TaxRegimeChangeRequest pendingRequest(Long id, String empId, String requestedRegime, String financialYear) {
        TaxRegimeChangeRequest r = new TaxRegimeChangeRequest();
        r.setId(id);
        r.setEmployeeId(empId);
        r.setStatus("PENDING");
        r.setRequestedRegime(requestedRegime);
        r.setReason("My 80C and rent make the old regime cheaper");
        r.setFinancialYear(financialYear);
        return r;
    }

    private TaxRegimeChangeRequest pendingRequest(Long id, String empId) {
        return pendingRequest(id, empId, "OLD_REGIME", "2026-27");
    }

    @BeforeEach
    void setUp() {
        repo = mock(TaxRegimeChangeRequestRepository.class);
        employeeRepository = mock(EmployeeRepository.class);
        taxDeclarationRepository = mock(TaxDeclarationRepository.class);
        historyRepository = mock(TaxRegimeHistoryRepository.class);
        when(repo.save(any(TaxRegimeChangeRequest.class))).thenAnswer(i -> i.getArgument(0));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));
        when(taxDeclarationRepository.save(any(TaxDeclaration.class))).thenAnswer(i -> i.getArgument(0));
        when(historyRepository.save(any(TaxRegimeHistory.class))).thenAnswer(i -> {
            TaxRegimeHistory h = i.getArgument(0);
            history.add(h);
            return h;
        });
        when(repo.findFirstByEmployeeIdAndStatusAndDeletedAtIsNullOrderByCreatedAtDesc(anyString(), anyString()))
                .thenReturn(Optional.empty());
        history.clear();

        TaxRegimeService regimes = new TaxRegimeService();
        ReflectionTestUtils.setField(regimes, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(regimes, "taxDeclarationRepository", taxDeclarationRepository);
        ReflectionTestUtils.setField(regimes, "historyRepository", historyRepository);

        svc = new TaxRegimeChangeRequestService();
        ReflectionTestUtils.setField(svc, "repository", repo);
        ReflectionTestUtils.setField(svc, "taxRegimeService", regimes);
    }

    // ── Filing a request ─────────────────────────────────────────────────────

    @Test
    void request_blankReason_isRejected() {
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "NEW_REGIME")));

        assertThatThrownBy(() -> svc.request("EMP-1", "OLD_REGIME", "  ", "EMP-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reason is required");
    }

    @Test
    void request_alreadyOnRequestedRegime_isRejected_withoutMentioningAFinancialYear() {
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "OLD_REGIME")));

        assertThatThrownBy(() -> svc.request("EMP-1", "OLD_REGIME", "Want to claim HRA", "EMP-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("You are already on the Old Regime");
    }

    @Test
    @DisplayName("an undecided request blocks another one, even if it was filed in a different financial year")
    void request_existingPendingRequest_isRejected_whateverItsFinancialYear() {
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "NEW_REGIME")));
        when(repo.findFirstByEmployeeIdAndStatusAndDeletedAtIsNullOrderByCreatedAtDesc("EMP-1", "PENDING"))
                .thenReturn(Optional.of(pendingRequest(1L, "EMP-1", "OLD_REGIME", "2019-20")));

        assertThatThrownBy(() -> svc.request("EMP-1", "OLD_REGIME", "Want to claim HRA", "EMP-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already have a pending regime change request");
    }

    @Test
    @DisplayName("HR decides a regime change, so every HR login is told it waits (2026-12-10: nobody was)")
    void request_tellsTheHrTeam() {
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "NEW_REGIME")));
        NotificationService notifications = mock(NotificationService.class);
        when(notifications.nameAndId("EMP-1")).thenReturn("Priya Sharma (EMP-1)");
        ReflectionTestUtils.setField(svc, "notifications", notifications);

        svc.request("EMP-1", "OLD_REGIME", "Want to claim HRA", "EMP-1");

        org.mockito.Mockito.verify(notifications).notifyHrTeam(
                org.mockito.ArgumentMatchers.eq(com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS),
                org.mockito.ArgumentMatchers.eq("Tax regime change requested — Priya Sharma (EMP-1)"),
                org.mockito.ArgumentMatchers.eq("Priya Sharma (EMP-1) asks to move to the Old Regime. Reason: Want to claim HRA"),
                org.mockito.ArgumentMatchers.eq("info"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void request_validRequest_isSavedAsPending_withTodaysFinancialYearRecordedForReference() {
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "NEW_REGIME")));

        TaxRegimeChangeRequest r = svc.request("EMP-1", "OLD_REGIME", "Want to claim HRA", "EMP-1");

        assertThat(r.getStatus()).isEqualTo("PENDING");
        assertThat(r.getCurrentRegime()).isEqualTo("NEW_REGIME");
        assertThat(r.getRequestedRegime()).isEqualTo("OLD_REGIME");
        assertThat(r.getFinancialYear()).isEqualTo(TaxRegimeService.financialYearOf(LocalDate.now()));
    }

    @Test
    @DisplayName("after a decision the employee can file again straight away - no once-per-year limit")
    void request_afterADecision_canBeFiledAgainInTheSameYear() {
        // nothing pending (the earlier one was decided), employee is on the Old regime now
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "OLD_REGIME")));

        TaxRegimeChangeRequest r = svc.request("EMP-1", "NEW_REGIME", "Moved to the new regime", "EMP-1");

        assertThat(r.getStatus()).isEqualTo("PENDING");
        assertThat(r.getRequestedRegime()).isEqualTo("NEW_REGIME");
    }

    // ── HR decisions ─────────────────────────────────────────────────────────

    @Test
    void reject_blankReason_isRejected() {
        when(repo.lockById(1L)).thenReturn(Optional.of(pendingRequest(1L, "EMP-1")));

        assertThatThrownBy(() -> svc.reject(1L, "hr.priya", " "))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("rejection reason is required");
    }

    // ── Length limit on every reason / note (HR wrote an unbounded rejection reason) ──

    @Test
    void request_reasonOverTheLimit_isRejected_andExactlyTheLimitIsAccepted() {
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "NEW_REGIME")));
        String tooLong = "x".repeat(TaxRegimeChangeRequestService.MAX_NOTE_LENGTH + 1);

        assertThatThrownBy(() -> svc.request("EMP-1", "OLD_REGIME", tooLong, "EMP-1"))
                .isInstanceOf(TaxRegimeChangeRequestService.NoteTooLongException.class)
                .hasMessageContaining("500 characters or fewer");
        assertThat(TaxRegimeChangeRequestService.limitedText("y".repeat(500), "The note")).hasSize(500);
    }

    @Test
    void reject_reasonOverTheLimit_isRejected_andNothingIsChanged() {
        TaxRegimeChangeRequest pending = pendingRequest(1L, "EMP-1");
        when(repo.lockById(1L)).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> svc.reject(1L, "hr.priya", "z".repeat(501)))
                .isInstanceOf(TaxRegimeChangeRequestService.NoteTooLongException.class);
        assertThat(pending.getStatus()).isEqualTo("PENDING");
        assertThat(pending.getReviewNote()).isNull();
    }

    @Test
    void approve_noteOverTheLimit_isRejected_butABlankNoteIsStillFine() {
        when(repo.lockById(1L)).thenReturn(Optional.of(pendingRequest(1L, "EMP-1")));

        assertThatThrownBy(() -> svc.approve(1L, "hr.priya", "n".repeat(501)))
                .isInstanceOf(TaxRegimeChangeRequestService.NoteTooLongException.class);
        assertThat(TaxRegimeChangeRequestService.limitedText("   ", "The note")).isNull();
    }

    @Test
    void reject_nonPendingRequest_isRejected() {
        TaxRegimeChangeRequest already = pendingRequest(1L, "EMP-1");
        already.setStatus("APPROVED");
        when(repo.lockById(1L)).thenReturn(Optional.of(already));

        assertThatThrownBy(() -> svc.reject(1L, "hr.priya", "Not eligible"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Only a pending request");
    }

    @Test
    void reject_leavesTheRegimeAndTheHistoryAlone() {
        when(repo.lockById(1L)).thenReturn(Optional.of(pendingRequest(1L, "EMP-1")));

        TaxRegimeChangeRequest r = svc.reject(1L, "hr.priya", "Proof not attached");

        assertThat(r.getStatus()).isEqualTo("REJECTED");
        assertThat(r.getReviewedAt()).isNotNull();
        assertThat(history).isEmpty();
        verify(employeeRepository, never()).save(any(Employee.class));
    }

    @Test
    void approve_appliesRegimeToEmployeeAndCurrentDeclaration_andStampsTheHistory() {
        when(repo.lockById(1L)).thenReturn(Optional.of(pendingRequest(1L, "EMP-1")));
        Employee emp = employee("EMP-1", "NEW_REGIME");
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        String thisYear = TaxRegimeService.financialYearOf(LocalDate.now());
        when(taxDeclarationRepository.findByEmployeeIdAndFinancialYear("EMP-1", thisYear))
                .thenReturn(Optional.of(new TaxDeclaration()));

        TaxRegimeChangeRequest result = svc.approve(1L, "hr.priya", "Verified HRA proof");

        assertThat(result.getStatus()).isEqualTo("APPROVED");
        assertThat(emp.getTaxRegime()).isEqualTo("OLD_REGIME");
        assertThat(history).hasSize(1);
        TaxRegimeHistory h = history.get(0);
        assertThat(h.getEmployeeId()).isEqualTo("EMP-1");
        assertThat(h.getFromRegime()).isEqualTo("NEW_REGIME");
        assertThat(h.getToRegime()).isEqualTo("OLD_REGIME");
        assertThat(h.getChangedBy()).isEqualTo("hr.priya");
        assertThat(h.getSource()).isEqualTo(TaxRegimeHistory.SOURCE_REQUEST_APPROVED);
        assertThat(h.getReason()).isEqualTo("My 80C and rent make the old regime cheaper");   // the employee's reason
        assertThat(h.getNote()).isEqualTo("Verified HRA proof");                               // the approver's note
        assertThat(h.getRequestId()).isEqualTo(1L);
    }

    @Test
    @DisplayName("the regime changes at the moment HR approves: request decision time == history change time")
    void approve_historyIsStampedWithTheDecisionTime() {
        when(repo.lockById(1L)).thenReturn(Optional.of(pendingRequest(1L, "EMP-1")));
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "NEW_REGIME")));
        when(taxDeclarationRepository.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());

        TaxRegimeChangeRequest result = svc.approve(1L, "hr.priya", null);

        assertThat(result.getReviewedAt()).isNotNull();
        assertThat(history.get(0).getChangedAt()).isEqualTo(result.getReviewedAt());
    }

    @Test
    @DisplayName("a request filed in an earlier financial year changes the regime now and updates THIS year's declaration")
    void approve_requestFiledInAnEarlierFinancialYear_stillAppliesNow() {
        when(repo.lockById(1L)).thenReturn(Optional.of(pendingRequest(1L, "EMP-1", "OLD_REGIME", "2019-20")));
        Employee emp = employee("EMP-1", "NEW_REGIME");
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        when(taxDeclarationRepository.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());

        svc.approve(1L, "hr.priya", null);

        String thisYear = TaxRegimeService.financialYearOf(LocalDate.now());
        assertThat(emp.getTaxRegime()).isEqualTo("OLD_REGIME");
        verify(taxDeclarationRepository).findByEmployeeIdAndFinancialYear("EMP-1", thisYear);
        verify(taxDeclarationRepository, never()).findByEmployeeIdAndFinancialYear("EMP-1", "2019-20");
    }

    @Test
    @DisplayName("if HR already moved the employee to the requested regime, approving just closes the request")
    void approve_whenAlreadyOnTheRequestedRegime_closesTheRequestWithoutANewHistoryRow() {
        when(repo.lockById(1L)).thenReturn(Optional.of(pendingRequest(1L, "EMP-1")));
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "OLD_REGIME")));

        TaxRegimeChangeRequest result = svc.approve(1L, "hr.priya", null);

        assertThat(result.getStatus()).isEqualTo("APPROVED");
        assertThat(history).isEmpty();
    }

    @Test
    @DisplayName("two switches in the same financial year are both allowed and both recorded")
    void twoSwitchesInOneFinancialYear_areBothRecorded() {
        Employee emp = employee("EMP-1", "NEW_REGIME");
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        when(taxDeclarationRepository.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(repo.lockById(1L)).thenReturn(Optional.of(pendingRequest(1L, "EMP-1", "OLD_REGIME", "2026-27")));
        when(repo.lockById(2L)).thenReturn(Optional.of(pendingRequest(2L, "EMP-1", "NEW_REGIME", "2026-27")));

        svc.approve(1L, "hr.priya", null);
        svc.approve(2L, "hr.priya", null);

        assertThat(emp.getTaxRegime()).isEqualTo("NEW_REGIME");
        assertThat(history).extracting(TaxRegimeHistory::getToRegime).containsExactly("OLD_REGIME", "NEW_REGIME");
        assertThat(history.get(1).getChangedAt()).isAfterOrEqualTo(history.get(0).getChangedAt());
    }

    @Test
    void approve_nonPendingRequest_isRejected() {
        TaxRegimeChangeRequest done = pendingRequest(1L, "EMP-1");
        done.setStatus("REJECTED");
        when(repo.lockById(1L)).thenReturn(Optional.of(done));

        assertThatThrownBy(() -> svc.approve(1L, "hr.priya", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Only a pending request");
        assertThat(history).isEmpty();
    }

    @Test
    void cancelMine_nonPendingRequest_isRejected() {
        TaxRegimeChangeRequest approved = pendingRequest(1L, "EMP-1");
        approved.setStatus("APPROVED");
        when(repo.findByIdAndEmployeeIdAndDeletedAtIsNull(1L, "EMP-1")).thenReturn(Optional.of(approved));
        when(repo.lockById(1L)).thenReturn(Optional.of(approved));

        assertThatThrownBy(() -> svc.cancelMine(1L, "EMP-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Only a pending request");
    }

    @Test
    void decisions_takeTheRowLock_soTwoOnOneRequestTakeTurns() {
        // Every decision reads the request through the row-locking lookup. Two HR users on one request, or a double click, then
        // take turns: the second finds it already decided and is refused instead of switching the regime a second time.
        TaxRegimeChangeRequest decided = pendingRequest(1L, "EMP-1");
        decided.setStatus("APPROVED");
        when(repo.lockById(1L)).thenReturn(Optional.of(decided));

        assertThatThrownBy(() -> svc.approve(1L, "hr", "ok")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> svc.reject(1L, "hr", "no")).isInstanceOf(IllegalStateException.class);

        org.mockito.Mockito.verify(repo, org.mockito.Mockito.times(2)).lockById(1L);
        org.mockito.Mockito.verify(repo, org.mockito.Mockito.never()).findByIdAndDeletedAtIsNull(org.mockito.ArgumentMatchers.anyLong());
        assertThat(history).as("no second regime change was recorded").isEmpty();
        assertThat(decided.getStatus()).isEqualTo("APPROVED");
    }
}
