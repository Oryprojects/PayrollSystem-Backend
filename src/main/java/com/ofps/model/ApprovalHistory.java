package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * One immutable row per approve/reject decision, across every approval domain
 * (see V46__approval_history.sql for the reasoning).
 *
 * <p>Append-only by contract: nothing in the codebase may update or delete a row here.
 * The live entity (the profile request, the payroll approval, …) answers "what
 * is the state now?"; this answers "who decided what, when, and why?" — and it keeps
 * answering after the state moves on, which the live rows cannot.
 *
 * <p>{@code reason} is mandatory on REJECTED and REVOKED (enforced in
 * {@link com.ofps.service.ApprovalHistoryService} and again by a DB CHECK) and optional
 * but recorded on APPROVED.
 */
@Entity
@Table(name = "approval_history")
@Data
public class ApprovalHistory {

    /** Approval domains. Mirrors the CHECK constraint in V46 (as amended by later
     *  migrations — see V75 for the removal of the retired LOAN domain). */
    public enum Domain {
        PROFILE_UPDATE,
        PAYROLL_DEPARTMENT,
        ATTENDANCE_REVIEW,
        ATTENDANCE_PERIOD,
        ATTENDANCE_RECORD,
        INVESTMENT_PROOF,
        EMPLOYEE_DOCUMENT,
        TAX_REGIME_CHANGE,
        SALARY_STRUCTURE_CHANGE,
        COMPENSATION_REQUEST
    }

    /** RESET is not a decision on the request itself — it clears a rejection so the
     *  approver can look again. Recorded because "who un-blocked this?" is audit-relevant.
     *  REVOKED takes back something that was APPROVED (V103), and like a rejection it needs a reason. */
    public enum Decision {
        APPROVED,
        REJECTED,
        RESET,
        REVOKED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "domain", nullable = false, length = 40)
    private Domain domain;

    /** Id of the decided entity, as text — these are a mix of BIGSERIAL and UUID. */
    @Column(name = "entity_id", nullable = false, length = 64)
    private String entityId;

    /** Human label for the entity, e.g. "Phone Number" or "JUL 2026". */
    @Column(name = "entity_label", length = 255)
    private String entityLabel;

    /** Whose request it was. Null where the decision is not about one person
     *  (a payroll department sign-off covers many). */
    @Column(name = "subject_employee_id", length = 50)
    private String subjectEmployeeId;

    @Column(name = "subject_name", length = 150)
    private String subjectName;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false, length = 20)
    private Decision decision;

    @Column(name = "reason", columnDefinition = "TEXT")
    private String reason;

    /** What was decided, in words — e.g. "Phone: '9000' -> '9001'". */
    @Column(name = "detail", columnDefinition = "TEXT")
    private String detail;

    @Column(name = "decided_by", nullable = false, length = 150)
    private String decidedBy;

    @Column(name = "decided_by_role", length = 30)
    private String decidedByRole;

    @Column(name = "decided_at", nullable = false)
    private LocalDateTime decidedAt;

    @PrePersist
    protected void onCreate() {
        if (decidedAt == null) decidedAt = LocalDateTime.now();
    }
}
