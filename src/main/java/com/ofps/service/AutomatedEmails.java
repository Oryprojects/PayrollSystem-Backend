package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.model.EmailTemplate;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmailTemplateRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The wording of every automated e-mail (owner, 2026-12-15): what an Admin saved in Settings, or what is built in
 * ({@link EmailScenario}) when nothing was saved. The e-mail is filled in from the placeholders its scenario allows, nothing
 * else, so an internal reason cannot reach a person through it.
 *
 * <p>Saving the built-in wording unchanged does not count as rewording it: the e-mails that have a designed HTML version keep it
 * until the text really differs.
 */
@Service
public class AutomatedEmails {

    /** What an e-mail currently says, and whether it goes out. */
    public record Wording(EmailScenario scenario, String subject, String body, boolean enabled, boolean customised,
                          String updatedBy, LocalDateTime updatedAt) {
    }

    /** One filled-in e-mail. {@code customised} is true when an Admin changed the text from the built-in wording. */
    public record Rendered(String subject, String body, boolean customised) {
    }

    @Autowired private EmailTemplateRepository templates;
    @Autowired private AuditLogService auditLogService;
    @Autowired private CompanySettingsRepository settingsRepository;

    @Value("${app.frontend.url:http://localhost:5174}")
    private String frontendUrl;

    public Wording wording(EmailScenario scenario) {
        Optional<EmailTemplate> row = templates.findById(scenario.name());
        String subject = row.map(EmailTemplate::getSubject).orElse(scenario.defaultSubject());
        String body = row.map(EmailTemplate::getBody).orElse(scenario.defaultBody());
        boolean customised = row.isPresent() && (!subject.equals(scenario.defaultSubject()) || !body.equals(scenario.defaultBody()));
        boolean enabled = !scenario.optional() || row.map(EmailTemplate::getEnabled).orElse(Boolean.FALSE);
        return new Wording(scenario, subject, body, enabled, customised,
                row.map(EmailTemplate::getUpdatedBy).orElse(null), row.map(EmailTemplate::getUpdatedAt).orElse(null));
    }

    /** False only for a notice that is still switched off. */
    public boolean isOn(EmailScenario scenario) {
        return wording(scenario).enabled();
    }

    /**
     * The e-mail, filled in. {@code Company_Name} and {@code Login_URL} are always supplied; the caller gives the rest as
     * name, value pairs (see {@link #values}). A value that is missing is left out, not printed as "null".
     */
    public Rendered compose(EmailScenario scenario, Map<String, String> values) {
        Wording w = wording(scenario);
        return new Rendered(EmailWording.fill(w.subject(), values).replaceAll("[\\r\\n]+", " "),
                EmailWording.fill(w.body(), values), w.customised());
    }

    /** The values every scenario can use, plus the given name, value pairs. Null values become empty. */
    public Map<String, String> values(String... nameAndValue) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("Company_Name", companyName());
        out.put("Login_URL", frontendUrl);
        for (int i = 0; i + 1 < nameAndValue.length; i += 2) {
            String v = nameAndValue[i + 1];
            out.put(nameAndValue[i], v == null ? "" : v.trim());
        }
        return out;
    }

    /**
     * Saves the wording of one e-mail. {@code enabled} null leaves the switch as it is; false is refused for an e-mail that was
     * already sent before it could be switched.
     */
    public Wording save(EmailScenario scenario, String subject, String body, Boolean enabled, String actor) {
        if (scenario == EmailScenario.TERMINATION) {
            throw new IllegalStateException("The termination e-mail is saved by TerminationEmailTemplate.");
        }
        String s = required(subject, "The subject", 200).replaceAll("[\\r\\n]+", " ");
        String b = required(body, "The message", 4000).replace("\r\n", "\n");
        checkPlaceholders(scenario, s);
        checkPlaceholders(scenario, b);
        for (String must : scenario.required()) {
            if (!EmailWording.uses(b, must)) throw bad("The message must contain {{" + must + "}}.");
        }
        if (enabled != null && !enabled && !scenario.optional()) {
            throw bad("This e-mail cannot be switched off.");
        }
        Optional<EmailTemplate> existing = templates.findById(scenario.name());
        boolean wasOn = wording(scenario).enabled();
        EmailTemplate t = existing.orElseGet(EmailTemplate::new);
        t.setKey(scenario.name());
        t.setSubject(s);
        t.setBody(b);
        if (scenario.optional()) {
            t.setEnabled(enabled != null ? enabled : existing.map(EmailTemplate::getEnabled).orElse(null));
        }
        t.setUpdatedBy(actor);
        t.setUpdatedAt(LocalDateTime.now());
        templates.save(t);
        Wording now = wording(scenario);
        String what = "Changed the " + scenario.label() + " e-mail wording";
        if (scenario.optional() && wasOn != now.enabled()) {
            what += " and switched it " + (now.enabled() ? "on" : "off");
        }
        auditLogService.log(actor, "EMAIL_TEMPLATE_CHANGED", "SETTINGS", what);
        return now;
    }

    private void checkPlaceholders(EmailScenario scenario, String wording) {
        List<String> allowed = scenario.placeholderNames();
        for (String name : EmailWording.names(wording)) {
            if (!allowed.contains(name)) {
                throw bad("{{" + name + "}} is not something this e-mail can fill. Use "
                        + "{{" + String.join("}}, {{", allowed) + "}}.");
            }
        }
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

    private static String required(String value, String label, int max) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) throw bad(label + " is required.");
        if (v.length() > max) throw bad(label + " can be at most " + max + " characters.");
        return v;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
