package com.ofps.service;

import com.ofps.model.EmailOutbox;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmailOutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import jakarta.mail.internet.MimeMessage;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The outbox contract (V50): every business mail leaves a row; the outcome is on
 * the row; bodies carrying a one-time secret are withheld and can never be
 * re-sent; a failed swallow-style mail records instead of vanishing into stderr.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EmailOutboxRecordingTest {

    @Mock private JavaMailSender fallbackMailSender;
    @Mock private CompanySettingsRepository settingsRepository;
    @Mock private EmailOutboxRepository outboxRepository;
    @Mock private EmailTemplateService templateService;

    @InjectMocks private EmailService emailService;

    private final AutomatedEmailsFixture wording = new AutomatedEmailsFixture();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(emailService, "frontendUrl", "http://localhost:5174");
        ReflectionTestUtils.setField(emailService, "automated", wording.emails);
        // No DB SMTP config → EmailService uses the injected fallback sender.
        when(settingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        // Outbox saves echo the row back (like JPA would).
        when(outboxRepository.save(any(EmailOutbox.class))).thenAnswer(inv -> inv.getArgument(0));
        // Templates render by default; individual tests override to simulate breakage.
        when(templateService.render(anyString(), anyMap())).thenReturn("<html>ok</html>");
        // Real MimeMessage so MimeMessageHelper can populate it.
        when(fallbackMailSender.createMimeMessage())
                .thenAnswer(inv -> new JavaMailSenderImpl().createMimeMessage());
    }

    private EmailOutbox savedRow() {
        ArgumentCaptor<EmailOutbox> captor = ArgumentCaptor.forClass(EmailOutbox.class);
        verify(outboxRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getValue();   // last save = final state of the row
    }

    // ── Success path ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("a sent OTP leaves a SENT row with the body withheld (it carries the code)")
    void otpRecordsSentWithWithheldBody() {
        emailService.sendOtpEmail("user@oryfolks.com", "123456");

        verify(fallbackMailSender).send(any(MimeMessage.class));
        EmailOutbox row = savedRow();
        assertThat(row.getMailType()).isEqualTo(EmailOutbox.MailType.OTP);
        assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
        assertThat(row.getAttempts()).isEqualTo(1);
        assertThat(row.getSentAt()).isNotNull();
        assertThat(row.getBodyText()).isEqualTo(EmailService.BODY_WITHHELD);
        assertThat(row.getBodyHtml()).isNull();
        assertThat(row.isRetryable()).as("nothing stored → nothing to retry").isFalse();
    }

    @Test
    @DisplayName("welcome credentials: the temp password never reaches the outbox")
    void welcomeCredentialsBodyIsWithheld() {
        emailService.sendWelcomeCredentials("new@oryfolks.com", "New Joiner", "njoiner", "Temp@1234567");

        EmailOutbox row = savedRow();
        assertThat(row.getMailType()).isEqualTo(EmailOutbox.MailType.WELCOME_CREDENTIALS);
        assertThat(row.getBodyText()).doesNotContain("Temp@1234567");
        assertThat(row.getBodyHtml()).isNull();
        assertThat(row.isRetryable()).isFalse();
    }

    @Test
    @DisplayName("a welcome e-mail an Admin reworded: the new subject and text, in the reworded layout, and still no password in the outbox")
    void rewordedWelcome() {
        wording.emails.save(EmailScenario.WELCOME, "Hi from the team", "Hello {{Employee_Name}}, your password is {{Temporary_Password}}.", null, "admin");

        emailService.sendWelcomeCredentials("new@oryfolks.com", "New Joiner", "njoiner", "Temp@1234567");

        verify(templateService).render(eq("custom-message"), argThat(m -> "Hi from the team".equals(m.get("heading"))));
        verify(templateService, never()).render(eq("welcome-credentials"), anyMap());
        EmailOutbox row = savedRow();
        assertThat(row.getSubject()).isEqualTo("Hi from the team");
        assertThat(row.getBodyText()).isEqualTo(EmailService.BODY_WITHHELD);
        assertThat(row.getBodyHtml()).isNull();
    }

    @Test
    @DisplayName("a welcome e-mail nobody reworded keeps its designed layout")
    void builtInWelcomeKeepsItsLayout() {
        emailService.sendWelcomeCredentials("new@oryfolks.com", "New Joiner", "njoiner", "Temp@1234567");

        verify(templateService).render(eq("welcome-credentials"), anyMap());
        verify(templateService, never()).render(eq("custom-message"), anyMap());
        assertThat(savedRow().getSubject()).isEqualTo("Welcome to OFPS — Your Login Credentials");
    }

    @Test
    @DisplayName("a payslip e-mail an Admin reworded is sent with the new subject and text, and the PDF still attached")
    void rewordedPayslip() throws Exception {
        wording.emails.save(EmailScenario.PAYSLIP, "Your slip for {{Pay_Month}}",
                "Hello {{Employee_Name}}, the {{Pay_Month}} slip is attached. Open it with {{Password_Hint}}.", null, "admin");

        emailService.sendPayslipWithAttachment("asha@oryfolks.com", "Asha", "November", 2026, new byte[]{1, 2, 3}, "your PAN");

        verify(templateService).render(eq("custom-message"), argThat(m -> "Your slip for November".equals(m.get("heading"))));
        EmailOutbox row = savedRow();
        assertThat(row.getSubject()).isEqualTo("Your slip for November");
        assertThat(row.getBodyText()).isEqualTo("Hello Asha, the November slip is attached. Open it with your PAN.");
        assertThat(row.isHasAttachment()).isTrue();
    }

    @Test
    @DisplayName("an ops alert stores its full body and stays retryable")
    void syncAlertStoresBodyAndIsRetryable() {
        emailService.sendSyncFailureAlert("alerts@oryfolks.com", "July", 2026, 3);

        verify(fallbackMailSender).send(any(SimpleMailMessage.class));
        EmailOutbox row = savedRow();
        assertThat(row.getMailType()).isEqualTo(EmailOutbox.MailType.ATTENDANCE_SYNC_FAILURE);
        assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
        assertThat(row.getBodyText()).contains("Automatic attendance sync failed", "July");
        assertThat(row.isRetryable()).isTrue();
    }

    // ── Failure paths ────────────────────────────────────────────────────────

    @Test
    @DisplayName("a failed OTP records FAILED + error and still throws MailException (anti-enumeration contract)")
    void failedOtpRecordsAndRethrows() {
        doThrow(new MailSendException("connection refused"))
                .when(fallbackMailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> emailService.sendOtpEmail("user@oryfolks.com", "123456"))
                .isInstanceOf(MailException.class);

        EmailOutbox row = savedRow();
        assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.FAILED);
        assertThat(row.getAttempts()).isEqualTo(1);
        assertThat(row.getLastError()).contains("connection refused");
        assertThat(row.getNextAttemptAt()).isNotNull();
    }

    @Test
    @DisplayName("a failed password-changed notice is swallowed but recorded as retryable FAILED")
    void failedNoticeIsSwallowedButRecorded() {
        doThrow(new MailSendException("SMTP down"))
                .when(fallbackMailSender).send(any(MimeMessage.class));

        assertThatCode(() -> emailService.sendPasswordChangedNotice("user@oryfolks.com", "the change form"))
                .doesNotThrowAnyException();

        EmailOutbox row = savedRow();
        assertThat(row.getMailType()).isEqualTo(EmailOutbox.MailType.PASSWORD_CHANGED);
        assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.FAILED);
        assertThat(row.isRetryable()).as("no secret in the body → the sweep may retry it").isTrue();
        assertThat(row.getBodyText()).isNotEqualTo(EmailService.BODY_WITHHELD);
    }

    @Test
    @DisplayName("a 2FA-reset notice is recorded as TWO_FACTOR_RESET, names who did it, and carries no secret")
    void twoFactorResetNoticeIsRecorded() {
        emailService.sendTwoFactorResetNotice("asha@oryfolks.com", "boss");

        EmailOutbox row = savedRow();
        assertThat(row.getMailType()).isEqualTo(EmailOutbox.MailType.TWO_FACTOR_RESET);
        assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
        assertThat(row.getRecipient()).isEqualTo("asha@oryfolks.com");
        assertThat(row.getSubject()).contains("Two-factor");
        assertThat(row.getBodyText()).contains("boss").contains("asha@oryfolks.com").contains("did NOT ask for this");
        assertThat(row.isRetryable()).as("no secret in the body → the sweep may retry it").isTrue();
    }

    @Test
    @DisplayName("a failing 2FA-reset notice never throws (the reset has already happened) and is kept for retry")
    void failingTwoFactorResetNoticeIsSwallowed() {
        doThrow(new MailSendException("SMTP down")).when(fallbackMailSender).send(any(MimeMessage.class));

        assertThatCode(() -> emailService.sendTwoFactorResetNotice("asha@oryfolks.com", "boss"))
                .doesNotThrowAnyException();

        EmailOutbox row = savedRow();
        assertThat(row.getMailType()).isEqualTo(EmailOutbox.MailType.TWO_FACTOR_RESET);
        assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.FAILED);
        assertThat(row.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("a broken template degrades to plain text — the mail still goes")
    void brokenTemplateFallsBackToPlainText() {
        when(templateService.render(anyString(), anyMap()))
                .thenThrow(new RuntimeException("template broken"));

        emailService.sendOtpEmail("user@oryfolks.com", "123456");

        verify(fallbackMailSender).send(any(SimpleMailMessage.class));   // plain-text path
        assertThat(savedRow().getStatus()).isEqualTo(EmailOutbox.Status.SENT);
    }

    // ── Resend guard-rails ───────────────────────────────────────────────────

    @Test
    @DisplayName("resendOutboxRow refuses withheld bodies and attachment rows")
    void resendRefusesSecretsAndAttachments() {
        EmailOutbox withheld = new EmailOutbox();
        withheld.setStatus(EmailOutbox.Status.FAILED);
        withheld.setBodyText(EmailService.BODY_WITHHELD);
        assertThat(emailService.resendOutboxRow(withheld)).isFalse();

        EmailOutbox attachment = new EmailOutbox();
        attachment.setStatus(EmailOutbox.Status.FAILED);
        attachment.setBodyText("cover letter");
        attachment.setHasAttachment(true);
        assertThat(emailService.resendOutboxRow(attachment)).isFalse();

        verify(fallbackMailSender, never()).send(any(SimpleMailMessage.class));
        verify(fallbackMailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("resendOutboxRow re-sends a stored body and marks the row SENT")
    void resendSendsStoredBody() {
        EmailOutbox row = new EmailOutbox();
        row.setStatus(EmailOutbox.Status.FAILED);
        row.setRecipient("alerts@oryfolks.com");
        row.setSubject("WARNING: Attendance Sync Failed - July 2026");
        row.setBodyText("stored body");
        row.setAttempts(1);

        assertThat(emailService.resendOutboxRow(row)).isTrue();

        verify(fallbackMailSender).send(any(SimpleMailMessage.class));
        assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
        assertThat(row.getAttempts()).isEqualTo(2);
    }
}
