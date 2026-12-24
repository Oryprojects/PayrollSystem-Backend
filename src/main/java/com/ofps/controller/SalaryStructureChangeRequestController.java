package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.SalaryComponent;
import com.ofps.model.SalaryStructureChangeRequest;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.service.SalaryStructureChangeRequestService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin-side of the salary structure change workflow: file a request to change
 * one of the five fixed-split salary components (BASIC/HRA/CONV/MEDICAL/SPECIAL
 * — CLAUDE.md §6.1), list your own requests, or cancel a still-pending one.
 * Mounted under /api/settings/**, so SecurityConfig's existing gate applies
 * unchanged: GET is readable by HR+ADMIN, every write is ADMIN-only at the URL
 * level — only an Admin can file this kind of request, matching who can edit
 * every other (non-fixed) salary component directly.
 *
 * <p>Reviewing (approve/reject) is a SEPARATE controller — see
 * {@link HrSalaryStructureChangeRequestController}, mounted under /api/hr/**
 * — deliberately: the decision now happens in the HR panel, not here, the same
 * split already used for tax regime changes (RegimeChangeRequestController vs
 * HrRegimeChangeRequestController). Both controllers share one
 * {@link SalaryStructureChangeRequestService}.
 */
@RestController
@RequestMapping("/api/settings/salary-structure-requests")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
public class SalaryStructureChangeRequestController {

    @Autowired private SalaryStructureChangeRequestService service;
    @Autowired private SalaryComponentRepository componentRepository;

    public static class CreateRequest {
        public String componentCode;
        public BigDecimal requestedPercentage;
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
        m.put("createdBy", r.getCreatedBy());
        m.put("createdAt", r.getCreatedAt());
        return m;
    }

    @PostMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<?>> create(@RequestBody(required = false) CreateRequest body, Principal principal) {
        try {
            SalaryStructureChangeRequest saved = service.request(
                    body != null ? body.componentCode : null,
                    body != null ? body.requestedPercentage : null,
                    com.ofps.common.NoteText.limit(body != null ? body.reason : null, "The reason"),
                    principal != null ? principal.getName() : "admin");
            return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(toSummary(saved)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.error(e.getMessage()));
        }
    }

    @GetMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list(@RequestParam(required = false) String status) {
        List<SalaryStructureChangeRequest> reqs = (status == null || status.isBlank())
                ? service.listAll()
                : service.listQueue(status);
        return ResponseEntity.ok(ApiResponse.ok(reqs.stream().map(this::toSummary).toList()));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<?>> cancel(@PathVariable Long id, Principal principal) {
        try {
            service.cancel(id, principal != null ? principal.getName() : "admin");
            return ResponseEntity.ok(ApiResponse.ok("Cancelled", null));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

}
