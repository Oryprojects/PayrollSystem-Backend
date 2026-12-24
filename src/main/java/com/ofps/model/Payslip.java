package com.ofps.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Data
@Entity
@Table(name = "payslips")
public class Payslip {

    /**
     * Not stored: set on the employee's own payslip list and detail for the first month calculated on a revised salary, so the
     * screen can say so once. Null for every other month.
     */
    @jakarta.persistence.Transient
    private com.ofps.service.SalaryRevisedMarker.Revised salaryRevised;

    /** Statuses at which a payslip is final and may be shown to the employee (and their manager/HR):
     *  "Locked" is what finalising a run sets; "PAID" is what seeded/historical months (V66) carry.
     *  Anything earlier ("Generated", "Invalid - ...") is unconfirmed and stays hidden. One rule,
     *  used by every self-service read path, so they cannot drift apart (BUG-004). */
    public static final List<String> EMPLOYEE_VISIBLE_STATUSES = List.of("Locked", "PAID");

    public static boolean isEmployeeVisible(String status) {
        return status != null && EMPLOYEE_VISIBLE_STATUSES.contains(status);
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String employeeId;
    private String employeeName;
    private String month;
    private Integer year;
    private LocalDate payDate;

    private Integer workingDays;
    // Fractional — a half-day LOP is exactly 0.5 days, never rounded to a whole day.
    private Double lopDays;

    // ─── LOP transparency fields ──────────────────────────────────────────────
    /** Always "CALENDAR_DAYS" — LOP = Gross ÷ Total days in month × LOP days */
    private String lopCalculationMethod;

    /** Per-day rate used for LOP deduction calculation */
    private BigDecimal lopPerDayRate;

    /** Total Mon-Fri (excl. holidays) working days in the pay period */
    private Integer totalWorkingDaysInPeriod;

    /** Total calendar days in the pay period (26th to 25th) */
    private Integer totalCalendarDaysInPeriod;

    /** Actual days the employee should work (pro-rated for new joiners) */
    private Integer employeeWorkingDays;

    private BigDecimal basicSalary;
    private BigDecimal hra;
    private BigDecimal da;
    private BigDecimal medicalAllowance;
    private BigDecimal convenienceAllowance;
    private BigDecimal specialAllowance;
    private BigDecimal performanceAllowance = BigDecimal.ZERO;
    private BigDecimal arrears = BigDecimal.ZERO;
    private BigDecimal bonus = BigDecimal.ZERO;
    private BigDecimal otherAllowances;
    private BigDecimal grossSalary;

    private BigDecimal pf;
    private BigDecimal esi;
    // Employer contributions — informational only, never subtracted from net.
    // Map onto the pf_employer/esi_employer columns already in the payslips table
    // (V3__payroll_module.sql) that no Java code previously read or wrote.
    private BigDecimal pfEmployer;
    private BigDecimal esiEmployer;
    private BigDecimal professionalTax;
    private BigDecimal tds;
    private BigDecimal lop;
    private BigDecimal totalDeductions;

    private BigDecimal netSalary;
    private String status;

    // ── Tax regime transparency ───────────────────────────────────────────────
    @Column(name = "tax_regime")
    private String taxRegime;               // "OLD_REGIME" or "NEW_REGIME"

    @Column(name = "annual_taxable_income")
    private BigDecimal annualTaxableIncome;     // taxable income after all deductions

    @Column(name = "annual_tax")
    private BigDecimal annualTax;              // annual income tax + cess

    public Payslip() {}
}
