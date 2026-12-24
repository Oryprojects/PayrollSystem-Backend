package com.ofps.service;

import com.ofps.model.EmailTemplate;
import com.ofps.repository.EmailTemplateRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The wording of the termination e-mail (owner, 2026-12-14). An Admin edits it in Settings. It can only be filled with the four
 * placeholders below: there is deliberately none for a reason, a rating or a comment, so an internal reason cannot reach the
 * person through it.
 */
@Service
public class TerminationEmailTemplate {

    static final String KEY = "TERMINATION";
    public static final List<String> PLACEHOLDERS =
            List.of("Employee_Name", "Last_Working_Day", "Asset_Handover_Instructions", "FnF_Timeline");

    static final String SUBJECT = "OryFolks: end of your employment";
    static final String BODY = "Hello {{Employee_Name}},\n\n"
            + "This is to confirm the end of your employment with OryFolks. Your last working day is {{Last_Working_Day}}.\n\n"
            + "Handing over\n{{Asset_Handover_Instructions}}\n\n"
            + "Full and final settlement\n{{FnF_Timeline}}\n\n"
            + "If you think this message is a mistake, contact HR straight away.";
    public static final String ASSET_HANDOVER = "Please return your laptop, ID card and any other company property to HR on or before "
            + "your last working day, and hand over your work to your Reporting Manager.";
    public static final String FNF_TIMELINE = "HR will tell you when your full and final settlement will be paid.";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);

    /** What is saved (or built in), with the two per-person texts at their defaults. */
    public record Wording(String subject, String body, String assetHandover, String fnfTimeline,
                          String updatedBy, LocalDateTime updatedAt) {
    }

    /** One filled-in e-mail. */
    public record Mail(String subject, String body) {
    }

    @Autowired private EmailTemplateRepository templates;
    @Autowired private AuditLogService auditLogService;

    public Wording current() {
        return templates.findById(KEY)
                .map(t -> new Wording(t.getSubject(), t.getBody(), t.getAssetHandover(), t.getFnfTimeline(),
                        t.getUpdatedBy(), t.getUpdatedAt()))
                .orElseGet(() -> new Wording(SUBJECT, BODY, ASSET_HANDOVER, FNF_TIMELINE, null, null));
    }

    public Wording save(String subject, String body, String assetHandover, String fnfTimeline, String actor) {
        String s = required(subject, "The subject", 200).replaceAll("[\\r\\n]+", " ");
        String b = required(body, "The message", 4000);
        String asset = optional(assetHandover, "The handover instructions", 1500);
        String fnf = optional(fnfTimeline, "The settlement timeline", 500);
        checkPlaceholders(s);
        checkPlaceholders(b);
        for (String must : List.of("Employee_Name", "Last_Working_Day")) {
            if (!EmailWording.uses(b, must)) throw bad("The message must contain {{" + must + "}}.");
        }
        EmailTemplate t = templates.findById(KEY).orElseGet(EmailTemplate::new);
        t.setKey(KEY);
        t.setSubject(s);
        t.setBody(b);
        t.setAssetHandover(asset);
        t.setFnfTimeline(fnf);
        t.setUpdatedBy(actor);
        t.setUpdatedAt(LocalDateTime.now());
        templates.save(t);
        auditLogService.log(actor, "TERMINATION_EMAIL_TEMPLATE_CHANGED", "SETTINGS", "Changed the termination e-mail wording");
        return current();
    }

    /** {@code assetHandover} and {@code fnfTimeline} null mean the saved defaults; blank means leave that part out. */
    public Mail render(String name, LocalDate lastWorkingDay, String assetHandover, String fnfTimeline) {
        Wording w = current();
        Map<String, String> values = new LinkedHashMap<>();
        values.put("Employee_Name", name == null ? "" : name.trim());
        values.put("Last_Working_Day", lastWorkingDay == null ? "to be confirmed by HR" : DAY.format(lastWorkingDay));
        values.put("Asset_Handover_Instructions", text(assetHandover, w.assetHandover()));
        values.put("FnF_Timeline", text(fnfTimeline, w.fnfTimeline()));
        return new Mail(EmailWording.fill(w.subject(), values).replaceAll("[\\r\\n]+", " "), EmailWording.fill(w.body(), values));
    }

    private static String text(String entered, String saved) {
        String value = entered != null ? entered : saved;
        return value == null ? "" : value.trim();
    }

    private static void checkPlaceholders(String wording) {
        for (String name : EmailWording.names(wording)) {
            if (!PLACEHOLDERS.contains(name)) {
                throw bad("{{" + name + "}} is not something this e-mail can fill. Use "
                        + "{{" + String.join("}}, {{", PLACEHOLDERS) + "}}.");
            }
        }
    }

    private static String required(String value, String label, int max) {
        String v = optional(value, label, max);
        if (v == null || v.isEmpty()) throw bad(label + " is required.");
        return v;
    }

    private static String optional(String value, String label, int max) {
        if (value == null) return "";
        String v = value.trim();
        if (v.length() > max) throw bad(label + " can be at most " + max + " characters.");
        return v;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
