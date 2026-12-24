package com.ofps.dto.payroll;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class PayrollRegisterRowDTO {
    private Long id;
    private String employeeId;
    private String employeeName;
    private String department;
    /**
     * Set only for the first month calculated on a revised salary (a raise, or an intern moved to Full-Time); null otherwise.
     * Kept after the name so the row reads as one person's in the JSON (it came first until 2026-12-10, and looked like a row of
     * its own with no name or ID).
     */
    private com.ofps.service.SalaryRevisedMarker.Revised salaryRevised;
    private BigDecimal grossSalary;
    /** The whole month's gross the row was worked out on, before any cut for joining or leaving; null on old records. */
    private BigDecimal monthlyGross;
    /** Days in the pay cycle: what a day's pay is worked out on. */
    private Integer cycleDays;
    /** Days of the cycle the employee was employed, less LOP days: the payslip's "Paid Days". */
    private Double paidDays;
    // Fractional — a half-day LOP is exactly 0.5 days, never rounded to a whole day.
    private double lopDays;
    private BigDecimal lopAmount;
    private BigDecimal netGrossAfterLop;
    private BigDecimal basic;
    private BigDecimal hra;
    /** Zero on everything the app works out; an imported month may carry it, and it is part of gross. */
    private BigDecimal da;
    private BigDecimal conveyance;
    private BigDecimal medical;
    private BigDecimal specialAllowance;
    private BigDecimal performanceAllowance;
    private BigDecimal arrears;
    private BigDecimal bonus;
    /** Set when leave marked for this intern or probation employee was counted as LOP; null otherwise. */
    private String leaveNote;
    private BigDecimal grossEarnings;
    private BigDecimal pf;
    private BigDecimal professionalTax;
    private BigDecimal esi;
    private BigDecimal tds;
    private BigDecimal totalDeductions;
    private BigDecimal netPay;
    /** What the company pays on top (part of CTC). Shown in the pay run register only: never part of gross, deductions or net. */
    private BigDecimal employerPf;
    private BigDecimal employerEsi;
    /** Net pay for this employee in the immediately-preceding payroll run (null if
     *  none). Lets the manager compare month-on-month before approving. */
    private BigDecimal previousNetPay;
    /** netPay − previousNetPay (null when there is no prior run). */
    private BigDecimal netPayDelta;
    private String computationStatus;
    private String failureReason;
}
