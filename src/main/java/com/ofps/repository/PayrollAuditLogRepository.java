package com.ofps.repository;

import com.ofps.model.PayrollAuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PayrollAuditLogRepository extends JpaRepository<PayrollAuditLog, Long> {

    // Legacy query used by AdminPayrollController
    List<PayrollAuditLog> findByCycleIdOrderByPerformedAtDesc(Long cycleId);

    // Wizard: audit trail for a specific PayrollRun (UUID-keyed)
    List<PayrollAuditLog> findByRunIdOrderByPerformedAtDesc(UUID runId);

    /**
     * Every transition that LEFT a given status, newest first. Backs the HR attendance
     * review history: an HR decision is not a row of its own anywhere — it is recorded
     * only as the FSM transition out of ATTENDANCE_REVIEW (approve → ATTENDANCE_LOCKED,
     * reject → DRAFT), so the audit trail is the source of truth for it.
     */
    List<PayrollAuditLog> findByFromStatusOrderByPerformedAtDesc(String fromStatus);

    /**
     * Every row for one action tag (e.g. "PAID_RUN_DELETED_FOR_CORRECTION") — used by
     * PayrollInitiateService.suggestedPayMonth to tell "this month was genuinely never
     * run" apart from "this month WAS paid, then deliberately deleted via Correct a Paid
     * Month" once the run row itself no longer exists to say so.
     */
    List<PayrollAuditLog> findByAction(String action);
}
