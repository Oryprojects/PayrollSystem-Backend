package com.ofps.service;

import com.ofps.model.PayrollAuditLog;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.util.Optional;
import java.util.UUID;

import static com.ofps.model.PayrollRunStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

/**
 * Unit tests for the 9-state payroll FSM (REDESIGN.md §2): the allowed-transition
 * map, server-side role gating, mandatory reasons on back-edges, SYSTEM-only
 * transitions, terminal PAID, and the immutable audit row per transition.
 *
 * Pure Mockito — no Spring context, no DB.
 */
@ExtendWith(MockitoExtension.class)
class PayrollRunFsmTest {

    @Mock private PayrollRunRepository runRepo;
    @Mock private PayrollAuditLogRepository auditRepo;

    private PayrollRunService service;
    private final UUID runId = UUID.randomUUID();
    private PayrollRun run;

    @BeforeEach
    void setUp() {
        service = new PayrollRunService(runRepo, auditRepo);
        run = new PayrollRun();
        run.setId(runId);
        lenient().when(runRepo.findById(runId)).thenReturn(Optional.of(run));
        lenient().when(runRepo.findByIdForUpdate(runId)).thenReturn(Optional.of(run));   // transitions take the row lock
        lenient().when(runRepo.save(any(PayrollRun.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(auditRepo.save(any(PayrollAuditLog.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private void given(PayrollRunStatus status) {
        run.setStatus(status);
    }

    // ── Legal transitions (happy path) ────────────────────────────────────────

    @Test
    @DisplayName("Happy path: DRAFT→REVIEW→LOCKED→PROCESSING→COMPUTED→REVIEW→APPROVED→PAYMENT_INITIATED→PAID")
    void happyPath_fullLifecycle() {
        given(DRAFT);
        assertThat(service.transitionStatus(runId, ATTENDANCE_REVIEW, null, "HR", null).getStatus())
                .isEqualTo(ATTENDANCE_REVIEW);
        assertThat(service.transitionStatus(runId, ATTENDANCE_LOCKED, null, "HR", null).getStatus())
                .isEqualTo(ATTENDANCE_LOCKED);
        assertThat(service.transitionStatus(runId, PROCESSING, null, "ADMIN", null).getStatus())
                .isEqualTo(PROCESSING);
        assertThat(service.systemTransition(runId, COMPUTED, "computation ok").getStatus())
                .isEqualTo(COMPUTED);
        assertThat(service.transitionStatus(runId, MANAGER_REVIEW, null, "HR", null).getStatus())
                .isEqualTo(MANAGER_REVIEW);
        assertThat(service.transitionStatus(runId, APPROVED, null, "MANAGER", null).getStatus())
                .isEqualTo(APPROVED);
        assertThat(service.transitionStatus(runId, PAYMENT_INITIATED, null, "ADMIN", null).getStatus())
                .isEqualTo(PAYMENT_INITIATED);
        assertThat(service.transitionStatus(runId, PAID, null, "ADMIN", null).getStatus())
                .isEqualTo(PAID);
    }

    @Test
    @DisplayName("Back-edges: admin unlock, system failure rollback, recompute, manager rejection")
    void backEdges_allowed() {
        given(ATTENDANCE_LOCKED);
        assertThat(service.transitionStatus(runId, DRAFT, null, "ADMIN", "unlock to re-sync").getStatus())
                .isEqualTo(DRAFT);

        given(PROCESSING);
        assertThat(service.systemTransition(runId, ATTENDANCE_LOCKED, "computation failed").getStatus())
                .isEqualTo(ATTENDANCE_LOCKED);

        given(COMPUTED);
        assertThat(service.transitionStatus(runId, PROCESSING, null, "ADMIN", null).getStatus())
                .isEqualTo(PROCESSING);

        given(MANAGER_REVIEW);
        assertThat(service.transitionStatus(runId, COMPUTED, null, "MANAGER", "numbers look wrong").getStatus())
                .isEqualTo(COMPUTED);
    }

    // ── Illegal transitions (not in the map) → IllegalStateException (409) ────

    @Test
    @DisplayName("Illegal transitions are rejected regardless of role")
    void illegalTransitions_rejected() {
        given(DRAFT);
        assertThatThrownBy(() -> service.transitionStatus(runId, PROCESSING, null, "ADMIN", null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.transitionStatus(runId, PAID, null, "ADMIN", null))
                .isInstanceOf(IllegalStateException.class);

        given(COMPUTED);
        assertThatThrownBy(() -> service.transitionStatus(runId, APPROVED, null, "ADMIN", null))
                .isInstanceOf(IllegalStateException.class);

        given(APPROVED);
        assertThatThrownBy(() -> service.transitionStatus(runId, COMPUTED, null, "ADMIN", null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("PAID is terminal — no transition out, even via systemTransition")
    void paid_isTerminal() {
        given(PAID);
        for (PayrollRunStatus target : PayrollRunStatus.values()) {
            if (target == PAID) continue;
            assertThatThrownBy(() -> service.transitionStatus(runId, target, null, "ADMIN", "x"))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> service.systemTransition(runId, target, "x"))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    // ── Role gating → AccessDeniedException (403) ─────────────────────────────

    @Test
    @DisplayName("DRAFT→ATTENDANCE_REVIEW and REVIEW→ATTENDANCE_LOCKED: HR/ADMIN allowed, MANAGER/EMPLOYEE denied")
    void reviewAndLockAttendance_roleGate() {
        // DRAFT → ATTENDANCE_REVIEW (HR submits synced attendance for review)
        given(DRAFT);
        assertThatThrownBy(() -> service.transitionStatus(runId, ATTENDANCE_REVIEW, null, "MANAGER", null))
                .isInstanceOf(AccessDeniedException.class);
        given(DRAFT);
        assertThatThrownBy(() -> service.transitionStatus(runId, ATTENDANCE_REVIEW, null, "EMPLOYEE", null))
                .isInstanceOf(AccessDeniedException.class);
        given(DRAFT);
        assertThat(service.transitionStatus(runId, ATTENDANCE_REVIEW, null, "ADMIN", null).getStatus())
                .isEqualTo(ATTENDANCE_REVIEW);

        // ATTENDANCE_REVIEW → ATTENDANCE_LOCKED (HR locks the reviewed attendance)
        given(ATTENDANCE_REVIEW);
        assertThatThrownBy(() -> service.transitionStatus(runId, ATTENDANCE_LOCKED, null, "MANAGER", null))
                .isInstanceOf(AccessDeniedException.class);
        given(ATTENDANCE_REVIEW);
        assertThat(service.transitionStatus(runId, ATTENDANCE_LOCKED, null, "HR", null).getStatus())
                .isEqualTo(ATTENDANCE_LOCKED);
    }

    @Test
    @DisplayName("Attendance-review rejection (ATTENDANCE_REVIEW→DRAFT) is HR/ADMIN and requires a reason")
    void reviewRejection_roleGateAndReason() {
        // MANAGER cannot reject a review back to DRAFT
        given(ATTENDANCE_REVIEW);
        assertThatThrownBy(() -> service.transitionStatus(runId, DRAFT, null, "MANAGER", "wrong"))
                .isInstanceOf(AccessDeniedException.class);
        // HR can, but only with a non-blank reason
        given(ATTENDANCE_REVIEW);
        assertThatThrownBy(() -> service.transitionStatus(runId, DRAFT, null, "HR", "  "))
                .isInstanceOf(IllegalArgumentException.class);
        given(ATTENDANCE_REVIEW);
        assertThat(service.transitionStatus(runId, DRAFT, null, "HR", "attendance needs re-sync").getStatus())
                .isEqualTo(DRAFT);
    }

    @Test
    @DisplayName("ATTENDANCE_LOCKED→DRAFT unlock and ATTENDANCE_LOCKED→PROCESSING are ADMIN-only")
    void adminOnlyEdges_roleGate() {
        given(ATTENDANCE_LOCKED);
        assertThatThrownBy(() -> service.transitionStatus(runId, DRAFT, null, "HR", "reason"))
                .isInstanceOf(AccessDeniedException.class);
        given(ATTENDANCE_LOCKED);
        assertThatThrownBy(() -> service.transitionStatus(runId, PROCESSING, null, "HR", null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("MANAGER_REVIEW→COMPUTED (rejection) is MANAGER-only; →APPROVED allows MANAGER and ADMIN")
    void managerReview_roleGate() {
        given(MANAGER_REVIEW);
        assertThatThrownBy(() -> service.transitionStatus(runId, COMPUTED, null, "ADMIN", "reason"))
                .isInstanceOf(AccessDeniedException.class);
        given(MANAGER_REVIEW);
        assertThatThrownBy(() -> service.transitionStatus(runId, APPROVED, null, "HR", null))
                .isInstanceOf(AccessDeniedException.class);
        given(MANAGER_REVIEW);
        assertThat(service.transitionStatus(runId, APPROVED, null, "ADMIN", null).getStatus())
                .isEqualTo(APPROVED);
    }

    @Test
    @DisplayName("SYSTEM-only transitions are NOT reachable with user roles (public PATCH path)")
    void systemOnly_notReachableWithUserRoles() {
        for (String role : new String[]{"ADMIN", "HR", "MANAGER", "EMPLOYEE"}) {
            given(PROCESSING);
            assertThatThrownBy(() -> service.transitionStatus(runId, COMPUTED, null, role, null))
                    .as("PROCESSING→COMPUTED must be SYSTEM-only (tried %s)", role)
                    .isInstanceOf(AccessDeniedException.class);
            given(PROCESSING);
            assertThatThrownBy(() -> service.transitionStatus(runId, ATTENDANCE_LOCKED, null, role, "x"))
                    .as("PROCESSING→ATTENDANCE_LOCKED must be SYSTEM-only (tried %s)", role)
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    @DisplayName("Null/unknown role is always denied for mapped transitions")
    void nullRole_denied() {
        given(DRAFT);
        assertThatThrownBy(() -> service.transitionStatus(runId, ATTENDANCE_REVIEW, null, null, null))
                .isInstanceOf(AccessDeniedException.class);
        given(DRAFT);
        assertThatThrownBy(() -> service.transitionStatus(runId, ATTENDANCE_REVIEW, null, "AUDITOR", null))
                .isInstanceOf(AccessDeniedException.class);
    }

    // ── Mandatory reasons → IllegalArgumentException (400) ────────────────────

    @Test
    @DisplayName("Manager rejection (MANAGER_REVIEW→COMPUTED) requires a non-blank reason")
    void managerRejection_requiresReason() {
        given(MANAGER_REVIEW);
        assertThatThrownBy(() -> service.transitionStatus(runId, COMPUTED, null, "MANAGER", null))
                .isInstanceOf(IllegalArgumentException.class);
        given(MANAGER_REVIEW);
        assertThatThrownBy(() -> service.transitionStatus(runId, COMPUTED, null, "MANAGER", "   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Admin unlock (ATTENDANCE_LOCKED→DRAFT) requires a non-blank reason")
    void adminUnlock_requiresReason() {
        given(ATTENDANCE_LOCKED);
        assertThatThrownBy(() -> service.transitionStatus(runId, DRAFT, null, "ADMIN", ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ── Audit log ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Every transition writes an audit row with from, to, actor and reason")
    void auditRow_writtenWithReason() {
        given(MANAGER_REVIEW);
        UUID actor = UUID.randomUUID();
        service.transitionStatus(runId, COMPUTED, actor, "MANAGER", "variance too high in Sales");

        ArgumentCaptor<PayrollAuditLog> captor = ArgumentCaptor.forClass(PayrollAuditLog.class);
        verify(auditRepo).save(captor.capture());
        PayrollAuditLog entry = captor.getValue();
        assertThat(entry.getRunId()).isEqualTo(runId);
        assertThat(entry.getFromStatus()).isEqualTo("MANAGER_REVIEW");
        assertThat(entry.getToStatus()).isEqualTo("COMPUTED");
        assertThat(entry.getActorId()).isEqualTo(actor);
        assertThat(entry.getNotes()).isEqualTo("variance too high in Sales");
        assertThat(entry.getPerformedAt()).isNotNull();
    }

    // Found 2026-12-09: Mark as paid sent twice at once ran the whole paid cascade twice (two PAID audit rows, every employee told
    // twice). Every move of a run goes through these two methods, so the row lock is taken here: the second request waits, then
    // finds the run already moved.
    @Test
    void everyMoveTakesTheRunsRowLock_notAPlainRead() {
        run.setStatus(PayrollRunStatus.PAYMENT_INITIATED);
        service.transitionStatus(runId, PayrollRunStatus.PAID, null, "ADMIN", null);

        org.mockito.Mockito.verify(runRepo).findByIdForUpdate(runId);
        org.mockito.Mockito.verify(runRepo, org.mockito.Mockito.never()).findById(runId);
    }

    @Test
    void aSecondMoveToTheSameStatusIsRefusedAndSaysWhy() {
        run.setStatus(PayrollRunStatus.PAID);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.transitionStatus(runId, PayrollRunStatus.PAID, null, "ADMIN", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("The run is PAID now")
                .hasMessageContaining("Refresh the page");
        org.mockito.Mockito.verify(auditRepo, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any(PayrollAuditLog.class));
    }
}
