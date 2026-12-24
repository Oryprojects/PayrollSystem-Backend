package com.ofps.dto.payroll;

import lombok.Data;

import java.util.List;
import java.util.UUID;

@Data
public class MathVerificationResultDTO {
    private UUID runId;
    private int totalChecked;
    private int passCount;
    private int mismatchCount;
    private boolean allPassed;
    private List<MathMismatchDTO> mismatches;

    @Data
    public static class MathMismatchDTO {
        private String employeeId;
        private String employeeName;
        private String field;
        private double stored;
        private double expected;
        private double delta;
    }
}
