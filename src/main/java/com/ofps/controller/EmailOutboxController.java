package com.ofps.controller;

import com.ofps.model.EmailOutbox;
import com.ofps.repository.EmailOutboxRepository;
import com.ofps.service.EmailService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Admin visibility into the email outbox (V50): what was sent, what failed and why,
 * and a manual "retry now" that doesn't wait for the scheduled sweep.
 *
 * <p>Read-only plus retry — rows are never edited or deleted from here; the outbox
 * is the delivery record.
 */
@RestController
@RequestMapping("/api/admin/email-outbox")
@PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
public class EmailOutboxController {

    @Autowired private EmailOutboxRepository outboxRepository;
    @Autowired private EmailService emailService;

    /** Latest 100 mails, optionally filtered: GET /api/admin/email-outbox?status=FAILED */
    @GetMapping
    public ResponseEntity<List<EmailOutbox>> list(@RequestParam(required = false) String status) {
        if (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)) {
            return ResponseEntity.ok(outboxRepository.findTop100ByOrderByCreatedAtDesc());
        }
        EmailOutbox.Status parsed;
        try {
            parsed = EmailOutbox.Status.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(outboxRepository.findTop100ByStatusOrderByCreatedAtDesc(parsed));
    }

    /** Immediate re-attempt of one FAILED row with current SMTP settings. */
    @PostMapping("/{id}/retry")
    public ResponseEntity<?> retry(@PathVariable Long id) {
        EmailOutbox row = outboxRepository.findById(id).orElse(null);
        if (row == null) {
            return ResponseEntity.notFound().build();
        }
        if (row.getStatus() == EmailOutbox.Status.SENT) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "This email was already sent."));
        }
        if (row.isHasAttachment()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message",
                    "Payslip mails are re-sent from the payroll run's dispatch retry, not from here."));
        }
        if (EmailService.BODY_WITHHELD.equals(row.getBodyText())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message",
                    "This mail carried a one-time secret and cannot be re-sent. "
                    + "Re-issue it instead (e.g. Reset & Resend Credentials on the employee profile)."));
        }
        boolean ok = emailService.resendOutboxRow(row);
        return ok
                ? ResponseEntity.ok(Map.of("message", "Email sent to " + row.getRecipient(), "status", "SENT"))
                : ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                        .body(Map.of("message", "Send failed again: " + row.getLastError(), "status", "FAILED"));
    }
}
