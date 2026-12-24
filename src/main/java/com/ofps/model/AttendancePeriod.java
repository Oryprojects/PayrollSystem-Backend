package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Tracks each payroll attendance period.
 * Pay period: 21st of previous month → 20th of current month.
 * Working days: Mon-Fri only (Sat/Sun excluded).
 */
@Entity
@Table(name = "attendance_periods")
@Data
public class AttendancePeriod {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ─── Period Identity ──────────────────────────────────────────────────────

    @Column(nullable = false, length = 20)
    private String payMonth;   // "January"

    @Column(nullable = false)
    private Integer payYear;   // 2026

    private LocalDate periodStart;   // 26 Dec 2025
    private LocalDate periodEnd;     // 25 Jan 2026

    // ─── Working Days (Mon-Fri only) ──────────────────────────────────────────

    private Integer workingDaysInPeriod;  // Mon-Fri count only
    private LocalDate salaryDay;          // Last Mon-Fri of pay month

    // ─── Workflow Status ──────────────────────────────────────────────────────

    /**
     * PENDING_REVIEW → APPROVED → LOCKED
     * LOCKED means payroll has already been processed.
     */
    @Column(length = 20)
    private String status = "PENDING_REVIEW";

    // ─── Sync Metadata ────────────────────────────────────────────────────────

    @Column(length = 30)
    private String syncSource;       // "API_AUTO", "API_MANUAL", "EXCEL", "MANUAL"

    private Integer syncAttempts = 0;
    private LocalDateTime lastSyncAttempt;
    private LocalDateTime syncedAt;

    @Column(length = 100)
    private String syncedBy;         // "SYSTEM" or HR user email

    // ─── Approval Metadata ────────────────────────────────────────────────────

    private LocalDateTime approvedAt;

    @Column(length = 100)
    private String approvedBy;

    // ─── Aggregate Stats ──────────────────────────────────────────────────────

    private Integer totalEmployees;
    private Integer totalPresentDays;
    private Integer totalAbsentDays;
    private Double totalLopDays;
    private BigDecimal totalLopAmount;

    // ─── Alerting ─────────────────────────────────────────────────────────────

    private Boolean alertSent = false;

    @Column(length = 1000)
    private String notes;

    // ─── Submission Metadata ──────────────────────────────────────────────────

    private String submittedBy;

    private java.time.LocalDateTime submittedForApprovalAt;

    private String rejectionReason;

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
