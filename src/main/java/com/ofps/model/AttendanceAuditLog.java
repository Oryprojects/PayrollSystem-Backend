package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "attendance_audit_log")
public class AttendanceAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ── Payroll-wizard fields (Step 3 HR Review) ──────────────────────────────
    @Column(name = "run_id")
    private UUID runId;

    @Column(name = "record_id", nullable = false)
    private Long recordId;

    @Column(name = "field_changed", length = 100)
    private String fieldChanged;

    @Column(name = "original_value", columnDefinition = "TEXT")
    private String originalValue;

    @Column(name = "new_value", columnDefinition = "TEXT")
    private String newValue;

    @Column(name = "actor_name", length = 255)
    private String actorName;

    @Column(name = "action", nullable = false)
    private String action;

    // ── Legacy fields (used by old attendance approval flow) ──────────────────
    @Column(name = "performed_by", length = 255)
    private String performedBy;

    @Column(name = "performed_at")
    private LocalDateTime performedAt;

    @Column(name = "remarks", length = 500)
    private String remarks;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
}
