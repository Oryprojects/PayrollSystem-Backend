package com.ofps.service;

import com.ofps.model.EmailTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/** The wording of the automated e-mails (owner, 2026-12-15): built in until an Admin changes it, and only fillable as listed. */
class AutomatedEmailsTest {

    private final AutomatedEmailsFixture fx = new AutomatedEmailsFixture();
    private final AutomatedEmails emails = fx.emails;

    @Test
    @DisplayName("every built-in e-mail uses only its own placeholders, contains the ones it requires, and fits its column")
    void builtInWordingIsSelfConsistent() {
        for (EmailScenario s : EmailScenario.values()) {
            assertThat(s.placeholderNames()).as(s + " names").doesNotHaveDuplicates();
            assertThat(EmailWording.names(s.defaultSubject())).as(s + " subject").isSubsetOf(s.placeholderNames());
            assertThat(EmailWording.names(s.defaultBody())).as(s + " body").isSubsetOf(s.placeholderNames());
            for (String must : s.required()) {
                assertThat(EmailWording.uses(s.defaultBody(), must)).as(s + " must contain " + must).isTrue();
                assertThat(s.placeholderNames()).as(s + " requires a placeholder it does not have").contains(must);
            }
            assertThat(s.defaultSubject()).as(s + " subject").doesNotContain("\n").hasSizeLessThanOrEqualTo(200);
            assertThat(s.defaultBody()).as(s + " body").hasSizeLessThanOrEqualTo(4000);
            assertThat(s.label()).isNotBlank();
            assertThat(s.when()).isNotBlank();
            assertThat(s.who()).isNotBlank();
        }
    }

    @Test
    @DisplayName("the list has the nine e-mails asked for, in that order, then the two added")
    void theList() {
        assertThat(EmailScenario.values()).extracting(EmailScenario::name).containsExactly(
                "WELCOME", "INTERN_CONVERSION", "PROBATION_CONFIRMED", "PAYSLIP", "SALARY_REVISION", "PAYOUT", "BANK_CHANGED",
                "TERMINATION", "FNF_SETTLEMENT", "PROBATION_EXTENDED", "DOCUMENT_ISSUED");
    }

    @Test
    @DisplayName("an e-mail that was sent before this list stays on and cannot be switched off; the new notices start off")
    void whatIsOnByDefault() {
        for (EmailScenario s : EmailScenario.values()) {
            boolean wasSentBefore = s == EmailScenario.WELCOME || s == EmailScenario.PAYSLIP
                    || s == EmailScenario.BANK_CHANGED || s == EmailScenario.TERMINATION;
            assertThat(s.optional()).as(s.name()).isEqualTo(!wasSentBefore);
            assertThat(emails.isOn(s)).as(s.name()).isEqualTo(wasSentBefore);
        }
    }

    @Test
    @DisplayName("the welcome e-mail is word for word what was hard-coded before, for the same person")
    void welcomeBuiltIn() {
        AutomatedEmails.Rendered mail = emails.compose(EmailScenario.WELCOME, emails.values(
                "Employee_Name", "Asha", "Work_Email", "asha@oryfolks.com", "Username", "asha", "Temporary_Password", "Tmp@1234"));
        assertThat(mail.customised()).isFalse();
        assertThat(mail.subject()).isEqualTo("Welcome to OFPS — Your Login Credentials");
        assertThat(mail.body()).isEqualTo("Dear Asha,\n\n"
                + "Your OFPS (Ory Folks Payroll System) account has been created by the administrator.\n\n"
                + "Temporary login credentials:\n"
                + "  Email:    asha@oryfolks.com\n"
                + "  Username: asha\n"
                + "  Password: Tmp@1234\n\n"
                + "For security, you will be asked to set your own password on first login.\n"
                + "Choose a strong password (8+ characters with uppercase, lowercase, digit and a special character).\n\n"
                + "Login here: http://localhost:5174\n\n"
                + "If you did not expect this email, contact HR immediately.\n\n"
                + "Best Regards,\nOFPS HR Team");
    }

    @Test
    @DisplayName("the payslip e-mail is word for word what was hard-coded before")
    void payslipBuiltIn() {
        AutomatedEmails.Rendered mail = emails.compose(EmailScenario.PAYSLIP, emails.values(
                "Employee_Name", "Asha", "Pay_Month", "November", "Pay_Year", "2026", "Password_Hint", "your PAN in UPPERCASE"));
        assertThat(mail.subject()).isEqualTo("Your Payslip for November 2026 - OryFolks");
        assertThat(mail.body()).isEqualTo("Dear Asha,\n\n"
                + "Please find attached your payslip for November 2026.\n\n"
                + "SECURITY NOTICE: The attached PDF is password-protected.\n"
                + "To open it, use your PAN in UPPERCASE.\n\n"
                + "This document was issued by the OryFolks Employee Self-Service Portal.\n\n"
                + "If you did not request this, please contact HR immediately.\n\n"
                + "Best Regards,\nOryFolks HR Team");
    }

    @Test
    @DisplayName("saving the built-in wording again does not count as rewording it; a real change does")
    void customisedMeansDifferent() {
        EmailScenario s = EmailScenario.PAYSLIP;
        emails.save(s, s.defaultSubject(), s.defaultBody(), null, "admin");
        assertThat(emails.wording(s).customised()).isFalse();

        emails.save(s, s.defaultSubject(), s.defaultBody().replace("Best Regards", "Warm regards"), null, "admin");
        assertThat(emails.wording(s).customised()).isTrue();
        assertThat(emails.wording(s).updatedBy()).isEqualTo("admin");
        assertThat(emails.compose(s, emails.values("Employee_Name", "A", "Pay_Month", "May", "Pay_Year", "2026", "Password_Hint", "x"))
                .body()).contains("Warm regards").doesNotContain("Best Regards");
        verify(fx.audit, atLeastOnce()).log(anyString(), anyString(), anyString(), contains("Monthly Payslip / Stipend Released"));
    }

    @Test
    @DisplayName("a placeholder that is not in the e-mail's list is refused, in the subject and in the message")
    void unknownPlaceholder() {
        EmailScenario s = EmailScenario.BANK_CHANGED;
        assertThatThrownBy(() -> emails.save(s, "Hi", "Hello {{Employee_Name}}, your salary is {{Salary}}", null, "admin"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("{{Salary}}");
        assertThatThrownBy(() -> emails.save(s, "Hi {{Temporary_Password}}", "Hello", null, "admin"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("{{Temporary_Password}}");
        assertThat(fx.rows).isEmpty();
    }

    @Test
    @DisplayName("an e-mail cannot be saved without what it is for")
    void requiredPlaceholders() {
        assertThatThrownBy(() -> emails.save(EmailScenario.WELCOME, "Welcome", "Hello {{Employee_Name}}, sign in.", null, "admin"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("{{Temporary_Password}}");
        assertThatThrownBy(() -> emails.save(EmailScenario.PAYSLIP, "Payslip", "Attached, for {{Pay_Month}}.", null, "admin"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("{{Password_Hint}}");
        assertThatThrownBy(() -> emails.save(EmailScenario.SALARY_REVISION, "Raise", "Hello {{Employee_Name}}", null, "admin"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("{{Effective_Month}}");
    }

    @Test
    @DisplayName("the subject and message are required and bounded")
    void bounds() {
        EmailScenario s = EmailScenario.DOCUMENT_ISSUED;
        assertThatThrownBy(() -> emails.save(s, "  ", "Hello", null, "admin")).hasMessageContaining("subject is required");
        assertThatThrownBy(() -> emails.save(s, "Hi", "", null, "admin")).hasMessageContaining("message is required");
        assertThatThrownBy(() -> emails.save(s, "x".repeat(201), "Hello", null, "admin")).hasMessageContaining("at most 200");
        assertThatThrownBy(() -> emails.save(s, "Hi", "y".repeat(4001), null, "admin")).hasMessageContaining("at most 4000");
    }

    @Test
    @DisplayName("a subject cannot carry a line break, and Windows line breaks in the message are made plain")
    void lineBreaks() {
        EmailScenario s = EmailScenario.DOCUMENT_ISSUED;
        emails.save(s, "One\r\nTwo", "Line 1\r\nLine 2 {{Document_Type}}", null, "admin");
        assertThat(emails.wording(s).subject()).isEqualTo("One Two");
        assertThat(emails.wording(s).body()).isEqualTo("Line 1\nLine 2 {{Document_Type}}");
    }

    @Test
    @DisplayName("a notice that is new can be switched on and off; saving without the switch leaves it where it was")
    void theSwitch() {
        EmailScenario s = EmailScenario.PAYOUT;
        assertThat(emails.isOn(s)).isFalse();
        emails.save(s, s.defaultSubject(), s.defaultBody(), true, "admin");
        assertThat(emails.isOn(s)).isTrue();
        emails.save(s, s.defaultSubject(), s.defaultBody() + "\nPS", null, "admin");
        assertThat(emails.isOn(s)).isTrue();
        emails.save(s, s.defaultSubject(), s.defaultBody(), false, "admin");
        assertThat(emails.isOn(s)).isFalse();
        verify(fx.audit).log(anyString(), anyString(), anyString(), contains("switched it on"));
        verify(fx.audit).log(anyString(), anyString(), anyString(), contains("switched it off"));
    }

    @Test
    @DisplayName("an e-mail that was already being sent cannot be switched off, and one that stays on has no stored switch")
    void cannotSwitchOffWhatWasAlwaysSent() {
        for (EmailScenario s : new EmailScenario[]{EmailScenario.WELCOME, EmailScenario.PAYSLIP, EmailScenario.BANK_CHANGED}) {
            assertThatThrownBy(() -> emails.save(s, s.defaultSubject(), s.defaultBody(), false, "admin"))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("cannot be switched off");
            emails.save(s, s.defaultSubject(), s.defaultBody(), true, "admin");
            assertThat(fx.rows.get(s.name()).getEnabled()).isNull();
            assertThat(emails.isOn(s)).isTrue();
        }
    }

    @Test
    @DisplayName("the termination e-mail is saved by its own service, never here")
    void terminationIsNotSavedHere() {
        assertThatThrownBy(() -> emails.save(EmailScenario.TERMINATION, "Hi", "Hello {{Employee_Name}} {{Last_Working_Day}}", null, "admin"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("a row saved for the termination e-mail is read as its wording")
    void terminationRowIsRead() {
        EmailTemplate row = new EmailTemplate();
        row.setKey("TERMINATION");
        row.setSubject("Goodbye");
        row.setBody("Hello {{Employee_Name}}, last day {{Last_Working_Day}}.");
        fx.rows.put("TERMINATION", row);
        assertThat(emails.wording(EmailScenario.TERMINATION).subject()).isEqualTo("Goodbye");
        assertThat(emails.wording(EmailScenario.TERMINATION).customised()).isTrue();
        assertThat(emails.isOn(EmailScenario.TERMINATION)).isTrue();
    }

    @Test
    @DisplayName("filling stops at one pass; a missing value is left empty and a name nobody supplies stays as typed")
    void onePass() {
        Map<String, String> values = emails.values("Employee_Name", "{{Designation}}", "Designation", "Engineer");
        assertThat(EmailWording.fill("Hello {{Employee_Name}} ({{Designation}})", values)).isEqualTo("Hello {{Designation}} (Engineer)");
        assertThat(emails.values("Designation", null).get("Designation")).isEmpty();
        assertThat(EmailWording.fill("{{Unknown}}", values)).isEqualTo("{{Unknown}}");
        assertThat(EmailWording.fill("{{ Designation }}", values)).isEqualTo("Engineer");
    }

    @Test
    @DisplayName("a reworded e-mail is shown as paragraphs and lines for its HTML part")
    void paragraphs() {
        assertThat(EmailWording.paragraphs("Hello\r\nthere\n\n\nSecond  \n  indented\n\n   \nThird"))
                .containsExactly(java.util.List.of("Hello", "there"), java.util.List.of("Second  ", "  indented"), java.util.List.of("Third"));
    }
}
