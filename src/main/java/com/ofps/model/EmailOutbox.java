package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * One row per outgoing email — the delivery record for every business mail
 * (see V50__email_outbox.sql for the reasoning).
 *
 * <p>Written by {@link com.ofps.service.EmailService} at send time: row created,
 * send attempted, outcome recorded on the same row. FAILED rows with
 * {@code retryable = true} are re-attempted by
 * {@link com.ofps.service.EmailOutboxRetryJob} until {@code attempts} reaches the
 * cap. Payslip mails are recorded with {@code hasAttachment = true} but are never
 * retried from here — the PDF bytes are deliberately not stored (PII at rest), and
 * {@code payslip_dispatch_log} already owns payslip retries.
 */
@Entity
@Table(name = "email_outbox")
@Data
public class EmailOutbox {

    /** What kind of mail this was. String-typed in the DB so new types don't need a migration. */
    public enum MailType {
        OTP,
        WELCOME_CREDENTIALS,
        BANK_DETAILS_CHANGED,
        PASSWORD_CHANGED,
        TWO_FACTOR_RESET,
        PAYSLIP,
        ATTENDANCE_SYNC_SUCCESS,
        ATTENDANCE_SYNC_FAILURE,
        ATTENDANCE_APPROVED,
        HRMS_CORRECTION,
        MANAGER_REVIEW_REQUEST,
        DEPARTMENT_REJECTED,
        RUN_APPROVED,
        DISPATCH_SUMMARY,
        APPROVAL_DECISION,
        PEOPLE_ALERT,
        EMPLOYMENT_ENDED,
        /** The notices in Settings -> E-mails that tell a person about their own pay, role or documents (EmailScenario). */
        SALARY_REVISION,
        INTERN_CONVERSION,
        PAYOUT_NOTICE,
        PROBATION_OUTCOME,
        FNF_STATEMENT,
        DOCUMENT_ISSUED
    }

    public enum Status { PENDING, SENT, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "mail_type", nullable = false, length = 40)
    private MailType mailType;

    @Column(name = "recipient", nullable = false, length = 255)
    private String recipient;

    @Column(name = "subject", nullable = false, length = 255)
    private String subject;

    @Column(name = "body_text", columnDefinition = "TEXT")
    private String bodyText;

    /** Null for plain-text mails. */
    @Column(name = "body_html", columnDefinition = "TEXT")
    private String bodyHtml;

    @Column(name = "has_attachment", nullable = false)
    private boolean hasAttachment = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.PENDING;

    @Column(name = "retryable", nullable = false)
    private boolean retryable = true;

    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    @Column(name = "next_attempt_at")
    private LocalDateTime nextAttemptAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
