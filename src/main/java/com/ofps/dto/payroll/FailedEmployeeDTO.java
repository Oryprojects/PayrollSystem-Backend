package com.ofps.dto.payroll;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class FailedEmployeeDTO {
    private String employeeId;
    private String employeeName;
    private String reason;
}
