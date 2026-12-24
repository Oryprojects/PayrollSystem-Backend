package com.ofps.dto.payroll;

import lombok.Data;

@Data
public class AttendanceReviewSummaryDTO {
    private int totalRecords;
    private int cleanCount;
    private int editedCount;
    private int flaggedCount;
    private int deletedCount;
    private boolean readyToLock;
}
