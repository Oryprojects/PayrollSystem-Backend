package com.ofps.dto.payroll;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class PreRunAnomalyDTO {
    private String employeeId;
    private String employeeName;
    private String anomalyType;
    private String description;
}
