package com.ofps.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One manager's approval of their own reports within a department's payroll approval. A department whose people report to two
 * managers turns APPROVED only when each of them has one of these. Deleted with the approval row it belongs to (V108).
 */
@Entity
@Table(name = "payroll_approval_signoffs",
       uniqueConstraints = @UniqueConstraint(columnNames = {"approval_id", "manager_email"}))
@Data
@NoArgsConstructor
public class PayrollApprovalSignOff {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "approval_id", nullable = false)
    private UUID approvalId;

    /** The manager's login e-mail, lower case. */
    @Column(name = "manager_email", nullable = false)
    private String managerEmail;

    /** The name recorded as the actor, as in {@code payroll_approvals.approved_by}. */
    @Column(name = "signed_by", nullable = false)
    private String signedBy;

    @Column(name = "signed_at", nullable = false)
    private LocalDateTime signedAt;

    public PayrollApprovalSignOff(UUID approvalId, String managerEmail, String signedBy, LocalDateTime signedAt) {
        this.approvalId = approvalId;
        this.managerEmail = managerEmail;
        this.signedBy = signedBy;
        this.signedAt = signedAt;
    }
}
