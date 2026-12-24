package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "payroll_attendance_records",
       uniqueConstraints = @UniqueConstraint(columnNames = {"run_id", "employee_id"}))
@Data
public class PayrollAttendanceRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "employee_id", nullable = false, length = 50)
    private String employeeId;

    @Column(name = "employee_name")
    private String employeeName;

    @Column(name = "department", length = 255)
    private String department;

    @Column(name = "total_working_days")
    private Integer totalWorkingDays;

    // ── Full day-type breakdown (V35) ────────────────────────────────────────
    /** Calendar days in the pay cycle (e.g. 30/31). */
    @Column(name = "total_month_days")
    private Integer totalMonthDays;

    /** Saturdays + Sundays inside the cycle (per HRMS WO codes when available). */
    @Column(name = "week_off_days")
    private Integer weekOffDays;

    /** Company/public holidays inside the cycle (per HRMS PH/H codes). */
    @Column(name = "public_holiday_days")
    private Integer publicHolidayDays;

    // presentDays/lopDays are fractional (not Integer) because a half-day ("HL")
    // code splits into exactly 0.5 present + 0.5 LOP — rounding either side to a
    // whole day either double-credits (round both up) or silently drops the day
    // (integer-divide halfDays/2 with nothing added to present). Found 2026-09-11:
    // an employee with a single half-day in a cycle was being charged a FULL LOP
    // day instead of half, overcharging their pay. Never round this away.
    @Column(name = "present_days")
    private Double presentDays;

    /** PAID LEAVE days (HRMS "A" / absent = allocated paid leave): full 'A' days + half of each paid half-day
     *  ("HP"). Fractional, so Present + LOP + Paid leave still lands exactly on the working days. Never
     *  reduces pay; only lopDays does. (Column and field keep the historical name "absent".) */
    @Column(name = "absent_days")
    private Double absentDays;

    /** Half-days whose OTHER half is LOP ("HL"): each = 0.5 present + 0.5 LOP (pay reduced by half a day). */
    @Column(name = "half_days")
    private Integer halfDays;

    /** Count of half-days whose OTHER half is paid leave ("HP"): each = 0.5 present + 0.5 paid leave (already
     *  included in absentDays), NO pay deduction. Kept as its own counter for transparency/audit. */
    @Column(name = "paid_half_days", nullable = false, columnDefinition = "INTEGER DEFAULT 0")
    private Integer paidHalfDays = 0;

    @Column(name = "wfh_days")
    private Integer wfhDays;

    @Column(name = "leave_days")
    private Integer leaveDays;

    @Column(name = "lop_days")
    private Double lopDays;

    @Column(name = "sync_source", length = 30)
    private String syncSource;

    @Column(name = "anomaly", nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
    private boolean anomaly = false;

    @Column(name = "anomaly_reason", columnDefinition = "TEXT")
    private String anomalyReason;

    @Column(name = "notes", length = 500)
    private String notes;

    @CreationTimestamp
    @Column(name = "synced_at", updatable = false)
    private LocalDateTime syncedAt;

    // ── Soft-delete fields (set by HR Review) ────────────────────────────────
    @Column(name = "deleted", nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
    private boolean deleted = false;

    @Column(name = "deleted_by", length = 255)
    private String deletedBy;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    // ── Edit-tracking fields (set on inline edit) ─────────────────────────────
    @Column(name = "edited", nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
    private boolean edited = false;

    @Column(name = "edited_by", length = 255)
    private String editedBy;

    @Column(name = "edited_at")
    private LocalDateTime editedAt;

    // ── Derived figures (never stored — always consistent with lop_days) ─────
    /** Pay days = calendar days of the month − LOP days. Fractional (a half-day LOP
     *  is exactly 0.5 days' pay, not rounded to a whole day either way). */
    @Transient
    public Double getPayDays() {
        if (totalMonthDays == null) return null;
        return Math.max(0.0, totalMonthDays - (lopDays != null ? lopDays : 0.0));
    }

    /** Deduction days = LOP days (the only unpaid days in the cycle). */
    @Transient
    public Double getDeductionDays() {
        return lopDays != null ? lopDays : 0.0;
    }
}
