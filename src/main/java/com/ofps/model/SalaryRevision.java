package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "salary_revisions")
@Data
public class SalaryRevision {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    @Column(name = "old_salary")
    private BigDecimal oldSalary;

    @Column(name = "new_salary")
    private BigDecimal newSalary;

    @Column(name = "old_annual_ctc")
    private BigDecimal oldAnnualCtc;

    @Column(name = "new_annual_ctc")
    private BigDecimal newAnnualCtc;

    private String reason;

    /** First pay cycle (its start date) the new figure applies to. Null for a profile edit, which takes effect at {@code changedAt}. */
    @Column(name = "effective_from")
    private LocalDate effectiveFrom;

    /**
     * {@link #SOURCE_PROFILE_EDIT} (HR/Admin edited the employee), {@link #SOURCE_INCREMENT} (an approved increment request) or
     * {@link #SOURCE_INCREMENT_REVERSAL} (HR/Admin took an approved increment back).
     */
    @Column(nullable = false, length = 30)
    private String source = SOURCE_PROFILE_EDIT;

    /** A wrongly typed figure put right before any payslip. Kept for HR and audit; it is not a raise and the employee is not shown it. */
    public static final String SOURCE_CORRECTION = "CORRECTION";

    /** Whether this row is part of the pay history the employee sees. */
    public boolean shownToEmployee() {
        return deletedAt == null && !SOURCE_CORRECTION.equals(source);
    }

    /** The compensation request that caused it, for an increment. */
    @Column(name = "request_id")
    private Long requestId;

    public static final String SOURCE_PROFILE_EDIT = "PROFILE_EDIT";
    public static final String SOURCE_INCREMENT = "INCREMENT";
    public static final String SOURCE_INCREMENT_REVERSAL = "INCREMENT_REVERSAL";
    /**
     * The company re-worked everyone's Monthly Gross from their CTC under the 2026-12-10 rule (CTC = gross + employer PF +
     * Rs 1,000 health insurance). Written once per employee by the data change, never by the application. Pay months before its
     * effective_from keep old_salary, the gross in force then; from it on the record's salary applies.
     */
    public static final String SOURCE_STRUCTURE_RULE = "STRUCTURE_RULE";

    @Column(name = "changed_by", nullable = false)
    private String changedBy;

    @Column(name = "changed_at")
    private LocalDateTime changedAt;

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
        LocalDateTime now = LocalDateTime.now();
        createdAt = now;
        updatedAt = now;
        if (changedAt == null) changedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
