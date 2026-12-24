package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.payroll.ApprovalStatusDTO;
import com.ofps.model.PayrollApproval;
import com.ofps.service.PayrollApprovalService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Payroll approval by Reporting Manager (owner rule 2026-11-30, restated 2026-12-08): the run holds one approval per Reporting
 * Manager with someone in it, and only that person approves or rejects it ({@link PayrollApprovalService}). Departments decide
 * nothing. A row is named by its key, the Reporting Manager's login e-mail, sent as "teamKey" (older screens send the same value as
 * "departmentName").
 */
@RestController
@CrossOrigin(origins = {
        "http://localhost:5173", "http://localhost:5174",
        "http://127.0.0.1:5173", "http://127.0.0.1:5174"
})
public class WizardApprovalController {

    @Autowired private PayrollApprovalService approvalService;
    @Autowired private com.ofps.security.AuthorizationService authorizationService;

    // ── POST /api/v1/payroll/runs/{runId}/submit-for-approval ─────────────────
    // HR submits the reviewed run for approval. Also works as a re-seed: if the run is already in MANAGER_REVIEW (e.g. because
    // confirm-calculations already called this internally), it fills any missing rows and returns all current approvals.
    @PostMapping("/api/v1/payroll/runs/{runId}/submit-for-approval")
    @PreAuthorize("hasAnyAuthority('ROLE_HR','ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<List<PayrollApproval>>> submitForApproval(
            @PathVariable UUID runId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            String role  = authorizationService.primaryRole(auth);
            List<PayrollApproval> approvals = approvalService.submitForApproval(runId, actor, role);
            String msg = approvals.isEmpty()
                    ? "Already in manager review — nothing new to add"
                    : "Submitted for manager review — " + approvals.size() + " Reporting Manager approval(s)";
            return ResponseEntity.ok(ApiResponse.ok(msg, approvals));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Submission failed: " + e.getMessage()));
        }
    }

    @GetMapping("/api/v1/payroll/runs/{runId}/approvals")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','MANAGER','ADMIN')")
    public ResponseEntity<ApiResponse<ApprovalStatusDTO>> getApprovalStatus(
            @PathVariable UUID runId,
            Authentication auth) {
        try {
            ApprovalStatusDTO status = approvalService.getApprovalStatus(runId);
            String me = authorizationService.resolvePrincipalEmail(auth);
            if (status.getApprovals() != null) {
                status.getApprovals().forEach(d -> {
                    d.setMine(PayrollApprovalService.decides(d.getDepartmentName(), me));
                    d.setSignedOffByMe(me != null && (d.getSignedOffBy().stream().anyMatch(me::equalsIgnoreCase)
                            || (d.isMine() && "APPROVED".equals(d.getStatus()))));
                });
            }
            // Admin and HR follow the whole run. A manager sees only the approval of their own reports (and, for a run decided per
            // department before that, the departments they signed): another Reporting Manager's row is not theirs to see.
            if (!authorizationService.hasAnyRole(auth, "ADMIN", "HR")) {
                String username = auth == null ? null : auth.getName();
                status = PayrollApprovalService.restrictedTo(status, d -> d.isMine()
                        || (!d.isTeam() && (d.isSignedOffByMe() || decidedBy(d.getApprovedBy(), username)
                                || decidedBy(d.getRejectedBy(), username))));
            }
            return ResponseEntity.ok(ApiResponse.ok(status));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load approvals: " + e.getMessage()));
        }
    }

    /** approvedBy of a department row lists the signers' usernames, comma separated. */
    private static boolean decidedBy(String names, String username) {
        return names != null && username != null
                && Arrays.stream(names.split(",")).map(String::trim).anyMatch(username::equalsIgnoreCase);
    }

    // ── GET /api/v1/payroll/approvals/waiting-on-me ───────────────────────────
    // The runs in MANAGER_REVIEW with an approval still PENDING on the caller: their Payroll Approvals badge.
    @GetMapping("/api/v1/payroll/approvals/waiting-on-me")
    @PreAuthorize("@authz.hasAnyRole(authentication,'MANAGER')")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> waitingOnMe(Authentication auth) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(approvalService.waitingOn(
                    authorizationService.resolvePrincipalEmail(auth))));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load approvals: " + e.getMessage()));
        }
    }

    @GetMapping("/api/v1/payroll/approvals/history")
    @PreAuthorize("@authz.hasAnyRole(authentication,'MANAGER','ADMIN','HR')")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> approvalHistory(
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(defaultValue = "100") int limit,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : null;
            boolean onlyMine = mine || !authorizationService.hasAnyRole(auth, "ADMIN", "HR");
            return ResponseEntity.ok(ApiResponse.ok(
                    approvalService.getDecisionHistory(onlyMine ? actor : null, limit)));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load approval history: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/approvals/approve ──────────────────
    // Body: { "teamKey": "manager@oryfolks.com", "remarks": "..." }. Only that Reporting Manager may.
    @PostMapping("/api/v1/payroll/runs/{runId}/approvals/approve")
    @PreAuthorize("hasAnyAuthority('ROLE_MANAGER')")
    public ResponseEntity<ApiResponse<ApprovalStatusDTO>> approve(
            @PathVariable UUID runId,
            @RequestBody Map<String, String> body,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            String key = keyOf(body);
            if (key == null) {
                return ResponseEntity.badRequest().body(ApiResponse.error("teamKey is required"));
            }
            String remarks = com.ofps.common.NoteText.limit(body.get("remarks"), "The note");
            if (remarks == null || remarks.isBlank()) remarks = com.ofps.common.NoteText.limit(body.get("reason"), "The note");
            ApprovalStatusDTO result = approvalService.approveByManager(
                    runId, key, actor, authorizationService.primaryRole(auth), remarks);
            return ResponseEntity.ok(ApiResponse.ok("Approved", result));
        } catch (org.springframework.security.access.AccessDeniedException e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Approval failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/approvals/reject ───────────────────
    // Body: { "teamKey": "manager@oryfolks.com", "rejectionReason": "..." }
    @PostMapping("/api/v1/payroll/runs/{runId}/approvals/reject")
    @PreAuthorize("hasAnyAuthority('ROLE_MANAGER')")
    public ResponseEntity<ApiResponse<ApprovalStatusDTO>> reject(
            @PathVariable UUID runId,
            @RequestBody Map<String, String> body,
            Authentication auth) {
        try {
            String actor  = auth != null ? auth.getName() : "system";
            String key    = keyOf(body);
            String reason = com.ofps.common.NoteText.limit(body.getOrDefault("rejectionReason", ""), "The rejection reason");
            if (key == null) {
                return ResponseEntity.badRequest().body(ApiResponse.error("teamKey is required"));
            }
            if (reason == null || reason.isBlank()) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("rejectionReason is required — a rejection must carry a reason"));
            }
            ApprovalStatusDTO result = approvalService.rejectByManager(
                    runId, key, actor, authorizationService.primaryRole(auth), reason);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Rejected — HR must fix it and reset it before the run can advance", result));
        } catch (org.springframework.security.access.AccessDeniedException e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Rejection failed: " + e.getMessage()));
        }
    }

    private static String keyOf(Map<String, String> body) {
        String key = body.get("teamKey");
        if (key == null || key.isBlank()) key = body.get("departmentName");
        return key == null || key.isBlank() ? null : key.trim();
    }
}
