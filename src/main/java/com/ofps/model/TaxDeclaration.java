package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.ofps.config.SystemZoneDateTimeSerializer;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "tax_declarations",
       uniqueConstraints = @UniqueConstraint(columnNames = {"employee_id", "financial_year"}))
public class TaxDeclaration {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    @Column(name = "financial_year", nullable = false)
    private String financialYear; // e.g. "2025-26"

    @Column(nullable = false)
    private String regime = "NEW_REGIME"; // "OLD_REGIME" or "NEW_REGIME"

    // ── Old-regime investment declarations ──────────────────────────────────
    @Column(name = "section_80c")
    private BigDecimal section80c = BigDecimal.ZERO;     // PF + ELSS + PPF + LIC etc. cap ₹1.5L

    @Column(name = "section_80d")
    private BigDecimal section80d = BigDecimal.ZERO;     // Health insurance premium cap ₹25K

    @Column(name = "hra_rent_paid")
    private BigDecimal hraRentPaid = BigDecimal.ZERO;    // Monthly rent paid (₹)

    @Column(name = "is_metro_city")
    private Boolean isMetroCity = false;         // Metro → 50% of basic, else 40%

    @Column(name = "nps_80ccd")
    private BigDecimal nps80ccd = BigDecimal.ZERO;       // Own NPS contribution 80CCD(1B) cap ₹50K

    @Column(name = "home_loan_interest_24b")
    private BigDecimal homeLoanInterest24b = BigDecimal.ZERO; // Home-loan interest 24(b) cap ₹2L

    @Column(name = "section_80e")
    private BigDecimal section80e = BigDecimal.ZERO;     // Education loan interest (no cap)

    @Column(name = "other_deductions")
    private BigDecimal otherDeductions = BigDecimal.ZERO;

    // ── New-regime specific ─────────────────────────────────────────────────
    @Column(name = "employer_nps_80ccd2")
    private BigDecimal employerNps80ccd2 = BigDecimal.ZERO;  // Employer NPS contrib 80CCD(2)

    // Serialised with an explicit zone so the browser shows the true time (BUG-006).
    @JsonSerialize(using = SystemZoneDateTimeSerializer.class)
    @Column(name = "declared_at")
    private LocalDateTime declaredAt;

    @JsonSerialize(using = SystemZoneDateTimeSerializer.class)
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void onPersist() {
        declaredAt = LocalDateTime.now();
        updatedAt  = LocalDateTime.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
