package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.model.SalaryComponent;
import com.ofps.model.SalaryStructureChangeRequest;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.ApprovalHistoryService;
import com.ofps.service.SalaryStructureChangeRequestService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HR-owned review queue for Admin-filed salary structure change requests (the
 * five fixed-split components — CLAUDE.md §6.1). Base path is /api/hr/**, so
 * SecurityConfig allow-lists that prefix to HR+ADMIN at the URL level; the
 * class-level @PreAuthorize below matches (HR+ADMIN, same as the tax regime
 * change queue on HrRegimeChangeRequestController) rather than narrowing to HR
 * only like the single-owner queues (Support Tickets, Investment Proofs,
 * Employee Documents) — Admin already has direct override rights on every
 * OTHER salary component, so it would be inconsistent to block Admin from
 * this queue specifically. In practice this is HR's queue: only Admin can
 * FILE a request (SalaryStructureChangeRequestController, /api/settings/**),
 * and Admin's own frontend routes never link into /hr/**, so the actual
 * decision is made here, by HR.
 */
@RestController
@RequestMapping("/api/hr/salary-structure-requests")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class HrSalaryStructureChangeRequestController {

    @Autowired private SalaryStructureChangeRequestService service;
    @Autowired private SalaryComponentRepository componentRepository;
    @Autowired private ApprovalHistoryService approvalHistoryService;
    @Autowired private AuthorizationService authz;

    public static class ReviewRequest {
        public String note;
        public String reason;
    }

    private Map<String, Object> toSummary(SalaryStructureChangeRequest r) {
        SalaryComponent component = componentRepository.findByCode(r.getComponentCode()).orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("componentCode", r.getComponentCode());
        m.put("componentName", component != null ? component.getName() : r.getComponentCode());
        m.put("currentPercentage", r.getCurrentPercentage());
        m.put("requestedPercentage", r.getRequestedPercentage());
        m.put("reason", r.getReason());
        m.put("effectiveFrom", r.getEffectiveFrom());
        m.put("status", r.getStatus());
        m.put("reviewedBy", r.getReviewedBy());
        m.put("reviewedAt", r.getReviewedAt());
        m.put("reviewNote", r.getReviewNote());
        m.put("requestedBy", r.getCreatedBy());
        m.put("createdAt", r.getCreatedAt());
        return m;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> queue(@RequestParam(required = false) String status) {
        List<SalaryStructureChangeRequest> reqs = (status == null || status.isBlank())
                ? service.listQueue("PENDING")
                : service.listQueue(status);
        return ResponseEntity.ok(ApiResponse.ok(reqs.stream().map(this::toSummary).toList()));
    }

    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<?>> approve(@PathVariable Long id, @RequestBody(required = false) ReviewRequest req,
                                                   Principal principal, Authentication authentication) {
        String reviewer = principal != null ? principal.getName() : "hr";
        String note = com.ofps.common.NoteText.limit(req != null ? req.note : null, "The note");
        try {
            SalaryStructureChangeRequest r = service.approve(id, reviewer, note);
            recordHistory(r, Decision.APPROVED, note, reviewer, authentication);
            return ResponseEntity.ok(ApiResponse.ok(toSummary(r)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    @PostMapping("/{id}/reject")
    public ResponseEntity<ApiResponse<?>> reject(@PathVariable Long id, @RequestBody(required = false) ReviewRequest req,
                                                  Principal principal, Authentication authentication) {
        String reviewer = principal != null ? principal.getName() : "hr";
        String reason = com.ofps.common.NoteText.limit(req != null ? req.reason : null, "The rejection reason");
        try {
            SalaryStructureChangeRequest r = service.reject(id, reviewer, reason);
            recordHistory(r, Decision.REJECTED, reason, reviewer, authentication);
            return ResponseEntity.ok(ApiResponse.ok(toSummary(r)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    private void recordHistory(SalaryStructureChangeRequest r, Decision decision, String reasonOrNote,
                                String reviewer, Authentication authentication) {
        SalaryComponent component = componentRepository.findByCode(r.getComponentCode()).orElse(null);
        String componentName = component != null ? component.getName() : r.getComponentCode();
        String label = componentName + " → " + r.getRequestedPercentage() + "%";
        String detail = r.getCurrentPercentage() + "% → " + r.getRequestedPercentage() + "%";
        approvalHistoryService.record(
                Domain.SALARY_STRUCTURE_CHANGE,
                String.valueOf(r.getId()), label,
                decision, reasonOrNote, detail,
                reviewer, authz.primaryRole(authentication));
    }
}
