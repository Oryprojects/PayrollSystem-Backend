package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

@Entity
@Table(name = "company_settings")
@Data
public class CompanySettings {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ─── Company Profile ─────────────────────────────────────────────────────
    @Column(nullable = false)
    private String companyName;
    private String legalName;
    private String industry;
    private String address = "D.No 25/11/123, Savithri Nagar 3rd Street";
    private String addressLine2 = "Vedayapalem";
    private String city = "Nellore";
    private String stateName = "Andhra Pradesh";
    private String pincode = "524004";
    private String country = "India";
    private String email;
    private String phone;
    private String website;

    // ─── Tax Identifiers ─────────────────────────────────────────────────────
    private String panNumber;
    private String tanNumber;
    private String gstin;
    private String cin;

    // ─── Payroll Configuration ────────────────────────────────────────────────
    private String payFrequency = "Monthly";
    private String payDay;
    private Boolean autoTaxCalculation = true;
    private Boolean includePerformanceBonus = true;
    private Boolean proRataForNewJoiners = true;

    // ─── LOP Calculation Method (legacy display field) ────────────────────────
    @Column(columnDefinition = "VARCHAR(20) DEFAULT 'CALENDAR_DAYS'")
    private String lopCalculationMethod = "CALENDAR_DAYS";

    // ─── PF Policy ────────────────────────────────────────────────────────────
    // FALSE (default): PF = 12% × full (Basic + DA), no wage ceiling.
    // TRUE: cap PF-eligible wages at the statutory ₹15,000 base (→ ₹1,800/month).
    @Column(name = "pf_apply_statutory_ceiling")
    private Boolean pfApplyStatutoryCeiling = true;
    // ─── LOP formula (fixed — REDESIGN.md §3.3) ────────────────────────────────
    // CALENDAR_DAYS only — WORKING_DAYS/FIXED_30 retired by management decision
    // 2026-07-22. Read by com.ofps.service.calc.LopCalculator, the single LOP
    // entry point, which now ignores this value entirely.
    @Column(name = "lop_formula", columnDefinition = "VARCHAR(20) DEFAULT 'CALENDAR_DAYS'")
    private String lopFormula = "CALENDAR_DAYS";

    // ─── ESI policy flag (REDESIGN.md §3.2 — ESI is zero by company policy) ───
    @Column(name = "esi_enabled", columnDefinition = "BOOLEAN DEFAULT FALSE")
    private Boolean esiEnabled = false;

    // ─── Tax regime declaration window ─────────────────────────────────────────
    // Admin-configurable global window during which employees may self-declare
    // their Old/New regime choice for the financial year (Income-tax rule: the
    // declaration is fixed for the employer once made or once the window closes).
    // Null = window not configured — self-service declaration stays closed.
    @Column(name = "tax_window_start")
    private LocalDate taxWindowStart;
    @Column(name = "tax_window_end")
    private LocalDate taxWindowEnd;

    // ─── Payroll Scheduler / Attendance Cutoff ────────────────────────────────
    private Integer attendanceCutoffDay = 20;   // no longer read: the cutoff is the last day of the chosen pay cycle
    // Working days HR has after the cutoff to finish the attendance review: 2, 1 or 0 (none).
    @Column(name = "hr_review_days")
    private Integer hrReviewDays = 2;
    private Boolean autoSyncEnabled = true;
    private Integer syncRetryAttempts = 3;
    private Integer syncRetryGapHours = 2;
    private String payrollAlertEmail;

    // ─── Work Hours ───────────────────────────────────────────────────────────
    private String workStartTime = "09:00";
    private String workEndTime = "18:00";
    private String lateArrivalAfter = "09:15";

    // ─── Work Days / Half-Day Cutoff (Attendance tab — UI-editable, not yet
    // consumed by any computation; LopCalculator/PayPeriodCalculator hardcode
    // Mon-Fri per REDESIGN.md §3.4, a deliberate fixed rule). Persisted honestly
    // so saving Settings after touching either control no longer fails the whole
    // shared PUT with an unrecognized-property error (fixed 2026-08-21). ───────
    @Convert(converter = WorkDaysConverter.class)
    @Column(name = "work_days")
    private List<String> workDays;
    @Column(name = "half_day_cutoff")
    private String halfDayCutoff;

    // ─── Probation Policy ─────────────────────────────────────────────────────
    private Integer probationMonths = 6;
    private Boolean pfDuringProbation = false;
    /** PF for employees whose employment type is Intern — OFF by default: interns are not PF-eligible unless the company opts them in. */
    private Boolean pfForInterns = false;
    private Boolean ptDuringProbation = true;
    private Boolean autoConfirmAfterProbation = true;

    // ─── Raise eligibility (V118) ─── saved through /api/settings/raise-policy only, so it is not part of the settings payload.
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Boolean raiseDuringProbation = false;
    /** ANNIVERSARY (each person's own) or FIXED_CYCLE (one company month). */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String appraisalModel = "ANNIVERSARY";
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Integer appraisalMonth = 4;

    // ─── Payroll Approvals ────────────────────────────────────────────────────
    private Boolean attendanceApprovalRequired = true;
    private Boolean lockAfterPayroll = true;
    private Boolean allowCorrectionsAfterLock = false;

    // ─── Compensation pay structure ───────────────────────────────────────────
    // The structure itself is the table compensation_pay_types (V106). Here is only who last changed it, when, and the reason they
    // gave (V105). Kept out of the general settings JSON on purpose (@JsonIgnore): they are read and written only by
    // CompensationStructure, so saving the rest of Settings can neither carry a stale copy of them nor change them.
    /** Who last changed the pay structure, when, and the reason they gave (V105). Null until the first change. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "compensation_policy_changed_by", length = 100)
    private String compensationPolicyChangedBy;
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "compensation_policy_changed_at")
    private LocalDateTime compensationPolicyChangedAt;
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "compensation_policy_change_reason", length = 500)
    private String compensationPolicyChangeReason;

    // ─── Notifications ────────────────────────────────────────────────────────
    private Boolean emailNotifications = true;
    private Boolean payRunCompletionAlerts = true;
    private Boolean approvalRequests = true;
    private Boolean taxFilingReminders = true;
    private Boolean notifyAttendanceSynced = true;
    private Boolean notifyAttendanceApproved = true;
    private Boolean notifyPayslipGenerated = true;
    private Boolean notifySyncFailure = true;
    private Boolean notifyPayrollProcessed = true;
    private Boolean dailyReminders = false;

    // ─── Alert Recipients ─────────────────────────────────────────────────────
    private String hrAlertEmail = "hr@oryfolks.com";
    private String adminAlertEmail = "admin@oryfolks.com";
    private String syncFailureAlertEmail = "admin@oryfolks.com";

    // ─── SMTP Configuration ───────────────────────────────────────────────────
    private String smtpHost = "smtp.gmail.com";
    private Integer smtpPort = 587;
    private String smtpUsername;
    // Never serialise the SMTP password back to any client (write-only); it can be
    // set via PUT but is never returned on GET. This lets HR safely read settings.
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    @Column(length = 512)
    private String smtpPassword;
    private String fromEmail = "noreply@oryfolks.com";
    private String fromName  = "OryFolks Payroll";

    // ─── Tax / TDS ────────────────────────────────────────────────────────────
    private String taxRegime = "OLD";

    // ─── Security ─────────────────────────────────────────────────────────────
    private Boolean twoFactorAuth = false;
    private Integer sessionTimeout = 30;   // minutes (15, 30, 60, 120, 240)
    private Boolean auditLogging = true;

    // ─── Metadata ─────────────────────────────────────────────────────────────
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

    /** Stores {@code workDays} as a single comma-separated VARCHAR column. */
    static class WorkDaysConverter implements jakarta.persistence.AttributeConverter<List<String>, String> {
        @Override
        public String convertToDatabaseColumn(List<String> attribute) {
            return attribute == null ? null : String.join(",", attribute);
        }

        @Override
        public List<String> convertToEntityAttribute(String dbData) {
            if (dbData == null || dbData.isBlank()) return null;
            return Arrays.stream(dbData.split(",")).map(String::trim).collect(Collectors.toList());
        }
    }
}
