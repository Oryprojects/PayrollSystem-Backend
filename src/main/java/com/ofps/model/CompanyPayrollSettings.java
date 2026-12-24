package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "company_payroll_settings")
public class CompanyPayrollSettings {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Pay period = period_start_day of (M-1) → attendance_cutoff_day of M.
    // LEGACY: the cycle is FIXED 21→20 and no longer read from
    // here; only attendance_cutoff_day is honoured (as an explicit override of
    // covered exactly once: start_day must equal cutoff_day + 1).
    @Column(name = "period_start_day")
    @Builder.Default
    private Integer periodStartDay = 21; // unused for cycle math — kept for schema compat

    @Column(name = "attendance_cutoff_day")
    @Builder.Default
    private Integer attendanceCutoffDay = 20; // operational freeze day (NOT the cycle end)

    @Column(name = "auto_sync_time")
    @Builder.Default
    private String autoSyncTime = "18:00";

    @Column(name = "hr_review_days")
    @Builder.Default
    private Integer hrReviewDays = 2;

    @Column(name = "payroll_processing_day")
    @Builder.Default
    private Integer payrollProcessingDay = 28;

    @Column(name = "salary_day_type")
    @Builder.Default
    private String salaryDayType = "LAST_WORKING_DAY";

    @Column(name = "auto_sync_enabled")
    @Builder.Default
    private Boolean autoSyncEnabled = true;

    @Column(name = "sync_retry_attempts")
    @Builder.Default
    private Integer syncRetryAttempts = 3;

    @Column(name = "sync_retry_gap_hours")
    @Builder.Default
    private Integer syncRetryGapHours = 2;

    @Column(name = "lop_formula")
    @Builder.Default
    private String lopFormula = "CALENDAR_DAYS";

    @Column(name = "alert_email_hr")
    @Builder.Default
    private String alertEmailHr = "hr@oryfolks.com";

    @Column(name = "alert_email_admin")
    @Builder.Default
    private String alertEmailAdmin = "admin@oryfolks.com";

    // ─── Payslip dispatch (change-set 7) ───────────────────────────────────────
    // Auto-email payslips on the salary day. OFF by default — HR opts in.
    @Column(name = "auto_dispatch_enabled")
    @Builder.Default
    private Boolean autoDispatchEnabled = false;

    // Per-employee PDF password scheme. "PAN" → PAN in uppercase (default);
    // "EMPID_DOB" → employeeId + DOB (ddMMyyyy). Small client decision, left as config.
    @Column(name = "payslip_password_scheme")
    @Builder.Default
    private String payslipPasswordScheme = "PAN";
}
