package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.model.Employee;
import com.ofps.model.InvestmentProofDocument;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.repository.EmployeeRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.ApprovalHistoryService;
import com.ofps.service.InvestmentProofService;
import com.ofps.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// HR-owned side of investment proof verification. Base path is /api/hr/** —
// SecurityConfig allow-lists that prefix to HR+ADMIN at the URL level (shared
// with other HR endpoints), but the class-level @PreAuthorize below narrows it
// to HR only: verifying tax proofs is a single-owner queue, not a shared one.
@RestController
@RequestMapping("/api/hr/investment-proofs")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
@PreAuthorize("@authz.hasAnyRole(authentication,'HR')")
public class HrInvestmentProofController {

    @Autowired private InvestmentProofService investmentProofService;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private ApprovalHistoryService approvalHistoryService;
    @Autowired private NotificationService notificationService;
    @Autowired private AuthorizationService authz;

    public static class ReviewRequest {
        public String note;
        public String reason;
    }

    private Map<String, Object> toSummary(InvestmentProofDocument d) {
        Employee emp = employeeRepository.findByEmployeeId(d.getEmployeeId()).orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("employeeId", d.getEmployeeId());
        m.put("employeeName", emp != null ? emp.getName() : d.getEmployeeId());
        m.put("financialYear", d.getFinancialYear());
        m.put("section", d.getSection());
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

    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> queue(
            @RequestParam(required = false) String status) {
        List<Map<String, Object>> docs = investmentProofService.listForHrQueue(status)
                .stream().map(this::toSummary).toList();
        return ResponseEntity.ok(ApiResponse.ok(docs));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long id) {
        try {
            InvestmentProofDocument doc = investmentProofService.getAny(id);
            byte[] bytes = investmentProofService.downloadAny(id);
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

    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<?>> approve(@PathVariable Long id, @RequestBody(required = false) ReviewRequest req,
                                                   Principal principal, Authentication authentication) {
        String reviewer = principal != null ? principal.getName() : "hr";
        String note = com.ofps.common.NoteText.limit(req != null ? req.note : null, "The note");
        try {
            InvestmentProofDocument doc = investmentProofService.approve(id, reviewer, note);
            recordAndNotify(doc, Decision.APPROVED, note, reviewer, authentication);
            return ResponseEntity.ok(ApiResponse.ok(toSummary(doc)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    @PostMapping("/{id}/reject")
    public ResponseEntity<ApiResponse<?>> reject(@PathVariable Long id, @RequestBody(required = false) ReviewRequest req,
                                                  Principal principal, Authentication authentication) {
        String reviewer = principal != null ? principal.getName() : "hr";
        String reason = com.ofps.common.NoteText.limit(req != null ? req.reason : null, "The rejection reason");
        try {
            InvestmentProofDocument doc = investmentProofService.reject(id, reviewer, reason);
            recordAndNotify(doc, Decision.REJECTED, reason, reviewer, authentication);
            return ResponseEntity.ok(ApiResponse.ok(toSummary(doc)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    private void recordAndNotify(InvestmentProofDocument doc, Decision decision, String reasonOrNote,
                                  String reviewer, Authentication authentication) {
        Employee emp = employeeRepository.findByEmployeeId(doc.getEmployeeId()).orElse(null);
        String label = doc.getSection() + " — FY " + doc.getFinancialYear();
        approvalHistoryService.record(
                Domain.INVESTMENT_PROOF,
                String.valueOf(doc.getId()), label,
                doc.getEmployeeId(), emp != null ? emp.getName() : doc.getEmployeeId(),
                decision, reasonOrNote, doc.getOriginalFilename(),
                reviewer, authz.primaryRole(authentication));

        boolean approved = decision == Decision.APPROVED;
        notificationService.notify(doc.getEmployeeId(), Category.TAX_FILING_REMINDERS,
                approved ? "Investment proof approved" : "Investment proof rejected",
                approved
                        ? "Your " + label + " proof (\"" + doc.getOriginalFilename() + "\") was approved."
                        : "Your " + label + " proof (\"" + doc.getOriginalFilename() + "\") was rejected: " + reasonOrNote,
                approved ? "success" : "warning", String.valueOf(doc.getId()));
    }
}
