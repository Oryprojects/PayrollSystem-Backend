package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.EmployeeDocument;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.AuditLogService;
import com.ofps.service.EmployeeDocumentService;
import com.ofps.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Documents the company gives a person: Form 16 and the settlement, relieving and experience letters. HR or Admin uploads the
 * PDF; the person downloads it from their own sign-in, also after they have left.
 */
@RestController
@RequestMapping("/api/hr/issued-documents")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class IssuedDocumentController {

    @Autowired private EmployeeDocumentService documents;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private AuditLogService auditLogService;
    @Autowired private NotificationService notifications;
    @Autowired private org.springframework.context.ApplicationEventPublisher events;

    @GetMapping("/{employeeId}")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list(@PathVariable String employeeId) {
        return ResponseEntity.ok(ApiResponse.ok(documents.listIssued(employeeId).stream()
                .map(IssuedDocumentController::row).toList()));
    }

    @GetMapping("/file/{id}")
    public ResponseEntity<byte[]> file(@PathVariable Long id) throws IOException {
        EmployeeDocument d;
        try {
            d = documents.getAny(id);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        }
        if (!"ISSUED".equals(d.getStatus())) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found");
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_PDF);
        headers.setContentDispositionFormData("attachment", d.getOriginalFilename());
        return new ResponseEntity<>(documents.downloadAny(id), headers, HttpStatus.OK);
    }

    @PostMapping("/{employeeId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> issue(@PathVariable String employeeId,
            @RequestParam("file") MultipartFile file, @RequestParam("documentType") String documentType,
            Authentication auth) throws IOException {
        var person = employeeRepository.findByEmployeeId(employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found."));
        EmployeeDocument saved;
        try {
            saved = documents.issue(employeeId, documentType, file, auth.getName());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        auditLogService.log(auth.getName(), "DOCUMENT_ISSUED", "EMPLOYEE",
                "Issued " + saved.getDocumentType() + " to " + person.getName() + " (" + employeeId + ")");
        if (person.getEmail() != null) {
            notifications.notifyByEmail(person.getEmail(), Category.GENERAL, "A new document from HR",
                    "HR added a document for you. It is under Documents from HR on your profile.", "DOCUMENT", null);
        }
        if (events != null) events.publishEvent(new com.ofps.service.DocumentIssuedEvent(employeeId, saved.getDocumentType()));
        return ResponseEntity.ok(ApiResponse.ok("Document added.", row(saved)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<String>> withdraw(@PathVariable Long id, Authentication auth) {
        EmployeeDocument removed;
        try {
            removed = documents.withdraw(id, auth.getName());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        }
        auditLogService.log(auth.getName(), "DOCUMENT_WITHDRAWN", "EMPLOYEE",
                "Removed " + removed.getDocumentType() + " issued to " + removed.getEmployeeId());
        return ResponseEntity.ok(ApiResponse.ok("Document removed.", null));
    }

    private static Map<String, Object> row(EmployeeDocument d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("documentType", d.getDocumentType());
        m.put("originalFilename", d.getOriginalFilename());
        m.put("fileSizeBytes", d.getFileSizeBytes());
        m.put("createdAt", d.getCreatedAt());
        m.put("createdBy", d.getCreatedBy());
        return m;
    }
}
