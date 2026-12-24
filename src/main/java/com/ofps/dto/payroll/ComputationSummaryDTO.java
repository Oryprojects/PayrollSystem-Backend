package com.ofps.dto.payroll;

import lombok.Data;

import java.math.BigDecimal;
import java.util.UUID;

@Data
public class ComputationSummaryDTO {
    private UUID runId;
    private String runStatus;
    private long totalRecords;
    private long computedCount;
    private long failedCount;
    private BigDecimal totalGrossEarnings;
    private BigDecimal totalDeductions;
    private BigDecimal totalNetPay;
    /** Total amount payable to the bank for this run — equal to totalNetPay. */
    private BigDecimal totalPayable;
    /** What the company pays on top of net pay and deductions: its own PF and ESI contribution for the run. */
    private BigDecimal totalEmployerPf;
    private BigDecimal totalEmployerEsi;
    /** How many of the run's employees have a payslip for its month right now (counted, not assumed from the status). */
    private long payslipsGenerated;
    private String lopFormulaKey;
}
