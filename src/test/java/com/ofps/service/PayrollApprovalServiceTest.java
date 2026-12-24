package com.ofps.service;

import com.ofps.model.PayrollApproval;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The mechanics of one Reporting Manager's approval: what a rejection, a reset and a withdrawn sign-off write, what the decision
 * history shows, and when the run moves on. Who may decide is {@link PayrollReportingManagerApprovalTest}.
 *
 * <p>QA bug RUN-016 started this file: a rejection must be visible with an outcome, reason AND timestamp in the history feed.
 */
class PayrollApprovalServiceTest {

    private static final String RAJ = "raj@oryfolks.com";
    private static final String FIN = "fin@oryfolks.com";
    private static final String SAM = "sam@oryfolks.com";

    private ApprovalWorld w;

    @BeforeEach
    void setUp() {
        w = new ApprovalWorld(PayrollRunStatus.MANAGER_REVIEW, "JUL 2026");
        w.login("manager.raj", RAJ, Role.MANAGER);
        w.login("manager.fin", FIN, Role.MANAGER);
        w.login("manager.sam", SAM, Role.MANAGER);
        w.login("hr.priya", "hr.priya@oryfolks.com", Role.HR);
        w.staff("M-RAJ", "Raj", RAJ);
        w.staff("M-FIN", "Fatima", FIN);
        w.staff("M-SAM", "Sam", SAM);
        w.person("EMP-P", "Priya", "priya@oryfolks.com", "Engineering", RAJ);
        w.person("EMP-F", "Farah", "farah@oryfolks.com", "Finance", FIN);
        w.person("EMP-S", "Sunil", "sunil@oryfolks.com", "Sales", SAM);
        w.svc.getApprovalStatus(w.runId);   // the run is in review: one PENDING approval per Reporting Manager
    }

    private PayrollApproval raj() {
        return w.approval(RAJ);
    }

    @Test
    @DisplayName("the sign-off times leave the API as instants, not as a bare local time that a browser reads in its own zone")
    void approvalStatus_timesAreInstants() {
        java.util.TimeZone saved = java.util.TimeZone.getDefault();
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kolkata"));
        try {
            raj().setStatus(PayrollApproval.ApprovalStatus.APPROVED);
            raj().setApprovedBy("manager.raj");
            raj().setApprovedAt(LocalDateTime.of(2026, 10, 20, 16, 30, 0));
            PayrollApproval fin = w.approval(FIN);
            fin.setStatus(PayrollApproval.ApprovalStatus.REJECTED);
            fin.setRejectedBy("manager.fin");
            fin.setRejectedAt(LocalDateTime.of(2026, 10, 20, 9, 5, 0));

            var rows = w.svc.getApprovalStatus(w.runId).getApprovals();
            var r = rows.stream().filter(a -> RAJ.equals(a.getDepartmentName())).findFirst().orElseThrow();
            var f = rows.stream().filter(a -> FIN.equals(a.getDepartmentName())).findFirst().orElseThrow();

            assertThat(r.getApprovedAt()).isEqualTo("2026-10-20T11:00:00Z");   // 16:30 IST
            assertThat(r.getRejectedAt()).isNull();
            assertThat(f.getRejectedAt()).isEqualTo("2026-10-20T03:35:00Z");   // 09:05 IST
            assertThat(f.getApprovedAt()).isNull();
        } finally {
            java.util.TimeZone.setDefault(saved);
        }
    }

    @Test
    @DisplayName("rejectByManager stamps rejectedAt/rejectedBy and clears approvedAt/approvedBy")
    void rejectByManager_stampsRejectionActorAndTimestamp() {
        w.svc.rejectByManager(w.runId, RAJ, "manager.raj", "MANAGER", "Attendance for Priya appears incorrect");

        assertThat(raj().getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.REJECTED);
        assertThat(raj().getRejectionReason()).isEqualTo("Attendance for Priya appears incorrect");
        assertThat(raj().getRejectedBy()).isEqualTo("manager.raj");
        assertThat(raj().getRejectedAt()).isNotNull();
        assertThat(raj().getApprovedBy()).isNull();
        assertThat(raj().getApprovedAt()).isNull();
    }

    @Test
    @DisplayName("resetDepartmentToPending clears the rejection actor/timestamp alongside the reason")
    void resetDepartmentToPending_clearsRejectionFields() {
        w.svc.rejectByManager(w.runId, RAJ, "manager.raj", "MANAGER", "Needs a fix");
        assertThat(raj().getRejectedAt()).isNotNull();

        w.svc.resetDepartmentToPending(w.runId, RAJ, "hr.priya");

        assertThat(raj().getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.PENDING);
        assertThat(raj().getRejectionReason()).isNull();
        assertThat(raj().getRejectedAt()).isNull();
        assertThat(raj().getRejectedBy()).isNull();
    }

    @Test
    @DisplayName("A blank rejection reason is rejected — the reason is mandatory")
    void rejectByManager_requiresNonBlankReason() {
        assertThatThrownBy(() -> w.svc.rejectByManager(w.runId, RAJ, "manager.raj", "MANAGER", "   "))
                .hasMessageContaining("non-blank rejection reason");
    }

    @Test
    @DisplayName("the key is matched whatever its case: Raj@ is raj@")
    void keyInAnyCase() {
        w.svc.approveByManager(w.runId, "Raj@OryFolks.com", "manager.raj", "MANAGER");

        assertThat(raj().getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.APPROVED);
    }

    @Test
    @DisplayName("QA feedback: submitting a run for review tells each Reporting Manager with people in it, and nobody else")
    void submitForApproval_notifiesManagers() {
        ApprovalWorld fresh = new ApprovalWorld(PayrollRunStatus.COMPUTED, "AUG 2026");
        fresh.login("manager", "manager@oryfolks.com", Role.MANAGER);
        fresh.login("manager2", "manager2@oryfolks.com", Role.MANAGER);   // nobody in this run reports to them
        fresh.person("EMP-1", "One", "one@oryfolks.com", "Engineering", "manager@oryfolks.com");

        fresh.svc.submitForApproval(fresh.runId, "admin", "ADMIN");

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(fresh.notifications).notifyByEmail(eq("manager@oryfolks.com"),
                eq(com.ofps.model.NotificationPreference.Category.PAYROLL_PROCESSED), anyString(), message.capture(), anyString(),
                eq(fresh.runId.toString()));
        assertThat(message.getValue()).contains("AUG 2026").contains("1 person who reports to you");
        verify(fresh.notifications, never()).notifyByEmail(eq("manager2@oryfolks.com"), any(), anyString(), anyString(), anyString(),
                anyString());
        verify(fresh.email).sendManagerReviewRequest(eq("manager@oryfolks.com"), eq("manager"), eq("AUG 2026"), eq(1),
                eq("who reports to you"), eq("https://payroll.example/manager/approvals"));
    }

    @Test
    @DisplayName("a run with nobody in it is not sent for approval: there is nothing to approve and no one to ask")
    void emptyRunIsNotSent() {
        ApprovalWorld empty = new ApprovalWorld(PayrollRunStatus.COMPUTED, "AUG 2026");

        assertThatThrownBy(() -> empty.svc.submitForApproval(empty.runId, "admin", "ADMIN")).hasMessageContaining("nobody in it");

        assertThat(empty.table).isEmpty();
    }

    // ── Decision history ──────────────────────────────────────────────────────
    // Served from approval_history, not from the live payroll_approvals rows: a re-decided row overwrites its own past.

    @Test
    @DisplayName("history: decisions come back newest first, named by whose reports they were; an undecided one never appears")
    void decisionHistory_newestFirstAndExcludesPending() {
        w.svc.approveByManager(w.runId, FIN, "manager.fin", "MANAGER");
        w.svc.rejectByManager(w.runId, RAJ, "manager.raj", "MANAGER", "Attendance looks wrong");
        // Sam's approval is left PENDING and is never decided → no ledger row.

        var history = w.svc.getDecisionHistory(null, 100);

        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("department")).isEqualTo("Reports of Raj");
        assertThat(history.get(0).get("team")).isEqualTo(true);
        assertThat(history.get(0).get("decision")).isEqualTo("Rejected");
        assertThat(history.get(0).get("reason")).isEqualTo("Attendance looks wrong");
        assertThat(history.get(1).get("department")).isEqualTo("Reports of Fatima");
        assertThat(history.get(0).get("period")).isEqualTo("JUL 2026");
    }

    @Test
    @DisplayName("history: an approval is recorded too, and carries the manager's optional note")
    void decisionHistory_recordsApprovalsWithRemarks() {
        w.svc.approveByManager(w.runId, FIN, "manager.fin", "MANAGER", "Checked LOP against the HRMS export");

        assertThat(w.svc.getDecisionHistory(null, 100)).singleElement().satisfies(m -> {
            assertThat(m.get("decision")).isEqualTo("Approved");
            assertThat(m.get("reason")).isEqualTo("Checked LOP against the HRMS export");
        });
    }

    @Test
    @DisplayName("history: ?mine narrows to the caller's own decisions")
    void decisionHistory_filtersByActor() {
        w.svc.approveByManager(w.runId, FIN, "manager.fin", "MANAGER");
        w.svc.approveByManager(w.runId, SAM, "manager.sam", "MANAGER");

        assertThat(w.svc.getDecisionHistory("manager.fin", 100)).singleElement()
                .satisfies(m -> assertThat(m.get("department")).isEqualTo("Reports of Fatima"));
    }

    @Test
    @DisplayName("history: a decision whose run was since deleted still shows, labelled 'deleted run'")
    void decisionHistory_survivesDeletedRun() {
        com.ofps.repository.PayrollRunRepository runRepo = mock(com.ofps.repository.PayrollRunRepository.class);
        when(runRepo.findById(w.runId)).thenReturn(Optional.empty()); // run already gone
        ReflectionTestUtils.setField(w.svc, "payrollRunRepository", runRepo);

        w.svc.approveByManager(w.runId, FIN, "manager.fin", "MANAGER");

        assertThat(w.svc.getDecisionHistory(null, 100)).singleElement()
                .satisfies(m -> assertThat(m.get("period")).isEqualTo("deleted run"));
    }

    @Test
    @DisplayName("history: resetting a rejected approval keeps the objection it cleared")
    void decisionHistory_resetPreservesTheClearedRejection() {
        w.svc.rejectByManager(w.runId, RAJ, "manager.raj", "MANAGER", "LOP wrong for Priya");
        w.svc.resetDepartmentToPending(w.runId, RAJ, "hr.priya", "HR", "Re-synced from HRMS");

        assertThat(raj().getRejectionReason()).as("cleared off the live row").isNull();

        var history = w.svc.getDecisionHistory(null, 100);
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("decision")).isEqualTo("Reset");
        assertThat(history.get(0).get("decidedBy")).isEqualTo("hr.priya");
        assertThat(history.get(0).get("reason")).isEqualTo("Re-synced from HRMS");
        assertThat(history.get(0).get("detail").toString()).as("the reset row names the objection it answered")
                .contains("LOP wrong for Priya");
        assertThat(history.get(1).get("reason")).isEqualTo("LOP wrong for Priya");
    }

    // ── Auto-advance MANAGER_REVIEW → APPROVED ────────────────────────────────

    @Test
    @DisplayName("auto-advance: approving the LAST pending approval transitions the run to APPROVED")
    void approveByManager_lastApproved_autoAdvancesRunToApproved() {
        w.svc.approveByManager(w.runId, FIN, "manager.fin", "MANAGER");
        w.svc.approveByManager(w.runId, SAM, "manager.sam", "MANAGER");

        w.svc.approveByManager(w.runId, RAJ, "manager.raj", "MANAGER");

        verify(w.runService).transitionStatus(eq(w.runId), eq(PayrollRunStatus.APPROVED), any(), eq("MANAGER"),
                contains("Every Reporting Manager approved"));
    }

    @Test
    @DisplayName("auto-advance: a still-PENDING approval elsewhere blocks the transition")
    void approveByManager_anotherStillPending_doesNotAutoAdvance() {
        w.svc.approveByManager(w.runId, RAJ, "manager.raj", "MANAGER");

        verify(w.runService, never()).transitionStatus(any(), eq(PayrollRunStatus.APPROVED), any(), any(), any());
    }

    @Test
    @DisplayName("an approval already decided cannot be decided again until it is reset")
    void decidedOnce() {
        w.svc.approveByManager(w.runId, RAJ, "manager.raj", "MANAGER");

        assertThatThrownBy(() -> w.svc.rejectByManager(w.runId, RAJ, "manager.raj", "MANAGER", "changed my mind"))
                .hasMessageContaining("already approved");
    }

    // ── Two decisions at once ──────────────────────────────────────────────────
    // Found 2026-12-09, reproduced on a real stack: two Reporting Managers approving the last two rows together each saw the other
    // still pending, so every row was APPROVED and the run stayed in MANAGER_REVIEW (6 rounds out of 6); one manager's double click
    // recorded the approval twice. Every decision now takes the run's row lock first, so they take turns and see each other.

    @Test
    @DisplayName("every decision on a run's approvals takes the run's row lock first")
    void everyDecisionTakesTheRunLock() {
        w.svc.approveByManager(w.runId, RAJ, "manager.raj", "MANAGER");
        w.svc.rejectByManager(w.runId, FIN, "manager.fin", "MANAGER", "figures look wrong");
        w.svc.resetDepartmentToPending(w.runId, FIN, "hr.priya", "HR", "fixed");
        w.svc.submitForApproval(w.runId, "hr.priya", "HR");

        verify(w.runService, org.mockito.Mockito.times(4)).getActiveRunForUpdate(w.runId);
    }

    @Test
    @DisplayName("a second approval of the same team's row (a double click, a second tab) is refused in plain words")
    void aSecondApprovalIsRefusedInPlainWords() {
        w.svc.approveByManager(w.runId, RAJ, "manager.raj", "MANAGER");

        assertThatThrownBy(() -> w.svc.approveByManager(w.runId, RAJ, "manager.raj", "MANAGER"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("is already approved, so it cannot be approved again")
                .hasMessageContaining("Refresh the page");
        verify(w.runService, never()).transitionStatus(any(), eq(PayrollRunStatus.APPROVED), any(), any(), any());
    }

    @Test
    @DisplayName("a decision on a run that is no longer in manager review names the period and what to do, not a status code")
    void aRunThatMovedOnIsRefusedInPlainWords() {
        w.run.setStatus(PayrollRunStatus.APPROVED);

        assertThatThrownBy(() -> w.svc.approveByManager(w.runId, RAJ, "manager.raj", "MANAGER"))
                .hasMessageContaining("JUL 2026 is no longer waiting for manager approval (status now APPROVED), so it cannot be approved")
                .hasMessageContaining("Refresh the page");
        assertThatThrownBy(() -> w.svc.rejectByManager(w.runId, RAJ, "manager.raj", "MANAGER", "no"))
                .hasMessageContaining("so it cannot be rejected");
    }

    // ── A sign-off whose numbers changed afterwards ───────────────────────────
    // Found 2026-10-23 on a real stack: a back-dated raise took one person's net from ₹75,333 to ₹1,04,355 after it was signed
    // off, and the approval stayed green. An approval is for the numbers the Reporting Manager saw.

    private void signedOff(String by) {
        raj().setStatus(PayrollApproval.ApprovalStatus.APPROVED);
        raj().setApprovedBy(by);
        raj().setApprovedAt(LocalDateTime.of(2026, 10, 20, 11, 0));
    }

    private static PayrollApprovalService.FigureChange moved() {
        return new PayrollApprovalService.FigureChange("EMP-P", "Priya", new BigDecimal("57000"), new BigDecimal("59000"),
                "a performance allowance of ₹2,000 was added");
    }

    private static final String WHAT =
            "After the sign-off, Priya's net pay went from ₹57,000 to ₹59,000: a performance allowance of ₹2,000 was added.";

    @Test
    @DisplayName("a signed-off approval goes back to PENDING, with nobody left as the approver")
    void reopensASignedOffApproval() {
        signedOff("manager.raj");

        assertThat(w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya")).isTrue();

        assertThat(raj().getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.PENDING);
        assertThat(raj().getApprovedBy()).isNull();
        assertThat(raj().getApprovedAt()).isNull();
    }

    @Test
    @DisplayName("the ledger keeps the sign-off and its withdrawal: who, what moved from what to what, and why")
    void theLedgerSaysWhatMoved() {
        signedOff("manager.raj");

        w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya");

        assertThat(w.svc.getDecisionHistory(null, 100)).singleElement().satisfies(m -> {
            assertThat(m.get("decision")).isEqualTo("Reset");
            assertThat(m.get("department")).isEqualTo("Reports of Raj");
            assertThat(m.get("period")).isEqualTo("JUL 2026");
            assertThat(m.get("decidedBy")).isEqualTo("hr.priya");
            assertThat(m.get("reason")).isEqualTo(WHAT);
            assertThat((String) m.get("detail")).contains("sign-off by manager.raj withdrawn");
        });
    }

    @Test
    @DisplayName("and the audit log has a line for it")
    void theAuditLogHasALine() {
        signedOff("manager.raj");

        w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya");

        verify(w.audit).log(eq("hr.priya"), eq("APPROVAL_REOPENED"), eq("PAYROLL_APPROVAL"),
                contains("Reports of Raj sign-off by manager.raj withdrawn"));
    }

    @Test
    @DisplayName("the Reporting Manager who signed it off is told, after the commit, with the same sentence")
    void theSignerIsTold() {
        signedOff("manager.raj");

        w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya");

        ArgumentCaptor<DepartmentReopenedEvent> sent = ArgumentCaptor.forClass(DepartmentReopenedEvent.class);
        verify(w.events).publishEvent(sent.capture());
        DepartmentReopenedEvent e = sent.getValue();
        assertThat(e.runId()).isEqualTo(w.runId);
        assertThat(e.periodLabel()).isEqualTo("JUL 2026");
        assertThat(e.team()).isEqualTo("Reports of Raj");
        assertThat(e.signedOffBy()).isEqualTo("manager.raj");
        assertThat(e.what()).isEqualTo(WHAT);
    }

    @Test
    @DisplayName("a manager who removes a line from their own report's pay is not sent a notice about it, but it is still reopened")
    void noNoticeForTheirOwnChange() {
        signedOff("Manager.Raj");

        assertThat(w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "manager.raj")).isTrue();

        assertThat(raj().getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.PENDING);
        verify(w.events, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("an approval still waiting for its Reporting Manager is left alone: they have not seen the numbers yet")
    void aPendingApprovalIsLeftAlone() {
        assertThat(w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya")).isFalse();

        verify(w.events, never()).publishEvent(any(Object.class));
        assertThat(w.svc.getDecisionHistory(null, 100)).isEmpty();
    }

    @Test
    @DisplayName("a rejected approval stays rejected: it is already blocking, and its reason must not be lost")
    void aRejectedApprovalIsLeftAlone() {
        w.svc.rejectByManager(w.runId, RAJ, "manager.raj", "MANAGER", "LOP looks wrong");

        assertThat(w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya")).isFalse();

        assertThat(raj().getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.REJECTED);
        assertThat(raj().getRejectionReason()).isEqualTo("LOP looks wrong");
        verify(w.events, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("once the run is fully approved nothing is touched: from there the numbers are not changed at all")
    void nothingOnceTheRunIsApproved() {
        signedOff("manager.raj");
        w.run.setStatus(PayrollRunStatus.APPROVED);

        assertThat(w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya")).isFalse();

        assertThat(raj().getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.APPROVED);
    }

    @Test
    @DisplayName("someone with no employee record, or no approval row, is not an error")
    void noApprovalRowIsNotAnError() {
        assertThat(w.svc.reopenIfSignedOff(w.runId, "EMP-GONE", moved(), "hr.priya")).isFalse();
        assertThat(w.svc.reopenIfSignedOff(w.runId, null, moved(), "hr.priya")).isFalse();
    }

    @Test
    @DisplayName("only the approval of that person's Reporting Manager is reopened; the others stay signed off")
    void onlyThatReportingManager() {
        signedOff("manager.raj");
        w.svc.approveByManager(w.runId, FIN, "manager.fin", "MANAGER");

        w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya");

        assertThat(w.approval(FIN).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.APPROVED);
        assertThat(w.approval(FIN).getApprovedBy()).isEqualTo("manager.fin");
    }

    @Test
    @DisplayName("the sentence for someone who had no record before (their computation had failed) does not invent an old figure")
    void sentenceWithoutAnOldFigure() {
        PayrollApprovalService.FigureChange c = new PayrollApprovalService.FigureChange(
                "EMP-P", "Priya", null, new BigDecimal("59000"), "their pay was recalculated");

        assertThat(c.sentence()).isEqualTo("After the sign-off, Priya now has a net pay of ₹59,000: their pay was recalculated.");
    }

    @Test
    @DisplayName("without an event publisher (a bare test setup) the approval is still reopened")
    void worksWithoutAPublisher() {
        signedOff("manager.raj");
        ReflectionTestUtils.setField(w.svc, "events", null);

        assertThat(w.svc.reopenIfSignedOff(w.runId, "EMP-P", moved(), "hr.priya")).isTrue();
    }
}
