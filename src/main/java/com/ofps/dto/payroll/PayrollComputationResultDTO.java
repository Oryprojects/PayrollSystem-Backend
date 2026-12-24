package com.ofps.dto.payroll;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Data
public class PayrollComputationResultDTO {
    private UUID runId;
    private int totalProcessed;
    private int successCount;
    private int failedCount;
    private BigDecimal totalGrossEarnings;
    private BigDecimal totalDeductions;
    private BigDecimal totalNetPay;
    private String lopFormulaKey;
    private List<FailedEmployeeDTO> failures;
    // Self-verification (recompute-and-compare) result: the run is checked right
    // after computing; one automatic recompute happens on mismatch before this
    // is reported. False here means a REAL engine defect needing attention.
    private boolean verificationPassed;
    private int verificationMismatchCount;
    private String verificationNote;
}
