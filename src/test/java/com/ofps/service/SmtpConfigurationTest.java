package com.ofps.service;

import com.ofps.controller.SettingsController;
import com.ofps.model.CompanySettings;
import com.ofps.repository.CompanySettingsRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bug SET-007 — SMTP test email failing with "Authentication Failed" /
 * "Connection Failed". Pins the three root-cause fixes:
 *   1. a BLANK password in a settings save must NOT wipe the stored password;
 *   2. port 465 must use implicit SSL (STARTTLS on 465 can never connect);
 *   3. failures must surface as actionable plain-language messages.
 */
class SmtpConfigurationTest {

    // ── 1. Blank password never overwrites the stored credential ─────────────
    @Test
    @DisplayName("saving settings with a blank smtpPassword keeps the stored password")
    void blankPasswordDoesNotWipeStoredCredential() {
        SettingsController ctrl = new SettingsController();
        CompanySettings stored = new CompanySettings();
        stored.setSmtpPassword("real-app-password");

        CompanySettings incoming = new CompanySettings();
        incoming.setSmtpHost("smtp.gmail.com");
        incoming.setSmtpPassword("");                       // form submitted untouched field

        ReflectionTestUtils.invokeMethod(ctrl, "applyAllFields", stored, incoming);

        assertThat(stored.getSmtpPassword()).isEqualTo("real-app-password");
        assertThat(stored.getSmtpHost()).isEqualTo("smtp.gmail.com"); // other fields still apply
    }

    @Test
    @DisplayName("a real new password still updates the stored credential")
    void realPasswordStillUpdates() {
        SettingsController ctrl = new SettingsController();
        CompanySettings stored = new CompanySettings();
        stored.setSmtpPassword("old-password");
        CompanySettings incoming = new CompanySettings();
        incoming.setSmtpPassword("new-app-password");

        ReflectionTestUtils.invokeMethod(ctrl, "applyAllFields", stored, incoming);

        assertThat(stored.getSmtpPassword()).isEqualTo("new-app-password");
    }

    // ── 2. Port-aware TLS mode + fail-fast timeouts ──────────────────────────
    private JavaMailSenderImpl senderFor(int port) {
        CompanySettings cfg = new CompanySettings();
        cfg.setSmtpHost("smtp.gmail.com");
        cfg.setSmtpPort(port);
        cfg.setSmtpUsername("payroll@oryfolks.com");
        cfg.setSmtpPassword("app-password");

        CompanySettingsRepository repo = mock(CompanySettingsRepository.class);
        when(repo.findFirstByOrderByIdDesc()).thenReturn(Optional.of(cfg));

        EmailService svc = new EmailService();
        ReflectionTestUtils.setField(svc, "settingsRepository", repo);
        return ReflectionTestUtils.invokeMethod(svc, "buildSender");
    }

    @Test
    @DisplayName("port 465 → implicit SSL, no STARTTLS; port 587 → STARTTLS; both time out fast")
    void portSelectsTlsMode() {
        Properties ssl = senderFor(465).getJavaMailProperties();
        assertThat(ssl.getProperty("mail.smtp.ssl.enable")).isEqualTo("true");
        assertThat(ssl.getProperty("mail.smtp.starttls.enable")).isNull();

        Properties tls = senderFor(587).getJavaMailProperties();
        assertThat(tls.getProperty("mail.smtp.starttls.enable")).isEqualTo("true");
        assertThat(tls.getProperty("mail.smtp.ssl.enable")).isNull();

        for (Properties p : new Properties[] { ssl, tls }) {
            assertThat(p.getProperty("mail.smtp.connectiontimeout")).isEqualTo("10000");
            assertThat(p.getProperty("mail.smtp.timeout")).isEqualTo("10000");
        }
    }

    // ── 3. Actionable failure messages ───────────────────────────────────────
    private String explain(Exception e) {
        EmailService svc = new EmailService();
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost("smtp.gmail.com");
        s.setPort(587);
        return ReflectionTestUtils.invokeMethod(svc, "explainSmtpFailure", e, s);
    }

    @Test
    @DisplayName("auth failure → tells the admin to use a Gmail App Password")
    void authFailureIsActionable() {
        Exception e = new RuntimeException("Mail server connection failed",
                new jakarta.mail.AuthenticationFailedException("535-5.7.8 Username and Password not accepted"));
        assertThat(explain(e))
                .contains("username or password is wrong")
                .contains("App Password");
    }

    @Test
    @DisplayName("connection failure → names the host/port and the two valid ports")
    void connectFailureIsActionable() {
        Exception e = new RuntimeException("Couldn't connect",
                new java.net.ConnectException("Connection timed out"));
        assertThat(explain(e))
                .contains("smtp.gmail.com:587")
                .contains("587")
                .contains("465");
    }

    // ── RC-11 / QA bug SET-007 residual: the "Send Test Email" button used to always
    //    test the DB-saved config, never the values just typed into the form. These
    //    tests inspect the resolved config directly (never calling sender.send()), the
    //    same hermetic style as the tests above — no real network I/O. ──────────────

    private EmailService serviceWithSavedConfig(String host, Integer port, String username, String password) {
        CompanySettings cfg = new CompanySettings();
        cfg.setSmtpHost(host);
        cfg.setSmtpPort(port);
        cfg.setSmtpUsername(username);
        cfg.setSmtpPassword(password);
        CompanySettingsRepository repo = mock(CompanySettingsRepository.class);
        when(repo.findFirstByOrderByIdDesc()).thenReturn(Optional.of(cfg));
        EmailService svc = new EmailService();
        ReflectionTestUtils.setField(svc, "settingsRepository", repo);
        return svc;
    }

    private EmailService.SmtpConfig resolve(EmailService svc, String host, Integer port, String user, String pass) {
        return ReflectionTestUtils.invokeMethod(svc, "resolveOverrideConfig", host, port, user, pass);
    }

    @Test
    @DisplayName("RC-11 override path: every value the admin typed is used verbatim, not the saved config")
    void overridePath_usesFormValuesVerbatim() {
        EmailService svc = serviceWithSavedConfig("saved.smtp.com", 587, "saved-user", "saved-pass");

        EmailService.SmtpConfig merged = resolve(svc, "typed.smtp.com", 465, "typed-user", "typed-pass");

        assertThat(merged.host()).isEqualTo("typed.smtp.com");
        assertThat(merged.port()).isEqualTo(465);
        assertThat(merged.username()).isEqualTo("typed-user");
        assertThat(merged.password()).isEqualTo("typed-pass");
    }

    @Test
    @DisplayName("RC-11 legacy no-override path: buildSender() still resolves the DB-saved config, unchanged by the refactor")
    void legacyPath_stillUsesDbSavedConfigUnchanged() {
        EmailService svc = serviceWithSavedConfig("saved.smtp.com", 465, "saved-user", "saved-pass");

        JavaMailSenderImpl sender = ReflectionTestUtils.invokeMethod(svc, "buildSender");

        assertThat(sender.getHost()).isEqualTo("saved.smtp.com");
        assertThat(sender.getPort()).isEqualTo(465);
        assertThat(sender.getUsername()).isEqualTo("saved-user");
    }

    @Test
    @DisplayName("RC-11: blank password override falls back to the saved password, not an empty one")
    void blankPasswordOverride_fallsBackToSavedPassword() {
        EmailService svc = serviceWithSavedConfig("saved.smtp.com", 587, "saved-user", "real-saved-password");

        // Admin edited host and username but left the password field blank — its
        // placeholder says "leave blank to keep the saved one", and the saved password
        // is never echoed back to the client in the first place.
        EmailService.SmtpConfig merged = resolve(svc, "typed.smtp.com", null, "typed-user", "");

        assertThat(merged.host()).isEqualTo("typed.smtp.com");
        assertThat(merged.username()).isEqualTo("typed-user");
        assertThat(merged.password()).isEqualTo("real-saved-password"); // NOT blank
    }

    @Test
    @DisplayName("RC-11: blank host/port override falls back to the saved host/port")
    void blankHostAndPortOverride_fallBackToSaved() {
        EmailService svc = serviceWithSavedConfig("saved.smtp.com", 465, "saved-user", "saved-pass");

        EmailService.SmtpConfig merged = resolve(svc, "", null, "typed-user", "typed-pass");

        assertThat(merged.host()).isEqualTo("saved.smtp.com");
        assertThat(merged.port()).isEqualTo(465);
    }

    @Test
    @DisplayName("RC-11: an overridden port still gets the correct port-465-SSL vs STARTTLS treatment")
    void overrideConfig_stillGetsCorrectTlsMode() {
        EmailService svc = serviceWithSavedConfig("saved.smtp.com", 587, "saved-user", "saved-pass");
        EmailService.SmtpConfig merged = resolve(svc, "typed.smtp.com", 465, "typed-user", "typed-pass");

        JavaMailSenderImpl sender = ReflectionTestUtils.invokeMethod(svc, "buildSenderFrom", merged);

        assertThat(sender.getJavaMailProperties().getProperty("mail.smtp.ssl.enable")).isEqualTo("true");
        assertThat(sender.getJavaMailProperties().getProperty("mail.smtp.starttls.enable")).isNull();
    }

    @Test
    @DisplayName("RC-11: no saved config and no username/password typed → rejected with an actionable message, no send attempted")
    void noUsableConfig_sendTestEmailThrowsActionableError() {
        CompanySettingsRepository repo = mock(CompanySettingsRepository.class);
        when(repo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        EmailService svc = new EmailService();
        ReflectionTestUtils.setField(svc, "settingsRepository", repo);

        assertThatThrownBy(() ->
                svc.sendTestEmail("someone@oryfolks.com", "typed.smtp.com", null, "", "", null))
            .isInstanceOf(Exception.class)
            .hasMessageContaining("SMTP host, username, and password are required");
    }
}
