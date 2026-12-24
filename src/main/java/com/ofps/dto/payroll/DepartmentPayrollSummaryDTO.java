package com.ofps.dto.payroll;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class DepartmentPayrollSummaryDTO {
    private String department;
    private int employeeCount;
    private BigDecimal totalGross;
    private BigDecimal totalDeductions;
    private BigDecimal totalNet;
    private BigDecimal totalLopAmount;
    // Fractional — half-day LOPs across a department must sum without rounding.
    private double totalLopDays;
}
