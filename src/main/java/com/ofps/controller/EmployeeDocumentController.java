package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.EmployeeDocument;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.EmployeeDocumentService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/employee/documents")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
public class EmployeeDocumentController {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private EmployeeDocumentService employeeDocumentService;

    private Employee resolveEmployee(Principal principal) {
        if (principal == null) return null;
        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) return null;
        return employeeRepository.findByEmail(user.getEmail()).orElse(null);
    }

    private Map<String, Object> toSummary(EmployeeDocument d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("documentType", d.getDocumentType());
        m.put("originalFilename", d.getOriginalFilename());
        m.put("contentType", d.getContentType());
        m.put("fileSizeBytes", d.getFileSizeBytes());
        m.put("status", d.getStatus());
        m.put("notes", d.getNotes());
        m.put("reviewedBy", d.getReviewedBy());
        m.put("reviewedAt", d.getReviewedAt());
        m.put("reviewNote", d.getReviewNote());
        m.put("createdAt", d.getCreatedAt());
        return m;
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam("documentType") String documentType,
            @RequestParam(value = "notes", required = false) String notes,
            Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        }
        try {
            EmployeeDocument saved = employeeDocumentService.upload(
                    employee.getEmployeeId(), documentType, file, notes, principal.getName());
            return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(toSummary(saved)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(ApiResponse.error("Upload failed: " + e.getMessage()));
        }
    }

    @com.ofps.security.LeaverMayUse
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> listMine(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.ok(ApiResponse.ok(List.of()));

        List<Map<String, Object>> docs = employeeDocumentService.listMine(employee.getEmployeeId())
                .stream().map(this::toSummary).collect(Collectors.toList());
        return ResponseEntity.ok(ApiResponse.ok(docs));
    }

    @com.ofps.security.LeaverMayUse
    @GetMapping("/{id}/download")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<byte[]> download(@PathVariable Long id, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        try {
            EmployeeDocument doc = employeeDocumentService.getOwned(id, employee.getEmployeeId());
            byte[] bytes = employeeDocumentService.download(id, employee.getEmployeeId());
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType(doc.getContentType()));
            headers.setContentDispositionFormData("attachment", doc.getOriginalFilename());
            return new ResponseEntity<>(bytes, headers, HttpStatus.OK);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/submit")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> submitForReview(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        }
        try {
            List<Map<String, Object>> submitted = employeeDocumentService
                    .submitForReview(employee.getEmployeeId(), principal.getName())
                    .stream().map(this::toSummary).collect(Collectors.toList());
            return ResponseEntity.ok(ApiResponse.ok(submitted));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> deleteMine(@PathVariable Long id, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        try {
            employeeDocumentService.deleteMine(id, employee.getEmployeeId());
            return ResponseEntity.ok(ApiResponse.ok("Deleted", null));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }
}
