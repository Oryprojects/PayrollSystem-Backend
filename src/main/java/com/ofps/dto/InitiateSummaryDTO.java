package com.ofps.dto;

import lombok.Data;
import java.util.List;

@Data
public class InitiateSummaryDTO {
    private int activeEmployeeCount;
    private String suggestedPeriodLabel;
    private boolean hasDraftRun;
    private RunSnapshot draftRun;
    private List<RunSnapshot> recentRuns;

    @Data
    public static class RunSnapshot {
        private String runId;
        private String periodLabel;
        private String status;
        private String cycleStart;
        private String cycleEnd;
        private String payDate;
        private Integer totalEmployees;
        private Double totalNetPay;
        private String createdAt;
    }
}
