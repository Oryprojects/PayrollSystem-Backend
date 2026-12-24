package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * One switch of an employee's tax regime, stamped with the moment it took effect. The regime itself lives on the
 * employee ({@code employees.tax_regime}) and is not tied to a financial year; this is the timestamped trail of how
 * it got there. The newest row is the current regime and "since when".
 */
@Entity
@Table(name = "tax_regime_history")
@Data
public class TaxRegimeHistory {

    /** HR approved the employee's regime change request. */
    public static final String SOURCE_REQUEST_APPROVED = "REQUEST_APPROVED";
    /** HR or Admin switched the regime directly from the employee's profile. */
    public static final String SOURCE_HR_OVERRIDE = "HR_OVERRIDE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    @Column(name = "from_regime", nullable = false)
    private String fromRegime;

    @Column(name = "to_regime", nullable = false)
    private String toRegime;

    @Column(name = "changed_at", nullable = false)
    private LocalDateTime changedAt;

    /** Username of whoever made it effective (the approving HR user, or the HR/Admin who overrode). */
    @Column(name = "changed_by")
    private String changedBy;

    @Column(nullable = false)
    private String source;

    /** Why: the employee's reason on an approved request, HR's reason on an override. */
    @Column(columnDefinition = "TEXT")
    private String reason;

    /** The approver's note on an approved request. */
    @Column(columnDefinition = "TEXT")
    private String note;

    @Column(name = "request_id")
    private Long requestId;
}
