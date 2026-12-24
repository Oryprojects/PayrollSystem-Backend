package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.service.AutomatedEmails;
import com.ofps.service.EmailScenario;
import com.ofps.service.TerminationEmailTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The wording of every automated e-mail, for the Admin's Settings → E-mails screen (owner, 2026-12-15). */
@RestController
@RequestMapping("/api/email-templates")
@PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
public class EmailTemplateController {

    /** {@code enabled} may be left out (null) to keep the switch; {@code assetHandover} and {@code fnfTimeline} are the termination e-mail's only. */
    public record WordingRequest(String subject, String body, Boolean enabled, String assetHandover, String fnfTimeline) {
    }

    @Autowired private AutomatedEmails emails;
    @Autowired private TerminationEmailTemplate termination;

    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (EmailScenario s : EmailScenario.values()) out.add(view(s));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PutMapping("/{key}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> save(@PathVariable String key, @RequestBody WordingRequest request,
                                                                 Authentication auth) {
        EmailScenario scenario = scenario(key);
        String actor = auth == null ? "system" : auth.getName();
        if (scenario == EmailScenario.TERMINATION) {
            if (request.enabled() != null && !request.enabled()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This e-mail cannot be switched off.");
            }
            termination.save(request.subject(), request.body(), request.assetHandover(), request.fnfTimeline(), actor);
        } else {
            emails.save(scenario, request.subject(), request.body(), request.enabled(), actor);
        }
        return ResponseEntity.ok(ApiResponse.ok(scenario.label() + " e-mail saved", view(scenario)));
    }

    private static EmailScenario scenario(String key) {
        try {
            return EmailScenario.valueOf(key == null ? "" : key.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such e-mail.");
        }
    }

    private Map<String, Object> view(EmailScenario s) {
        AutomatedEmails.Wording w = emails.wording(s);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", s.name());
        out.put("label", s.label());
        out.put("when", s.when());
        out.put("who", s.who());
        out.put("optional", s.optional());
        out.put("enabled", w.enabled());
        out.put("subject", w.subject());
        out.put("body", w.body());
        out.put("defaultSubject", s.defaultSubject());
        out.put("defaultBody", s.defaultBody());
        out.put("customised", w.customised());
        List<Map<String, String>> placeholders = new ArrayList<>();
        s.placeholders().forEach(p -> placeholders.add(Map.of("name", p.name(), "hint", p.hint())));
        out.put("placeholders", placeholders);
        out.put("required", s.required());
        if (s == EmailScenario.TERMINATION) {
            TerminationEmailTemplate.Wording t = termination.current();
            out.put("assetHandover", t.assetHandover());
            out.put("fnfTimeline", t.fnfTimeline());
            out.put("defaultAssetHandover", TerminationEmailTemplate.ASSET_HANDOVER);
            out.put("defaultFnfTimeline", TerminationEmailTemplate.FNF_TIMELINE);
        }
        out.put("updatedBy", w.updatedBy());
        out.put("updatedAt", w.updatedAt());
        return out;
    }
}
