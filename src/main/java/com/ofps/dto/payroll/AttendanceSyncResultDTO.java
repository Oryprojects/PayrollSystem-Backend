package com.ofps.dto.payroll;

import com.ofps.model.PayrollRunStatus;
import lombok.Data;
import java.util.List;
import java.util.UUID;

@Data
public class AttendanceSyncResultDTO {
    private UUID runId;
    private int totalEmployees;
    private int successCount;
    private int anomalyCount;
    private List<String> failedRows;
    private PayrollRunStatus status;
    /** Non-blocking heads-up, e.g. the cycle is still in progress — null when nothing to say. */
    private String warning;
    /** One line per intern or probation employee whose "leave" was counted as LOP (no paid leave for them). */
    private List<String> leaveWarnings;
}
