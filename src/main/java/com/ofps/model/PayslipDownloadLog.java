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
@Table(name = "payslip_download_log")
public class PayslipDownloadLog {

    /** The employee asked for the payslip by email (or HR sent it - see {@link #PURPOSE_HR_BULK_SEND}). */
    public static final String TYPE_EMAIL = "EMAIL";

    /** Purpose on a row HR created by bulk-sending payslips: HR's action, not something the employee requested. */
    public static final String PURPOSE_HR_BULK_SEND = "hr_bulk_send";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private String employeeId;

    @Column(name = "downloaded_month")
    private String downloadedMonth;

    @Column(name = "downloaded_year")
    private Integer downloadedYear;

    @Column(name = "download_type", nullable = false)
    private String downloadType; // SINGLE or RANGE

    @Column(name = "downloaded_at", nullable = false)
    private LocalDateTime downloadedAt;

    @Column(name = "ip_address")
    private String ipAddress;

    @Column(name = "purpose")
    private String purpose;

    @Column(name = "email_copy_sent")
    private Boolean emailCopySent = false;
}
