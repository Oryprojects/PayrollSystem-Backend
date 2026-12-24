package com.ofps.service;

import com.ofps.repository.CompanySettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Renders the real templates under {@code resources/templates/email/} through a real
 * Thymeleaf engine — this is what proves the shared layout wiring
 * ({@code layout :: wrap(~{:: section}, …)}) actually resolves, which no mock can.
 */
class EmailTemplateRenderTest {

    private EmailTemplateService svc;

    @BeforeEach
    void setUp() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        // SpringTemplateEngine, not the OGNL-based plain TemplateEngine — Spring Boot
        // excludes OGNL and injects exactly this engine in production.
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);

        CompanySettingsRepository settingsRepository = Mockito.mock(CompanySettingsRepository.class);
        Mockito.when(settingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());

        svc = new EmailTemplateService();
        ReflectionTestUtils.setField(svc, "templateEngine", engine);
        ReflectionTestUtils.setField(svc, "settingsRepository", settingsRepository);
        ReflectionTestUtils.setField(svc, "frontendUrl", "http://portal.test");
    }

    @Test
    @DisplayName("otp: code, expiry and the shared layout all render")
    void otpTemplate() {
        String html = svc.render("otp", Map.of("otp", "123456", "expiryMinutes", 10));
        assertThat(html)
                .contains("123456")
                .contains("10")
                .contains("Ory Folks")                       // default company name
                .contains("Your verification code")           // layout title param
                .contains("automated message");               // shared footer
    }

    @Test
    @DisplayName("welcome-credentials: identity, credentials and login link render")
    void welcomeTemplate() {
        String html = svc.render("welcome-credentials", Map.of(
                "name", "New Joiner", "email", "new@oryfolks.com",
                "username", "njoiner", "tempPassword", "Tmp@1234", "loginUrl", "http://portal.test"));
        assertThat(html)
                .contains("New Joiner")
                .contains("new@oryfolks.com")
                .contains("njoiner")
                .contains("Tmp@1234")
                .contains("http://portal.test");
    }

    @Test
    @DisplayName("custom-message: a reworded e-mail shows as typed, in paragraphs, and never as HTML")
    void customMessageTemplate() {
        String html = svc.render("custom-message", Map.of("heading", "A note for you",
                "paragraphs", com.ofps.service.EmailWording.paragraphs(
                        "Hello <b>Asha</b>,\n\nLine one\n  Line two & more\n\n<script>alert(1)</script>")));
        assertThat(html)
                .contains("A note for you")                  // layout title
                .contains("Hello &lt;b&gt;Asha&lt;/b&gt;,")   // escaped
                .contains("Line two &amp; more")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .doesNotContain("<script>")
                .doesNotContain("A mail whose wording")           // the template note stays out of the mail
                .contains("automated message");               // shared footer
        assertThat(html.split("<p ", -1).length - 1).isGreaterThanOrEqualTo(3);   // three paragraphs
    }

    @Test
    @DisplayName("password-changed: context and the incident guidance render")
    void passwordChangedTemplate() {
        String html = svc.render("password-changed", Map.of(
                "email", "user@oryfolks.com", "changedAt", "2026-07-29T12:00",
                "context", "the signed-in form", "loginUrl", "http://portal.test"));
        assertThat(html)
                .contains("user@oryfolks.com")
                .contains("the signed-in form")
                .contains("Didn't make this change?");
    }

    @Test
    @DisplayName("payslip-attachment: the scheme-aware password hint renders")
    void payslipTemplate() {
        String html = svc.render("payslip-attachment", Map.of(
                "name", "Employee", "month", "July", "year", 2026,
                "passwordHint", "your Employee ID (EMP-2026-001) immediately followed by your date of birth as DDMMYYYY"));
        assertThat(html)
                .contains("July")
                .contains("EMP-2026-001")
                .contains("password-protected");
    }

    @Test
    @DisplayName("every email carries the brand logo as an inline cid: image, above the navy band")
    void layoutReferencesTheInlineLogo() {
        String html = svc.render("otp", Map.of("otp", "123456", "expiryMinutes", 10));

        assertThat(html).contains("src=\"cid:brandLogo\"");
        assertThat(html.indexOf("cid:brandLogo")).isLessThan(html.indexOf("#1f2a44"));
    }
}
