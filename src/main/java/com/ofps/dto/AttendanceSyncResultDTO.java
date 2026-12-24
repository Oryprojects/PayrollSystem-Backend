package com.ofps.dto;

import lombok.Data;
import java.util.List;

@Data
public class AttendanceSyncResultDTO {
    private String runId;
    private String syncSource;
    private int totalEmployees;
    private int syncedCount;
    private int errorCount;
    private String message;
    private List<String> errors;
    private List<EmployeeSyncSummary> records;

    @Data
    public static class EmployeeSyncSummary {
        private String employeeId;
        private String employeeName;
        private int totalDays;
        private int presentDays;
        private int absentDays;
        private int halfDays;
        private int lopDays;
        private String status;
    }
}
