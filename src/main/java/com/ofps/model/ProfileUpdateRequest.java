package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "profile_update_requests")
public class ProfileUpdateRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    @Column(name = "employee_name")
    private String employeeName;

    /** Internal field key, e.g. "phone", "bankAccountNumber", "address" */
    @Column(name = "field_name", nullable = false)
    private String fieldName;

    /** Human-readable label shown in the UI, e.g. "Phone Number" */
    @Column(name = "field_display_name")
    private String fieldDisplayName;

    @Column(name = "current_value", length = 500)
    private String currentValue;

    @Column(name = "requested_value", length = 500, nullable = false)
    private String requestedValue;

    /** Employee's reason for the change */
    @Column(name = "reason", columnDefinition = "TEXT")
    private String reason;

    /** Pending | Approved | Rejected */
    @Column(name = "status", nullable = false)
    @Builder.Default
    private String status = "Pending";

    @Column(name = "requested_at", nullable = false)
    private LocalDateTime requestedAt;

    @Column(name = "reviewed_by")
    private String reviewedBy;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    /** Admin's note when approving or rejecting */
    @Column(name = "remarks", length = 1000)
    private String remarks;

    @PrePersist
    protected void onCreate() {
        if (requestedAt == null) requestedAt = LocalDateTime.now();
        if (status == null) status = "Pending";
    }
}
