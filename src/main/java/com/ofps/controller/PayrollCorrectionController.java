package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.payroll.ApprovalStatusDTO;
import com.ofps.model.PayrollRecord;
import com.ofps.service.PayrollComputationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/**
 * HR/Admin correction engine for rejected-department employees (Phase 3b/3c).
 * Correct layers a LOP fix and/or a one-run CTC override onto a rejected department's
 * employee and recomputes the record (the service enforces MANAGER_REVIEW + that the
 * department is REJECTED, and re-folds existing adjustments). Mark-corrected clears the
 * rejection back to PENDING so the manager can re-approve — an explicit, separate step.
 */
@RestController
@CrossOrigin(origins = {
        "http://localhost:5173", "http://localhost:5174",
        "http://127.0.0.1:5173", "http://127.0.0.1:5174"
})
@PreAuthorize("hasAnyAuthority('ROLE_HR','ROLE_ADMIN')")
public class PayrollCorrectionController {

    @Autowired private PayrollComputationService computationService;
    @Autowired private com.ofps.security.AuthorizationService authorizationService;

    // ── POST /api/v1/payroll/runs/{runId}/correct ─────────────────────────────
    // Body: { "employeeId": "...", "correctedLopDays": 2, "ctcOverrideMonthly": 90000, "source": "..." }
    // correctedLopDays and ctcOverrideMonthly are both optional; the service requires
    // at least one and validates MANAGER_REVIEW + department-REJECTED.
    @PostMapping("/api/v1/payroll/runs/{runId}/correct")
    public ResponseEntity<ApiResponse<PayrollRecord>> correct(
            @PathVariable UUID runId,
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";

            String employeeId = body.get("employeeId") != null ? body.get("employeeId").toString().trim() : "";
            if (employeeId.isEmpty()) {
                return ResponseEntity.badRequest().body(ApiResponse.error("employeeId is required"));
            }

            // Double, not Integer — a correction may need to set exactly 0.5 (a half-day),
            // and must never be forced to round to a whole day.
            Double correctedLopDays = null;
            Object lopRaw = body.get("correctedLopDays");
            if (lopRaw != null && !lopRaw.toString().isBlank()) {
                try {
                    correctedLopDays = Double.valueOf(lopRaw.toString().trim());
                } catch (NumberFormatException e) {
                    return ResponseEntity.badRequest()
                            .body(ApiResponse.error("correctedLopDays must be a valid number"));
                }
            }

            BigDecimal ctcOverrideMonthly = null;
            Object ctcRaw = body.get("ctcOverrideMonthly");
            if (ctcRaw != null && !ctcRaw.toString().isBlank()) {
                try {
                    ctcOverrideMonthly = new BigDecimal(ctcRaw.toString().trim());
                } catch (NumberFormatException e) {
                    return ResponseEntity.badRequest()
                            .body(ApiResponse.error("ctcOverrideMonthly must be a valid number"));
                }
            }

            String source = body.get("source") != null && !body.get("source").toString().isBlank()
                    ? body.get("source").toString().trim() : "correction";

            PayrollRecord updated = computationService.correctAndRecompute(
                    runId, employeeId, correctedLopDays, ctcOverrideMonthly, source, actor);
            return ResponseEntity.ok(ApiResponse.ok("Correction applied for " + employeeId, updated));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Invalid number: " + e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to apply correction: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/mark-corrected ──────────────────────
    // Body: { "teamKey": "manager@oryfolks.com", "note": "..." } → clears that Reporting Manager's REJECTED approval to PENDING.
    @PostMapping("/api/v1/payroll/runs/{runId}/mark-corrected")
    public ResponseEntity<ApiResponse<ApprovalStatusDTO>> markCorrected(
            @PathVariable UUID runId,
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";

            // The approval's key: its Reporting Manager's login e-mail ("teamKey"; older screens send it as "departmentName").
            Object key = body.get("teamKey") != null ? body.get("teamKey") : body.get("departmentName");
            String departmentName = key != null ? key.toString().trim() : "";
            if (departmentName.isEmpty()) {
                return ResponseEntity.badRequest().body(ApiResponse.error("teamKey is required"));
            }

            // Optional note describing what was fixed. Recorded permanently, because this
            // reset erases the manager's rejection reason off the live approval row.
            String note = body.get("note") != null ? body.get("note").toString().trim() : null;

            ApprovalStatusDTO status = computationService.markDepartmentCorrected(
                    runId, departmentName, actor, authorizationService.primaryRole(auth), note);
            return ResponseEntity.ok(ApiResponse.ok("Back to PENDING for the Reporting Manager", status));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to mark corrected: " + e.getMessage()));
        }
    }
}
