package com.ofps.service;

import com.ofps.model.EmailOutbox;
import com.ofps.repository.EmailOutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TerminationNoticeTest {

    private static final LocalDate LAST = LocalDate.of(2027, 1, 31);

    private final EmailService email = mock(EmailService.class);
    private final EmailOutboxRepository outbox = mock(EmailOutboxRepository.class);
    private final TerminationEmailTemplate template = mock(TerminationEmailTemplate.class);
    private final TerminationNotice notice = new TerminationNotice();

    @BeforeEach
    void wire() {
        ReflectionTestUtils.setField(notice, "emailService", email);
        ReflectionTestUtils.setField(notice, "outbox", outbox);
        ReflectionTestUtils.setField(notice, "template", template);
        when(template.render("Asha", LAST, "Laptop", "30 days"))
                .thenReturn(new TerminationEmailTemplate.Mail("Subject", "Body"));
    }

    private static EmploymentEndedEvent ending(String work, String personal) {
        return new EmploymentEndedEvent(work, personal, "Asha", LAST, "Laptop", "30 days");
    }

    @Test
    @DisplayName("goes to the work address and the personal one, worded as previewed")
    void both() {
        notice.onEmploymentEnded(ending("asha@oryfolks.com", "asha.home@example.com"));

        verify(email).sendEmploymentEnded("asha@oryfolks.com", "Subject", "Body");
        verify(email).sendEmploymentEnded("asha.home@example.com", "Subject", "Body");
    }

    @Test
    @DisplayName("an address already told about this ending is not told again, and no address means no mail")
    void once() {
        EmailOutbox already = sentRow();
        when(outbox.findFirstByMailTypeAndRecipientIgnoreCaseAndCreatedAtAfterOrderByCreatedAtDesc(
                eq(EmailOutbox.MailType.EMPLOYMENT_ENDED), eq("asha@oryfolks.com"), any()))
                .thenReturn(Optional.of(already));

        notice.onEmploymentEnded(ending("asha@oryfolks.com", null));
        notice.onEmploymentEnded(ending(" ", null));
        notice.onEmploymentEnded(ending(null, ""));

        verify(email, never()).sendEmploymentEnded(anyString(), anyString(), anyString());
    }

    private static EmailOutbox sentRow() {
        EmailOutbox row = mock(EmailOutbox.class);
        when(row.getCreatedAt()).thenReturn(LocalDateTime.now());
        return row;
    }
}
