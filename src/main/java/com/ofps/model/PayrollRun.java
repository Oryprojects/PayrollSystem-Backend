package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "payroll_runs")
@Data
public class PayrollRun {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    // ── Wizard fields (authoritative date/period identifiers) ─────────────
    @Column(name = "period_label", length = 20)
    private String periodLabel;         // e.g. "JAN 2025"

    @Column(name = "cycle_start")
    private LocalDate cycleStart;

    @Column(name = "cycle_end")
    private LocalDate cycleEnd;

    @Column(name = "pay_date")
    private LocalDate payDate;

    @Column(name = "created_by")
    private UUID createdBy;

    // ── FSM status ─────────────────────────────────────────────────────────
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PayrollRunStatus status = PayrollRunStatus.DRAFT;

    // ── Legacy fields (kept for backward compatibility) ────────────────────
    private String month;

    private Integer year;

    private Integer totalEmployees = 0;

    private BigDecimal totalGrossPay = BigDecimal.ZERO;

    private BigDecimal totalDeductions = BigDecimal.ZERO;

    private BigDecimal totalNetPay = BigDecimal.ZERO;

    private String processedBy;

    @Column(name = "initiated_by")
    private String initiatedBy;

    @Column(name = "approved_by")
    private String approvedBy;

    private LocalDateTime processedAt;

    private LocalDateTime lockedAt;

    @Column(name = "finalized_at")
    private LocalDateTime finalizedAt;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    // ── Not persisted — enriched by PayrollRunController#listRuns so the Payroll
    // History / Payroll Approvals tables can show "Rejected — needs fixes" with a
    // reason instead of a bare "Manager approval" label that looks still-pending.
    // A rejected department blocks the run at MANAGER_REVIEW rather than bouncing
    // its status (see PayrollApprovalService.rejectByManager) — this field is the
    // only signal the run list has that something needs attention (QA bug RUN-016).
    @Transient
    private Boolean hasRejectedDepartment;

    @Transient
    private String rejectionReason;

    /**
     * The earlier month (e.g. "OCT 2026") that is still unpaid and so holds this run back; null when nothing does.
     * Set on the run list only (see PayrollMonthOrder), so the screen can say "on hold" instead of showing a status the run
     * cannot act on.
     */
    @Transient
    private String heldBy;

    /** The day the money went out, as the Admin recorded it when marking the run PAID; null on a run paid before V111. */
    @Column(name = "payment_date")
    private LocalDate paymentDate;

    /** The bank's reference for the payment (NEFT batch / UTR), recorded with {@link #paymentDate}; may be null. */
    @Column(name = "payment_reference", length = 60)
    private String paymentReference;
}
