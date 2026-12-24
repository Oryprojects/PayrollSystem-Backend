package com.ofps.dto.payroll;

import lombok.Data;

import java.util.List;
import java.util.UUID;

@Data
public class ApprovalStatusDTO {
    private UUID runId;
    private List<DepartmentApproval> approvals;
    private String overallStatus;
    private int pendingCount;
    private boolean allApproved;

    @Data
    public static class DepartmentApproval {
        private String departmentName;
        private String status;
        private String approvedBy;
        private String approvedAt;
        private String rejectionReason;
        private String rejectedBy;
        private String rejectedAt;
        /** Managers (login e-mails) who have approved their own reports here. */
        private List<String> signedOffBy = List.of();
        /** Managers whose approval this department still needs; empty unless it is PENDING. */
        private List<String> waitingFor = List.of();
        /** Whether the caller is one of {@link #signedOffBy}. */
        private boolean signedOffByMe;
        /**
         * True for a row of one Reporting Manager's reports (the key in {@link #departmentName} is that login's e-mail, or
         * "@admin" for people with no reporting manager login). False for a department row of a run decided before that.
         */
        private boolean team;
        /** The Reporting Manager who decides this row; null for the "@admin" row and for department rows. */
        private String approverEmail;
        /** What to call the row: "Reports of Demo Manager", "People with no reporting manager login", or a department. */
        private String approverName;
        /** The people of the run this row covers. */
        private List<String> employeeIds = List.of();
        /** The departments those people are in: for information only, they decide nothing. */
        private List<String> departments = List.of();
        /** Whether the caller may approve or reject this row: they are its Reporting Manager. */
        private boolean mine;
    }
}
