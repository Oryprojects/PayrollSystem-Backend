package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "payroll_records")
public class PayrollRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cycle_id")
    private Long cycleId;

    @Column(name = "run_id")
    private java.util.UUID runId;

    @Column(name = "lop_formula_key", length = 100)
    private String lopFormulaKey;

    @Column(name = "net_gross_after_lop")
    private BigDecimal netGrossAfterLop;

    @Column(name = "computation_status", length = 20)
    private String computationStatus = "COMPUTED";

    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    @Column(name = "computed_at")
    private LocalDateTime computedAt;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    @Column(name = "month", nullable = false)
    private String month;

    @Column(name = "year", nullable = false)
    private Integer year;

    @Column(name = "pay_date")
    private LocalDate payDate;

    @Column(name = "cycle_days")
    private Integer cycleDays;

    @Column(name = "present_days")
    private Double presentDays;

    @Column(name = "lop_days")
    private Double lopDays;

    // EARNINGS
    @Column(name = "basic")
    private BigDecimal basic;

    @Column(name = "hra")
    private BigDecimal hra;

    @Column(name = "da")
    private BigDecimal da;

    @Column(name = "conveyance")
    private BigDecimal conveyance;

    @Column(name = "medical")
    private BigDecimal medical;

    @Column(name = "special_allowance")
    private BigDecimal specialAllowance;

    @Column(name = "performance_allowance")
    private BigDecimal performanceAllowance;

    @Column(name = "arrears")
    private BigDecimal arrears;

    @Column(name = "bonus")
    private BigDecimal bonus;

    @Column(name = "gross_earnings")
    private BigDecimal grossEarnings;

    /**
     * The whole month's gross the record was worked out on: before any cut for joining or leaving part-way, and without bonus,
     * allowance or arrears (V109). NULL on records computed before it was kept.
     */
    @Column(name = "full_month_gross")
    private BigDecimal fullMonthGross;

    // DEDUCTIONS
    @Column(name = "pf")
    private BigDecimal pf;

    @Column(name = "professional_tax")
    private BigDecimal professionalTax;

    @Column(name = "tds")
    private BigDecimal tds;

    @Column(name = "esi")
    private BigDecimal esi;

    @Column(name = "health_insurance")
    private BigDecimal healthInsurance;

    // EMPLOYER CONTRIBUTIONS — informational only, never subtracted from gross/net.
    @Column(name = "employer_pf")
    private BigDecimal employerPf;

    @Column(name = "employer_esi")
    private BigDecimal employerEsi;

    @Column(name = "lop_amount")
    private BigDecimal lopAmount;

    /** Optional one-run monthly CTC override (in-review correction engine); NULL = use master CTC. */
    @Column(name = "ctc_override_monthly")
    private BigDecimal ctcOverrideMonthly;

    @Column(name = "total_deductions")
    private BigDecimal totalDeductions;

    @Column(name = "net_pay")
    private BigDecimal netPay;

    // STATUS
    @Column(name = "status", length = 20)
    @Builder.Default
    private String status = "Pending"; // Pending, Calculated, Modified, Locked

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "modified_by")
    private String modifiedBy;

    @Column(name = "modified_at")
    private LocalDateTime modifiedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
