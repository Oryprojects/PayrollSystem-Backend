package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "payslip_dispatch_log")
public class PayslipDispatchLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Associates a dispatch attempt with its payroll run (the run id is a UUID).
    @Column(name = "run_id")
    private UUID runId;

    @Column(name = "payroll_record_id", nullable = false)
    private Long payrollRecordId;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    @Column(name = "cycle_id", nullable = false)
    private Long cycleId;

    @Column(name = "email_address")
    private String emailAddress;

    @Column(name = "status", nullable = false)
    private String status; // Sent, Failed, Pending

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    /** When this row was last claimed (set PENDING) for a send; with status PENDING it is the cross-node "in progress" lock. */
    @Column(name = "queued_at")
    private LocalDateTime queuedAt;

    @Column(name = "retry_count")
    @Builder.Default
    private Integer retryCount = 0;

    @Column(name = "failure_reason", length = 1000)
    private String failureReason;
}
