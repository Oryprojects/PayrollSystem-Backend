package com.ofps.service;

import com.ofps.model.EmailOutbox;
import com.ofps.repository.EmailOutboxRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Re-attempts FAILED outbox rows on a fixed sweep, so a transient SMTP outage (or a
 * bad password later corrected in Settings) drains the backlog without anyone
 * re-triggering the business events that produced the mails.
 *
 * <p>Eligibility is decided entirely by the row: {@code retryable} (secrets and
 * attachments never are), the {@link EmailService#MAX_SEND_ATTEMPTS} cap, and the
 * per-row back-off ({@code next_attempt_at}). Each attempt uses whatever SMTP
 * configuration is CURRENT at retry time — that is the point.
 *
 * <p>Every running instance sweeps, so each row is claimed just before it is sent
 * ({@link EmailOutboxRepository#claimForRetry}): two sweeps that picked up the same
 * row cannot both mail it.
 */
@Component
public class EmailOutboxRetryJob {

    /** How long a claimed row is left to its sender before it counts as due again. */
    private static final long LEASE_MINUTES = 10;

    @Autowired private EmailOutboxRepository outboxRepository;
    @Autowired private EmailService emailService;

    /** Every 5 minutes, 2 minutes after boot (lets Flyway/SMTP config settle). */
    @Scheduled(fixedDelay = 300_000, initialDelay = 120_000)
    public void sweep() {
        List<EmailOutbox> due = outboxRepository
                .findByStatusAndRetryableTrueAndAttemptsLessThanAndNextAttemptAtBefore(
                        EmailOutbox.Status.FAILED, EmailService.MAX_SEND_ATTEMPTS, LocalDateTime.now());
        if (due.isEmpty()) return;

        int retried = 0;
        int recovered = 0;
        for (EmailOutbox row : due) {
            LocalDateTime now = LocalDateTime.now();
            if (outboxRepository.claimForRetry(row.getId(), EmailOutbox.Status.FAILED, row.getAttempts(),
                    now, now.plusMinutes(LEASE_MINUTES)) != 1) {
                continue;   // another instance has it
            }
            retried++;
            if (emailService.resendOutboxRow(row)) recovered++;
        }
        if (retried == 0) return;
        System.out.println("[EmailOutboxRetryJob] retried " + retried
                + " failed mail(s), " + recovered + " recovered");
    }
}
