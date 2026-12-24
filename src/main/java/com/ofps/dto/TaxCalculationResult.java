package com.ofps.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TaxCalculationResult {

    private BigDecimal annualGrossUsed;         // actual annual gross used for calculation
    private BigDecimal annualTaxableIncome;
    private BigDecimal annualTax;
    private BigDecimal monthlyTds;
    private String regime;
    private double effectiveRatePct;            // a percentage rate, not a money amount

    // Breakdown (useful for the live-preview panel in the UI)
    private BigDecimal standardDeduction;
    private BigDecimal totalChapter6Deductions; // 80C + 80D + NPS + etc. (old regime only)
    private BigDecimal hraExemption;            // old regime only

    /** How the HRA exemption was worked out (old regime with rent declared), else null. Display only. */
    private HraWorking hraWorking;
}
