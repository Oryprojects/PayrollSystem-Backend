package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "attendance_records")
public class AttendanceRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ── Cycle link (new aggregate model) ─────────────────────────────────────
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cycle_id")
    private AttendanceCycle cycle;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    // ── Cycle-level aggregate fields (used by PayrollService) ─────────────────
    @Column(name = "present_days")
    private Double presentDays;

    @Column(name = "absent_days")
    private Double absentDays;

    @Column(name = "cl_days")
    private Double clDays;

    @Column(name = "sl_days")
    private Double slDays;

    @Column(name = "el_days")
    private Double elDays;

    @Column(name = "lop_days")
    private Double lopDays;

    @Column(name = "ot_hours")
    private Double otHours;

    @Column(name = "late_marks")
    private Integer lateMarks;

    @Column(name = "remarks", length = 500)
    private String remarks;

    // ── Legacy daily-record fields (used by AttendanceSyncService & HRController)
    // Kept for backward compatibility with Excel import & HRMS sync pipeline.
    @Column(name = "employee_name")
    private String employeeName;

    @Column(name = "attendance_date")
    private LocalDate attendanceDate;

    @Column(name = "status", nullable = false)
    @Builder.Default
    private String status = "Pending";

    @Column(name = "check_in")
    private String checkIn;

    @Column(name = "check_out")
    private String checkOut;

    @Column(name = "hours_worked")
    private String hoursWorked;

    @Column(name = "source")
    private String source;

    @Column(name = "synced_at")
    private LocalDateTime syncedAt;

    // ── Approval tracking ─────────────────────────────────────────────────────
    @Column(name = "approved_by")
    private String approvedBy;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;
}

