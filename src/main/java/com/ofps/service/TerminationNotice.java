package com.ofps.service;

import com.ofps.model.EmailOutbox;
import com.ofps.repository.EmailOutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The e-mail a person gets when their employment is ended (owner, 2026-12-14), worded from the template in Settings. It goes
 * only after the change is saved, to the work address and to the personal one when it is on record, since the work mailbox
 * may be closed on the last day.
 */
@Service
public class TerminationNotice {

    private static final Logger log = LoggerFactory.getLogger(TerminationNotice.class);
    /** A second ending for the same address within this many days is the same ending (a review, then an edit). */
    static final int SAME_ENDING_DAYS = 180;

    @Autowired private EmailService emailService;
    @Autowired private EmailOutboxRepository outbox;
    @Autowired private TerminationEmailTemplate template;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onEmploymentEnded(EmploymentEndedEvent event) {
        try {
            TerminationEmailTemplate.Mail mail = null;
            for (String to : recipients(event.email(), event.personalEmail())) {
                if (sentTo(to).isPresent()) continue;
                if (mail == null) {
                    mail = template.render(event.name(), event.lastWorkingDay(), event.assetHandover(), event.fnfTimeline());
                }
                emailService.sendEmploymentEnded(to, mail.subject(), mail.body());
            }
        } catch (RuntimeException ex) {
            log.warn("[TerminationNotice] could not tell {}: {}", event.name(), ex.toString());
        }
    }

    /** The work address and the personal one, whichever are there. */
    public static List<String> recipients(String email, String personalEmail) {
        List<String> to = new ArrayList<>();
        for (String address : new String[]{email, personalEmail}) {
            if (address == null || address.isBlank()) continue;
            String a = address.trim();
            if (to.stream().noneMatch(a::equalsIgnoreCase)) to.add(a);
        }
        return to;
    }

    /** The day this address was last sent a termination e-mail that still counts as the same ending. */
    public Optional<LocalDateTime> sentTo(String address) {
        return outbox.findFirstByMailTypeAndRecipientIgnoreCaseAndCreatedAtAfterOrderByCreatedAtDesc(
                        EmailOutbox.MailType.EMPLOYMENT_ENDED, address, LocalDateTime.now().minusDays(SAME_ENDING_DAYS))
                .map(EmailOutbox::getCreatedAt);
    }
}
