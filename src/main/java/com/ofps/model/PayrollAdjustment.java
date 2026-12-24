package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A per-employee, per-run pay adjustment (manager bonus / incentive / arrears),
 * layered on top of the CTC-computed payroll_records. Additive: stored here and
 * folded into the computation in a later step.
 */
@Entity
@Table(name = "payroll_adjustments")
@Data
public class PayrollAdjustment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "employee_id", nullable = false, length = 50)
    private String employeeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 20)
    private AdjustmentType type;

    @Column(name = "amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    @Column(name = "reason", columnDefinition = "TEXT")
    private String reason;

    @Column(name = "created_by", length = 255)
    private String createdBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /**
     * Not stored. Whether the person asking may remove this line, filled in by the list endpoint so the screen offers Remove only
     * where the server would accept it. False for the arrears a raise produced, when the caller is a manager.
     */
    @Transient
    private Boolean canRemove;

    public enum AdjustmentType { BONUS, INCENTIVE, ARREARS }
}
