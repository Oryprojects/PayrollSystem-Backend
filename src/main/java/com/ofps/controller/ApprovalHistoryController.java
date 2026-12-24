package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.ApprovalHistory;
import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.ApprovalHistoryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * Read access to the approval decision ledger.
 *
 * <p>The role-specific panels keep their own feeds (admin approvals, manager payroll
 * sign-offs, HR attendance reviews) so each shows its own remit. This controller adds the
 * two views those cannot give: the full trail for a single request, and an employee's
 * view of decisions made about their own requests.
 */
@RestController
@RequestMapping("/api/v1/approvals/history")
@CrossOrigin(origins = {
        "http://localhost:5173", "http://localhost:5174",
        "http://127.0.0.1:5173", "http://127.0.0.1:5174"
})
public class ApprovalHistoryController {

    @Autowired private ApprovalHistoryService approvalHistoryService;
    @Autowired private UserRepository userRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private com.ofps.security.AuthorizationService authz;

    /**
     * GET /api/v1/approvals/history?domains=PROFILE_UPDATE,PAYROLL_DEPARTMENT&mine=true&limit=100
     *
     * <p>Cross-domain feed for the people who decide. Omit {@code domains} for everything.
     */
    @GetMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN','HR','MANAGER')")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> feed(
            @RequestParam(required = false) List<String> domains,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(defaultValue = "100") int limit,
            Authentication auth) {
        try {
            Collection<ApprovalHistory.Domain> wanted = parseDomains(domains);
            // Found 2026-08-23: this feed had no ownership filter at all, so any MANAGER
            // could pull company-wide PROFILE_UPDATE/INVESTMENT_PROOF/EMPLOYEE_DOCUMENT
            // decisions for every employee, not just their own reports. Those domains are
            // ADMIN/HR's decision-making remit per the class comment above; a MANAGER's
            // only legitimate view here is PAYROLL_DEPARTMENT sign-offs, and only the ones
            // they made themselves: a manager answers for their own reports, so another
            // manager's decisions (on other departments, or on a shared one) are not theirs.
            boolean decides = authz.hasAnyRole(auth, "ADMIN", "HR");
            if (!decides) {
                wanted = wanted.stream()
                        .filter(d -> d == ApprovalHistory.Domain.PAYROLL_DEPARTMENT)
                        .collect(java.util.stream.Collectors.toList());
            }
            String actor = ((mine || !decides) && auth != null) ? auth.getName() : null;
            return ResponseEntity.ok(ApiResponse.ok(
                    approvalHistoryService.feed(wanted, actor, limit)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load approval history: " + e.getMessage()));
        }
    }

    /**
     * GET /api/v1/approvals/history/{domain}/{entityId}
     *
     * <p>Every decision one request has ever received, newest first — including the ones
     * its live row no longer reflects (a rejection that was later reset, an approval that
     * superseded it). This is the view that only exists because the ledger is append-only.
     */
    @GetMapping("/{domain}/{entityId}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN','HR','MANAGER')")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> trail(
            @PathVariable String domain,
            @PathVariable String entityId,
            Authentication auth) {
        try {
            ApprovalHistory.Domain parsed = parseDomain(domain);
            // Same restriction as feed() above — a MANAGER may only read the trail for a
            // PAYROLL_DEPARTMENT sign-off, not another employee's profile/document/
            // investment-proof decision history.
            if (parsed != ApprovalHistory.Domain.PAYROLL_DEPARTMENT && !authz.hasAnyRole(auth, "ADMIN", "HR")) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Managers may only view the PAYROLL_DEPARTMENT approval trail");
            }
            List<Map<String, Object>> trail = approvalHistoryService.trailFor(parsed, entityId);
            if (!authz.hasAnyRole(auth, "ADMIN", "HR")) {
                // a payroll run's trail holds every manager's sign-offs; a manager reads their own
                String me = auth != null ? auth.getName() : null;
                trail = trail.stream()
                        .filter(row -> me != null && me.equalsIgnoreCase(String.valueOf(row.get("decidedBy"))))
                        .collect(java.util.stream.Collectors.toList());
            }
            return ResponseEntity.ok(ApiResponse.ok(trail));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load approval trail: " + e.getMessage()));
        }
    }

    // NOTE: the employee's own view lives at GET /api/employee/approvals/history, in
    // EmployeeApprovalHistoryController — NOT here. SecurityConfig gates /api/v1/** to
    // HR/MANAGER/ADMIN at the URL level, so an endpoint for employees placed under this
    // path would 403 before its @PreAuthorize was ever consulted. Self-service belongs
    // under /api/employee/**, which is gated to .authenticated().

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static Collection<ApprovalHistory.Domain> parseDomains(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of(ApprovalHistory.Domain.values());
        List<ApprovalHistory.Domain> out = new ArrayList<>();
        for (String s : raw) {
            // Tolerate ?domains=PROFILE_UPDATE,PAYROLL_DEPARTMENT as well as repeated params.
            for (String part : s.split(",")) {
                if (!part.isBlank()) out.add(parseDomain(part));
            }
        }
        return out.isEmpty() ? List.of(ApprovalHistory.Domain.values()) : out;
    }

    private static ApprovalHistory.Domain parseDomain(String raw) {
        try {
            return ApprovalHistory.Domain.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown approval domain '" + raw + "'. Valid: "
                    + Arrays.toString(ApprovalHistory.Domain.values()));
        }
    }
}
