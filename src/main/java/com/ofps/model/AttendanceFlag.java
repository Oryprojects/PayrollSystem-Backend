package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** A manager's "this attendance looks wrong" flag, kept as a real HR queue entry (MGR-ATT-003). */
@Entity
@Table(name = "attendance_flags")
@Data
public class AttendanceFlag {

    public static final String OPEN = "OPEN";
    public static final String RESOLVED = "RESOLVED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    @Column(name = "employee_name")
    private String employeeName;

    private String department;

    /** The period exactly as the manager chose it, e.g. "July 2026". */
    @Column(name = "period_label", nullable = false)
    private String periodLabel;

    @Column(name = "period_month")
    private String periodMonth;

    @Column(name = "period_year")
    private Integer periodYear;

    @Column(name = "manager_email", nullable = false)
    private String managerEmail;

    @Column(name = "manager_note", nullable = false, columnDefinition = "TEXT")
    private String managerNote;

    @Column(nullable = false)
    private String status = OPEN;

    @Column(name = "resolved_by")
    private String resolvedBy;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @Column(name = "resolution_note", columnDefinition = "TEXT")
    private String resolutionNote;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "updated_by")
    private String updatedBy;

    private Integer version = 0;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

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
