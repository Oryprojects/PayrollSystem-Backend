package com.ofps.repository;

import com.ofps.model.EmailOutbox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface EmailOutboxRepository extends JpaRepository<EmailOutbox, Long> {

    java.util.Optional<EmailOutbox> findFirstByMailTypeAndRecipientIgnoreCaseAndCreatedAtAfterOrderByCreatedAtDesc(
            EmailOutbox.MailType mailType, String recipient, LocalDateTime after);

    /** The retry sweep: retryable failures whose back-off has elapsed, oldest first
     *  so a long backlog drains in send order. */
    List<EmailOutbox> findByStatusAndRetryableTrueAndAttemptsLessThanAndNextAttemptAtBefore(
            EmailOutbox.Status status, int maxAttempts, LocalDateTime now);

    /**
     * Takes one due row for this instance's sweep: its next attempt is moved out to {@code leaseUntil}, but only
     * while it is still due and nobody has tried it since it was read. Returns 1 if taken, 0 if another instance
     * got there first. A sender that dies half-way leaves the row due again once the lease has passed.
     */
    @Modifying
    @Transactional
    @Query("update EmailOutbox e set e.nextAttemptAt = :leaseUntil "
            + "where e.id = :id and e.status = :status and e.attempts = :attempts and e.nextAttemptAt < :now")
    int claimForRetry(@Param("id") Long id, @Param("status") EmailOutbox.Status status,
                      @Param("attempts") int attempts, @Param("now") LocalDateTime now,
                      @Param("leaseUntil") LocalDateTime leaseUntil);

    List<EmailOutbox> findTop100ByStatusOrderByCreatedAtDesc(EmailOutbox.Status status);

    List<EmailOutbox> findTop100ByOrderByCreatedAtDesc();
}
