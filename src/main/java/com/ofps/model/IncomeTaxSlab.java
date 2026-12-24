package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One band of the income-tax ladder for a regime in a financial year.
 *
 * <p>Editable configuration rather than a Java literal, because the rates change with
 * every Finance Act. Keyed by (regime, financialYear) so a closed year keeps the ladder
 * it was actually run under — reissuing an old payslip must not restate it under this
 * year's rates.
 */
@Data
@Entity
@Table(name = "income_tax_slabs")
public class IncomeTaxSlab {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** NEW | OLD */
    @Column(nullable = false, length = 12)
    private String regime;

    @Column(name = "financial_year", nullable = false, length = 10)
    private String financialYear;

    @Column(name = "min_income", nullable = false, precision = 15, scale = 2)
    private BigDecimal minIncome;

    /** NULL on the highest band — no upper limit. */
    @Column(name = "max_income", precision = 15, scale = 2)
    private BigDecimal maxIncome;

    @Column(name = "rate_percent", nullable = false, precision = 5, scale = 2)
    private BigDecimal ratePercent;

    @Column(name = "is_active", nullable = false)
    private Boolean active = true;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
