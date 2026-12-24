package com.ofps.service;

import com.ofps.model.EmailTemplate;
import com.ofps.repository.EmailTemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TerminationEmailTemplateTest {

    private static final LocalDate LAST = LocalDate.of(2027, 1, 31);

    private final EmailTemplateRepository templates = mock(EmailTemplateRepository.class);
    private final TerminationEmailTemplate service = new TerminationEmailTemplate();

    @BeforeEach
    void wire() {
        ReflectionTestUtils.setField(service, "templates", templates);
        ReflectionTestUtils.setField(service, "auditLogService", mock(AuditLogService.class));
        when(templates.findById(TerminationEmailTemplate.KEY)).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("the built-in wording fills all four placeholders")
    void builtIn() {
        TerminationEmailTemplate.Mail mail = service.render("Asha", LAST, null, null);

        assertThat(mail.subject()).isEqualTo("OryFolks: end of your employment");
        assertThat(mail.body()).contains("Hello Asha,", "Your last working day is 31 January 2027.",
                "return your laptop", "full and final settlement will be paid").doesNotContain("{{");
    }

    @Test
    @DisplayName("what HR typed on the preview replaces the two saved lines, as typed")
    void typed() {
        TerminationEmailTemplate.Mail mail =
                service.render("Asha", LAST, "Hand the laptop to IT. {{Employee_Name}}", "Within 30 days.");

        assertThat(mail.body()).contains("Hand the laptop to IT. {{Employee_Name}}", "Within 30 days.");
    }

    @Test
    @DisplayName("there is no placeholder for a reason: an unknown one is refused, so are a missing name or date")
    void refused() {
        assertThatThrownBy(() -> service.save("S", "{{Employee_Name}} {{Last_Working_Day}} {{Termination_Reason}}", "", "", "admin"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("{{Termination_Reason}}");
        assertThatThrownBy(() -> service.save("S", "Goodbye {{Employee_Name}}", "", "", "admin"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("{{Last_Working_Day}}");
        assertThatThrownBy(() -> service.save(" ", "{{Employee_Name}} {{Last_Working_Day}}", "", "", "admin"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("subject is required");
        verify(templates, never()).save(any(EmailTemplate.class));
    }

    @Test
    @DisplayName("a saved wording is used, and a subject is one line")
    void saved() {
        EmailTemplate row = new EmailTemplate();
        row.setKey(TerminationEmailTemplate.KEY);
        row.setSubject("Goodbye {{ Employee_Name }}");
        row.setBody("{{Employee_Name}} leaves on {{Last_Working_Day}}. {{FnF_Timeline}}");
        row.setAssetHandover("Laptop");
        row.setFnfTimeline("Within 45 days.");
        when(templates.findById(TerminationEmailTemplate.KEY)).thenReturn(Optional.of(row));

        TerminationEmailTemplate.Mail mail = service.render("Asha", LAST, null, null);

        assertThat(mail.subject()).isEqualTo("Goodbye Asha");
        assertThat(mail.body()).isEqualTo("Asha leaves on 31 January 2027. Within 45 days.");
    }
}
