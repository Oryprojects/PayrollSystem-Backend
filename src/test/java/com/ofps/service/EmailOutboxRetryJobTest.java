package com.ofps.service;

import com.ofps.model.EmailOutbox;
import com.ofps.repository.EmailOutboxRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The sweep delegates eligibility to the repository query (status/retryable/attempt
 * cap/back-off) and hands each due row to {@link EmailService#resendOutboxRow} —
 * which owns the second layer of refusals (withheld bodies, attachments).
 */
@ExtendWith(MockitoExtension.class)
class EmailOutboxRetryJobTest {

    @Mock private EmailOutboxRepository outboxRepository;
    @Mock private EmailService emailService;

    @InjectMocks private EmailOutboxRetryJob job;

    @Test
    @DisplayName("every due row is re-attempted, using the attempt cap as the bound")
    void sweepRetriesEachDueRow() {
        // Distinct recipients: Lombok @Data equals() is value-based, and two blank
        // rows would be indistinguishable to Mockito's verify().
        EmailOutbox a = new EmailOutbox();
        a.setRecipient("a@oryfolks.com");
        EmailOutbox b = new EmailOutbox();
        b.setRecipient("b@oryfolks.com");
        when(outboxRepository.findByStatusAndRetryableTrueAndAttemptsLessThanAndNextAttemptAtBefore(
                eq(EmailOutbox.Status.FAILED), eq(EmailService.MAX_SEND_ATTEMPTS), any(LocalDateTime.class)))
                .thenReturn(List.of(a, b));
        when(outboxRepository.claimForRetry(any(), eq(EmailOutbox.Status.FAILED), anyInt(),
                any(LocalDateTime.class), any(LocalDateTime.class))).thenReturn(1);
        when(emailService.resendOutboxRow(any())).thenReturn(true);

        job.sweep();

        verify(emailService).resendOutboxRow(a);
        verify(emailService).resendOutboxRow(b);
    }

    @Test
    @DisplayName("TWO INSTANCES: a row another instance has claimed is not sent again here")
    void aRowTakenElsewhereIsSkipped() {
        EmailOutbox mine = new EmailOutbox();
        mine.setId(1L);
        mine.setRecipient("a@oryfolks.com");
        EmailOutbox theirs = new EmailOutbox();
        theirs.setId(2L);
        theirs.setRecipient("b@oryfolks.com");
        when(outboxRepository.findByStatusAndRetryableTrueAndAttemptsLessThanAndNextAttemptAtBefore(
                any(), anyInt(), any(LocalDateTime.class))).thenReturn(List.of(mine, theirs));
        when(outboxRepository.claimForRetry(eq(1L), any(), anyInt(), any(), any())).thenReturn(1);
        when(outboxRepository.claimForRetry(eq(2L), any(), anyInt(), any(), any())).thenReturn(0);

        job.sweep();

        verify(emailService).resendOutboxRow(mine);
        verify(emailService, never()).resendOutboxRow(theirs);
    }

    @Test
    @DisplayName("an empty backlog sends nothing")
    void emptyBacklogIsQuiet() {
        when(outboxRepository.findByStatusAndRetryableTrueAndAttemptsLessThanAndNextAttemptAtBefore(
                any(), anyInt(), any(LocalDateTime.class)))
                .thenReturn(List.of());

        job.sweep();

        verify(emailService, never()).resendOutboxRow(any());
    }
}
