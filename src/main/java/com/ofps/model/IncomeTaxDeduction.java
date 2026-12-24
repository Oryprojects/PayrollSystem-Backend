package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One Old-Regime deduction limit for a financial year — the cap the engine applies to what
 * an employee declared under that section.
 *
 * <p>Editable configuration rather than a Java literal, for the same reason as
 * {@link IncomeTaxSlab}: these are Finance Act figures that change, and they were previously
 * hardcoded both in {@code TaxCalculationService} and again in the Taxes page, so the two
 * could drift and neither could be corrected without a deploy.
 */
@Data
@Entity
@Table(name = "income_tax_deductions")
public class IncomeTaxDeduction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "financial_year", nullable = false, length = 10)
    private String financialYear;

    /** Section code as the Act names it — 80C, 80D, 80CCD1B, 24B, 80E. */
    @Column(nullable = false, length = 20)
    private String section;

    @Column(nullable = false, length = 120)
    private String label;

    /**
     * The maximum claimable under this section, or NULL for no cap.
     *
     * <p>NULL and zero mean different things and must not be conflated: 80E interest is
     * uncapped (NULL), whereas zero would mean nothing is deductible at all.
     */
    @Column(name = "limit_amount", precision = 15, scale = 2)
    private BigDecimal limitAmount;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "display_order", nullable = false)
    private Integer displayOrder = 0;

    @Column(name = "is_active", nullable = false)
    private Boolean active = true;

    @Column(name = "updated_by")
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();
}
