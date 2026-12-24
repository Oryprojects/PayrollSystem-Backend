package com.ofps.service;

import com.ofps.model.EmailTemplate;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmailTemplateRepository;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A real {@link AutomatedEmails} over an in-memory store, for tests of the code that sends the e-mails. */
final class AutomatedEmailsFixture {

    final AutomatedEmails emails = new AutomatedEmails();
    final Map<String, EmailTemplate> rows = new HashMap<>();
    final AuditLogService audit = mock(AuditLogService.class);

    AutomatedEmailsFixture() {
        EmailTemplateRepository repo = mock(EmailTemplateRepository.class);
        when(repo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(rows.get(inv.<String>getArgument(0))));
        when(repo.save(any(EmailTemplate.class))).thenAnswer(inv -> {
            EmailTemplate t = inv.getArgument(0);
            rows.put(t.getKey(), t);
            return t;
        });
        CompanySettingsRepository settings = mock(CompanySettingsRepository.class);
        when(settings.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(emails, "templates", repo);
        ReflectionTestUtils.setField(emails, "auditLogService", audit);
        ReflectionTestUtils.setField(emails, "settingsRepository", settings);
        ReflectionTestUtils.setField(emails, "frontendUrl", "http://localhost:5174");
    }

    static AutomatedEmails builtIn() {
        return new AutomatedEmailsFixture().emails;
    }
}
