package com.ofps.dto.payroll;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Result of wizard step 7 batch payslip generation, with per-employee status. */
@Data
public class PayslipBatchResultDTO {
    private UUID runId;
    private String runStatus;
    private int total;
    private int generated;
    private int skippedLocked;
    private int failed;
    /**
     * Lock status of the batch payslips:
     * "LOCKED" when every generated payslip is locked (e.g. run is at PAYMENT_INITIATED/PAID).
     * "UNLOCKED" when snapshots are in "Generated" status (to be locked when run reaches PAID).
     */
    private String lockStatus;
    private String payslipLockStatus;
    private boolean locked;
    private boolean payslipsLocked;

    @com.fasterxml.jackson.annotation.JsonProperty("isLocked")
    public boolean isLocked() {
        return locked;
    }

    public void setIsLocked(boolean isLocked) {
        this.locked = isLocked;
    }

    /** Server-UTC instant at which this batch completed. */
    private Instant generatedAt;
    private List<EmployeeStatus> statuses;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EmployeeStatus {
        private String employeeId;
        private String status;           // GENERATED | SKIPPED_LOCKED | FAILED
        private BigDecimal net;          // net of the persisted snapshot (GENERATED only)
        private String message;          // failure reason / note
        private String lockStatus;       // LOCKED | UNLOCKED
        private String payslipStatus;    // Locked | Generated
        private boolean locked;

        @com.fasterxml.jackson.annotation.JsonProperty("isLocked")
        public boolean isLocked() {
            return locked;
        }

        public void setIsLocked(boolean isLocked) {
            this.locked = isLocked;
        }

        public EmployeeStatus(String employeeId, String status, BigDecimal net, String message) {
            this.employeeId = employeeId;
            this.status = status;
            this.net = net;
            this.message = message;
            boolean isLock = "SKIPPED_LOCKED".equals(status);
            this.locked = isLock;
            this.lockStatus = isLock ? "LOCKED" : "UNLOCKED";
            this.payslipStatus = isLock ? "Locked" : "Generated";
        }

        public EmployeeStatus(String employeeId, String status, BigDecimal net, String message, String payslipStatus) {
            this.employeeId = employeeId;
            this.status = status;
            this.net = net;
            this.message = message;
            boolean isLock = "Locked".equalsIgnoreCase(payslipStatus) || "SKIPPED_LOCKED".equals(status);
            this.locked = isLock;
            this.lockStatus = isLock ? "LOCKED" : "UNLOCKED";
            this.payslipStatus = payslipStatus != null ? payslipStatus : (isLock ? "Locked" : "Generated");
        }
    }
}
