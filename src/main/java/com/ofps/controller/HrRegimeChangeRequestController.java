package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.model.Employee;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.TaxRegimeChangeRequest;
import com.ofps.repository.EmployeeRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.ApprovalHistoryService;
import com.ofps.service.NotificationService;
import com.ofps.service.TaxRegimeChangeRequestService;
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

// HR-owned review queue for employee-filed tax regime change requests. Base path is
// /api/hr/** — SecurityConfig allow-lists that prefix to HR+ADMIN at the URL level;
// the class-level @PreAuthorize below matches (HR+ADMIN, same as the direct
// regime-override endpoint on TaxDeclarationController) rather than narrowing to HR
// only like the single-owner queues (Support Tickets, Investment Proofs, Employee
// Documents) — Admin already has direct override rights on the same data, so it
// would be inconsistent to block Admin from this queue specifically.
@RestController
@RequestMapping("/api/hr/regime-change-requests")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class HrRegimeChangeRequestController {

    @Autowired private TaxRegimeChangeRequestService service;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private ApprovalHistoryService approvalHistoryService;
    @Autowired private NotificationService notificationService;
    @Autowired private AuthorizationService authz;

    public static class ReviewRequest {
        public String note;
        public String reason;
    }

    private Map<String, Object> toSummary(TaxRegimeChangeRequest r) {
        Employee emp = employeeRepository.findByEmployeeId(r.getEmployeeId()).orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("employeeId", r.getEmployeeId());
        m.put("employeeName", emp != null ? emp.getName() : r.getEmployeeId());
        m.put("department", emp != null ? emp.getDepartment() : null);
        m.put("financialYear", r.getFinancialYear());
        m.put("currentRegime", r.getCurrentRegime());
        m.put("requestedRegime", r.getRequestedRegime());
        m.put("reason", r.getReason());
        m.put("status", r.getStatus());
        m.put("reviewedBy", r.getReviewedBy());
        m.put("reviewedAt", r.getReviewedAt());
        m.put("reviewNote", r.getReviewNote());
        m.put("createdAt", r.getCreatedAt());
        m.put("updatedAt", r.getUpdatedAt());
        return m;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> queue(
            @RequestParam(required = false) String status) {
        List<Map<String, Object>> reqs = service.listForHrQueue(status).stream().map(this::toSummary).toList();
        return ResponseEntity.ok(ApiResponse.ok(reqs));
    }

    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<?>> approve(@PathVariable Long id, @RequestBody(required = false) ReviewRequest req,
                                                   Principal principal, Authentication authentication) {
        String reviewer = principal != null ? principal.getName() : "hr";
        String note = req != null ? req.note : null;
        try {
            TaxRegimeChangeRequest r = service.approve(id, reviewer, note);
            recordAndNotify(r, Decision.APPROVED, r.getReviewNote(), reviewer, authentication);
            return ResponseEntity.ok(ApiResponse.ok(toSummary(r)));
        } catch (com.ofps.service.TaxRegimeChangeRequestService.NoteTooLongException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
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
        String reason = req != null ? req.reason : null;
        try {
            TaxRegimeChangeRequest r = service.reject(id, reviewer, reason);
            recordAndNotify(r, Decision.REJECTED, r.getReviewNote(), reviewer, authentication);
            return ResponseEntity.ok(ApiResponse.ok(toSummary(r)));
        } catch (com.ofps.service.TaxRegimeChangeRequestService.NoteTooLongException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    private void recordAndNotify(TaxRegimeChangeRequest r, Decision decision, String reasonOrNote,
                                  String reviewer, Authentication authentication) {
        Employee emp = employeeRepository.findByEmployeeId(r.getEmployeeId()).orElse(null);
        String label = "Regime change to " + regimeWord(r.getRequestedRegime()) + " Regime";
        String detail = regimeWord(r.getCurrentRegime()) + " Regime → " + regimeWord(r.getRequestedRegime()) + " Regime";
        approvalHistoryService.record(
                Domain.TAX_REGIME_CHANGE,
                String.valueOf(r.getId()), label,
                r.getEmployeeId(), emp != null ? emp.getName() : r.getEmployeeId(),
                decision, reasonOrNote, detail,
                reviewer, authz.primaryRole(authentication));

        boolean approved = decision == Decision.APPROVED;
        notificationService.notify(r.getEmployeeId(), Category.TAX_FILING_REMINDERS,
                approved ? "Tax regime change approved" : "Tax regime change rejected",
                approved
                        ? "Your request to switch to the " + regimeWord(r.getRequestedRegime())
                                + " Regime was approved. It applies from your next payroll run."
                        : "Your request to switch to the " + regimeWord(r.getRequestedRegime())
                                + " Regime was rejected: " + reasonOrNote,
                approved ? "success" : "warning", String.valueOf(r.getId()));
    }

    private String regimeWord(String regime) {
        return "OLD_REGIME".equals(regime) ? "Old" : "New";
    }
}
