package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * The scalars that sit outside the slab ladder for one regime in one financial year:
 * standard deduction, §87A rebate, cess, and which regime is the default.
 */
@Data
@Entity
@Table(name = "income_tax_config")
public class IncomeTaxConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 12)
    private String regime;

    @Column(name = "financial_year", nullable = false, length = 10)
    private String financialYear;

    @Column(name = "standard_deduction", nullable = false, precision = 15, scale = 2)
    private BigDecimal standardDeduction;

    /** §87A: the maximum rebate available. */
    @Column(name = "rebate_max", nullable = false, precision = 15, scale = 2)
    private BigDecimal rebateMax;

    /** §87A: income at or below which the rebate applies. */
    @Column(name = "rebate_ceiling", nullable = false, precision = 15, scale = 2)
    private BigDecimal rebateCeiling;

    /**
     * Against WHAT the ceiling is measured — TAXABLE or GROSS.
     *
     * <p>A column rather than an assumption: the payroll engine measured it against taxable
     * income while the Taxes page measured it against gross, and the two silently produced
     * answers up to ₹62,400 apart on the same salary. Storing it means the question has one
     * visible answer that cannot be re-litigated by accident in a second file.
     */
    @Column(name = "rebate_basis", nullable = false, length = 10)
    private String rebateBasis = "TAXABLE";

    /** Cap tax at (income − ceiling) just above the rebate ceiling. */
    @Column(name = "marginal_relief", nullable = false)
    private Boolean marginalRelief = false;

    @Column(name = "cess_percent", nullable = false, precision = 5, scale = 2)
    private BigDecimal cessPercent = new BigDecimal("4.00");

    /** The regime applied to an employee who has not declared a choice. */
    @Column(name = "is_default_regime", nullable = false)
    private Boolean defaultRegime = false;

    @Column(name = "updated_by")
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();
}
