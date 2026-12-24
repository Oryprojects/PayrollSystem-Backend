package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.repository.CompanySettingsRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.util.Map;

/**
 * Renders the HTML part of outgoing emails from Thymeleaf templates under
 * {@code resources/templates/email/} — the same engine that renders the payslip PDF,
 * so branding lives in one template system.
 *
 * <p>Every template automatically receives {@code companyName} (from Settings),
 * {@code frontendUrl} and {@code year}; callers add the mail-specific variables.
 * Rendering failures are the caller's concern: {@link EmailService} falls back to
 * the plain-text body rather than blocking the send.
 */
@Service
public class EmailTemplateService {

    @Autowired
    private TemplateEngine templateEngine;

    @Autowired
    private CompanySettingsRepository settingsRepository;

    @Value("${app.frontend.url:http://localhost:5174}")
    private String frontendUrl;

    /** Renders {@code templates/email/<template>.html} with the given variables. */
    public String render(String template, Map<String, Object> vars) {
        Context ctx = new Context();
        ctx.setVariable("companyName", companyName());
        ctx.setVariable("frontendUrl", frontendUrl);
        ctx.setVariable("year", java.time.Year.now().getValue());
        // Logo is an inline (cid:) attachment added by EmailService; only advertise it when the
        // asset is actually bundled, so a missing file can never leave a broken-image box.
        if (PayslipPdfService.extractAsset(EmailService.LOGO_ASSET) != null) {
            ctx.setVariable("logoCid", EmailService.LOGO_CID);
        }
        ctx.setVariables(vars);
        return templateEngine.process("email/" + template, ctx);
    }

    private String companyName() {
        try {
            return settingsRepository.findFirstByOrderByIdDesc()
                    .map(CompanySettings::getCompanyName)
                    .filter(n -> n != null && !n.isBlank())
                    .orElse("Ory Folks");
        } catch (Exception e) {
            return "Ory Folks";
        }
    }
}
