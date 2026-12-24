package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollRecord;
import com.ofps.repository.PayrollAdjustmentRepository;
import com.ofps.service.PayrollComputationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pay adjustments (bonus / incentive / arrears) on a run in MANAGER_REVIEW.
 * Apply layers an adjustment onto an employee's computed record (the service enforces
 * the MANAGER_REVIEW gate + amount>0 and recomputes gross/TDS/net); list reads them back.
 *
 * <p>Nobody adds pay here that nobody else approves (2026-12-08, the user's rule: proposing and approving are never one person's).
 * A manager asks in Compensation. HR decides payments, so HR adds none. The Admin may ask from the run too, for the people the Admin
 * proposes for (HR staff, managers and the Admin's reports): it is an ordinary request for HR
 * ({@code CompensationRequestService.proposeInRun}) and joins this run once HR approves it. Managers review the lines and can remove
 * them.
 */
@RestController
@CrossOrigin(origins = {
        "http://localhost:5173", "http://localhost:5174",
        "http://127.0.0.1:5173", "http://127.0.0.1:5174"
})
@PreAuthorize("hasAnyAuthority('ROLE_MANAGER','ROLE_HR','ROLE_ADMIN')")
public class PayrollAdjustmentController {

    @Autowired private PayrollComputationService computationService;
    @Autowired private PayrollAdjustmentRepository adjustmentRepository;
    @Autowired private com.ofps.security.AuthorizationService authz;
    @Autowired private com.ofps.service.CompensationQueue compensationQueue;
    @Autowired private com.ofps.service.CompensationRequestService compensationRequests;

    /** What HR is told when it tries to add a payment to a run: HR decides payments, it does not add them. */
    static final String HR_DECIDES_PAYMENTS = "HR decides payments, so HR does not add them. A bonus, performance allowance or arrears is "
            + "asked for in Compensation by the person's manager, or by the Admin for HR staff and managers, and HR approves it there.";

    /** What a manager is told when they try to add a payment to a run: where to do it instead. */
    static final String MANAGERS_USE_COMPENSATION = "A manager adds a bonus, performance allowance or arrears in Compensation, not in the "
            + "payroll run. Open Compensation > Bonus & allowances, choose the person and the pay month; once it is approved it joins this run.";

    // ── POST /api/v1/payroll/runs/{runId}/adjustments ─────────────────────────
    // Body: { "employeeId": "...", "type": "BONUS|INCENTIVE|ARREARS", "payType": "SPOT_AWARD"?, "amount": 5000, "reason": "..." }
    // payType is the pay structure's own name for what is being paid; without it the kind's default type applies. It must be of the kind.
    @PostMapping("/api/v1/payroll/runs/{runId}/adjustments")
    public ResponseEntity<ApiResponse<PayrollRecord>> addAdjustment(
            @PathVariable UUID runId,
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";

            // Found 2026-10-23: a manager checking the calculations had a second way to add a bonus, beside Compensation, that skipped
            // the pay type's yearly limit, HR's approval and the request trail. 2026-12-08: HR's and the Admin's own way in here was
            // approved on the spot by the person adding it. Now only the Admin may ask here, and it waits for HR like any request.
            if (!authz.hasAnyRole(auth, "ADMIN")) {
                return ResponseEntity.status(403).body(ApiResponse.error(
                        authz.hasAnyRole(auth, "HR") ? HR_DECIDES_PAYMENTS : MANAGERS_USE_COMPENSATION));
            }

            String employeeId = body.get("employeeId") != null ? body.get("employeeId").toString().trim() : "";
            if (employeeId.isEmpty()) {
                return ResponseEntity.badRequest().body(ApiResponse.error("employeeId is required"));
            }

            // the same people the Admin proposes for in Compensation: HR staff, managers and the Admin's reports, never the Admin
            if (!authz.canProposePayFor(auth, employeeId)) {
                return ResponseEntity.status(403).body(ApiResponse.error(authz.isSelf(auth, employeeId)
                        ? "You cannot add a payment to your own pay. Ask another approver to do it."
                        : "The Admin asks for payments for HR staff, managers and the people who report to the Admin. "
                                + "Anyone else's is asked for by their reporting manager, in Compensation."));
            }

            String typeRaw = body.get("type") != null ? body.get("type").toString().trim().toUpperCase() : "";
            PayrollAdjustment.AdjustmentType type;
            try {
                type = PayrollAdjustment.AdjustmentType.valueOf(typeRaw);
            } catch (IllegalArgumentException e) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("type must be one of BONUS, INCENTIVE, ARREARS"));
            }

            Object amtRaw = body.get("amount");
            if (amtRaw == null || amtRaw.toString().isBlank()) {
                return ResponseEntity.badRequest().body(ApiResponse.error("amount is required"));
            }
            BigDecimal amount;
            try {
                amount = new BigDecimal(amtRaw.toString().trim());
            } catch (NumberFormatException e) {
                return ResponseEntity.badRequest().body(ApiResponse.error("amount must be a valid number"));
            }

            String reason = body.get("reason") != null ? com.ofps.common.NoteText.limit(body.get("reason").toString(), "The reason") : "";
            if (reason.isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("reason is required — a pay adjustment must carry a reason for the audit trail"));
            }

            // a request for HR, not a payment: HR approves or rejects it in its queue, and once approved it joins this run by itself
            String payType = body.get("payType") != null && !body.get("payType").toString().isBlank()
                    ? body.get("payType").toString().trim() : null;
            com.ofps.model.CompensationRequest r = compensationRequests.proposeInRun(actor, runId, employeeId, kindOf(type), payType,
                    amount, reason, java.time.LocalDate.now());
            return ResponseEntity.status(202).body(ApiResponse.ok(
                    ManagerCompensationController.adjustmentOutcome(r, null) + " It joins this payroll run once HR approves it.", null));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (com.ofps.exception.ResourceNotFoundException e) {
            // an unknown run is "not found", not a server failure
            return ResponseEntity.status(404).body(ApiResponse.error("That payroll run does not exist."));
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Invalid number: " + e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Could not send the payment to HR: " + e.getMessage()));
        }
    }

    private static com.ofps.model.CompensationRequest.Kind kindOf(PayrollAdjustment.AdjustmentType type) {
        return switch (type) {
            case BONUS -> com.ofps.model.CompensationRequest.Kind.BONUS;
            case INCENTIVE -> com.ofps.model.CompensationRequest.Kind.PERFORMANCE_ALLOWANCE;
            case ARREARS -> com.ofps.model.CompensationRequest.Kind.ARREARS;
        };
    }

    // ── GET /api/v1/payroll/runs/{runId}/adjustments[?employeeId=...] ──────────
    // Per-employee when employeeId is supplied, otherwise every adjustment in the run.
    @GetMapping("/api/v1/payroll/runs/{runId}/adjustments")
    public ResponseEntity<ApiResponse<List<PayrollAdjustment>>> listAdjustments(
            @PathVariable UUID runId,
            @RequestParam(required = false) String employeeId,
            Authentication auth) {
        try {
            // Found 2026-08-23: unlike addAdjustment/removeAdjustment in this same file
            // (both fixed 2026-08-21 with the same comment below), this GET never got the
            // matching canManageEmployee check — a MANAGER could pass any employeeId, or
            // omit it entirely, and read every adjustment (amount + reason) in the run.
            if (employeeId != null && !employeeId.isBlank()) {
                if (!maySeeLinesOf(auth, employeeId.trim())) {
                    return ResponseEntity.status(403)
                            .body(ApiResponse.error("You are not authorized to view adjustments for this employee."));
                }
                return ResponseEntity.ok(ApiResponse.ok(
                        markRemovable(adjustmentRepository.findByRunIdAndEmployeeId(runId, employeeId.trim()), auth)));
            }
            List<PayrollAdjustment> list = adjustmentRepository.findByRunId(runId);
            if (!authz.hasAnyRole(auth, "ADMIN", "HR")) {
                list = list.stream()
                        .filter(a -> maySeeLinesOf(auth, a.getEmployeeId()))
                        .collect(java.util.stream.Collectors.toList());
            }
            return ResponseEntity.ok(ApiResponse.ok(markRemovable(list, auth)));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to list adjustments: " + e.getMessage()));
        }
    }

    // ── DELETE /api/v1/payroll/runs/{runId}/adjustments/{adjustmentId} ─────────
    // Undo one adjustment during review. Adjustments could previously only be added,
    // so a mistyped bonus could only be escaped by reverting the entire run. The
    // employee's record is rebuilt from a clean base without the removed row.
    @DeleteMapping("/api/v1/payroll/runs/{runId}/adjustments/{adjustmentId}")
    public ResponseEntity<ApiResponse<PayrollRecord>> removeAdjustment(
            @PathVariable UUID runId,
            @PathVariable Long adjustmentId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";

            // Same ownership gap as addAdjustment above — a manager could delete ANY
            // adjustment by id regardless of which department/employee it belonged to.
            // The adjustment must be resolved first (before mutating anything) so the
            // ownership check has an employeeId to check against.
            PayrollAdjustment existing = adjustmentRepository.findById(adjustmentId).orElse(null);
            if (existing == null) {
                return ResponseEntity.status(404).body(ApiResponse.error("Adjustment not found"));
            }
            // A line that came from an approved request is the request's: removing it withdraws the request. The arrears an
            // approved raise produced are HR's to change, though - a manager removing that line would quietly underpay the raise.
            java.util.Optional<com.ofps.model.CompensationRequest> origin = compensationQueue.requestForLine(adjustmentId);
            boolean raiseArrears = isRaiseArrears(origin);
            if (raiseArrears && !authz.hasAnyRole(auth, "ADMIN", "HR")) {
                return ResponseEntity.status(403).body(ApiResponse.error(
                        "These arrears come from a raise HR approved. Ask HR to change them."));
            }
            // Any other line is the employee's Reporting Manager's to remove, and nobody's from their own pay (owner rule 2026-12-08).
            boolean allowed = raiseArrears ? !authz.isSelf(auth, existing.getEmployeeId())
                    : authz.canAdjustPayOf(auth, existing.getEmployeeId());
            if (!allowed) {
                return ResponseEntity.status(403).body(ApiResponse.error(authz.isSelf(auth, existing.getEmployeeId())
                        ? "You cannot change your own pay. Ask another approver to do it."
                        : "Only this employee's Reporting Manager can change their pay while it is being reviewed."));
            }

            PayrollRecord updated = computationService.removeAdjustment(runId, adjustmentId, actor);
            // HR approved this payment; someone else taking it out of the run is something HR should hear about, not discover
            if (origin.isPresent() && !authz.hasAnyRole(auth, "ADMIN", "HR")) {
                compensationRequests.announceWithdrawn(origin.get(), actor);
            }
            return ResponseEntity.ok(ApiResponse.ok(origin.isPresent()
                    ? "Adjustment removed, and request #" + origin.get().getId() + " withdrawn with it" : "Adjustment removed", updated));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to remove adjustment: " + e.getMessage()));
        }
    }

    /** A manager's reports, and their own lines when they are the one who may change them (no manager above them). */
    private boolean maySeeLinesOf(Authentication auth, String employeeId) {
        return authz.canManageEmployee(auth, employeeId) || authz.canAdjustPayOf(auth, employeeId);
    }

    /** True when the line is the arrears an approved raise produced: HR decided those with the raise, so only HR/Admin may remove them. */
    static boolean isRaiseArrears(java.util.Optional<com.ofps.model.CompensationRequest> origin) {
        return origin.isPresent() && com.ofps.model.CompensationRequest.SOURCE_INCREMENT.equals(origin.get().getSource());
    }

    /** Tells the caller which of these lines they may remove, by the same rule {@link #removeAdjustment} enforces. */
    private List<PayrollAdjustment> markRemovable(List<PayrollAdjustment> lines, Authentication auth) {
        boolean decides = authz.hasAnyRole(auth, "ADMIN", "HR");
        for (PayrollAdjustment line : lines) {
            line.setCanRemove(decides || !isRaiseArrears(compensationQueue.requestForLine(line.getId())));
        }
        return lines;
    }
}
