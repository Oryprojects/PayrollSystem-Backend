package com.ofps.controller;

import com.ofps.common.PersonalEmail;
import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.TerminationEmailTemplate;
import com.ofps.service.TerminationNotice;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The termination e-mail: its wording (Settings, Admin) and the preview shown before a termination is confirmed. */
@RestController
@RequestMapping("/api/termination-email")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class TerminationEmailController {

    public record WordingRequest(String subject, String body, String assetHandover, String fnfTimeline) {
    }

    public record PreviewRequest(String employeeId, LocalDate lastWorkingDay, String assetHandover, String fnfTimeline,
                                 String personalEmail) {
    }

    @Autowired private TerminationEmailTemplate template;
    @Autowired private TerminationNotice notice;
    @Autowired private EmployeeRepository employeeRepository;

    @GetMapping("/template")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> read() {
        return ResponseEntity.ok(ApiResponse.ok(view(template.current())));
    }

    @PutMapping("/template")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> save(@RequestBody WordingRequest request, Authentication auth) {
        TerminationEmailTemplate.Wording saved = template.save(request.subject(), request.body(), request.assetHandover(),
                request.fnfTimeline(), auth == null ? "system" : auth.getName());
        return ResponseEntity.ok(ApiResponse.ok("Termination e-mail saved", view(saved)));
    }

    /** Exactly what would be sent, and to whom. Sends nothing. */
    @PostMapping("/preview")
    public ResponseEntity<ApiResponse<Map<String, Object>>> preview(@RequestBody PreviewRequest request) {
        Employee e = employeeRepository.findByEmployeeId(request.employeeId() == null ? "" : request.employeeId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found."));
        String personal = request.personalEmail() != null
                ? PersonalEmail.clean(request.personalEmail(), e.getEmail()) : e.getPersonalEmail();
        LocalDate lastDay = request.lastWorkingDay() != null ? request.lastWorkingDay() : e.getLastWorkingDay();
        TerminationEmailTemplate.Wording wording = template.current();
        TerminationEmailTemplate.Mail mail =
                template.render(e.getName(), lastDay, request.assetHandover(), request.fnfTimeline());
        List<String> to = TerminationNotice.recipients(e.getEmail(), personal);
        Optional<LocalDateTime> sent = to.stream().map(notice::sentTo).flatMap(Optional::stream).findFirst();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("to", to.stream().filter(a -> notice.sentTo(a).isEmpty()).toList());
        out.put("subject", mail.subject());
        out.put("body", mail.body());
        out.put("lastWorkingDay", lastDay);
        out.put("assetHandover", request.assetHandover() != null ? request.assetHandover() : wording.assetHandover());
        out.put("fnfTimeline", request.fnfTimeline() != null ? request.fnfTimeline() : wording.fnfTimeline());
        out.put("personalEmail", personal);
        out.put("alreadySentOn", sent.map(LocalDateTime::toLocalDate).orElse(null));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    private static Map<String, Object> view(TerminationEmailTemplate.Wording w) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subject", w.subject());
        out.put("body", w.body());
        out.put("assetHandover", w.assetHandover());
        out.put("fnfTimeline", w.fnfTimeline());
        out.put("placeholders", TerminationEmailTemplate.PLACEHOLDERS);
        out.put("updatedBy", w.updatedBy());
        out.put("updatedAt", w.updatedAt());
        return out;
    }
}
