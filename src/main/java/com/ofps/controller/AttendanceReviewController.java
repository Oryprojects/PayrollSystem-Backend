package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.payroll.AttendanceReviewSummaryDTO;
import com.ofps.dto.payroll.AttendanceUpdateDTO;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.service.AttendanceReviewService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@CrossOrigin(origins = {
        "http://localhost:5173", "http://localhost:5174",
        "http://127.0.0.1:5173", "http://127.0.0.1:5174"
})
@PreAuthorize("hasAnyAuthority('ROLE_HR','ROLE_ADMIN')")
public class AttendanceReviewController {

    @Autowired private AttendanceReviewService reviewService;
    @Autowired private com.ofps.security.AuthorizationService authorizationService;

    // ── GET /api/v1/payroll/runs/{runId}/attendance/summary ───────────────────
    @GetMapping("/api/v1/payroll/runs/{runId}/attendance/summary")
    public ResponseEntity<ApiResponse<AttendanceReviewSummaryDTO>> getSummary(
            @PathVariable UUID runId) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(reviewService.getReviewSummary(runId)));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load summary: " + e.getMessage()));
        }
    }

    // ── PATCH /api/v1/payroll/runs/{runId}/attendance/{recordId} ─────────────
    @PatchMapping("/api/v1/payroll/runs/{runId}/attendance/{recordId}")
    public ResponseEntity<ApiResponse<PayrollAttendanceRecord>> updateRecord(
            @PathVariable UUID runId,
            @PathVariable Long recordId,
            @jakarta.validation.Valid @RequestBody AttendanceUpdateDTO dto,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            PayrollAttendanceRecord updated = reviewService.updateAttendanceRecord(runId, recordId, dto, actor);
            return ResponseEntity.ok(ApiResponse.ok("Record updated", updated));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Update failed: " + e.getMessage()));
        }
    }

    // ── DELETE /api/v1/payroll/runs/{runId}/attendance/{recordId} ────────────
    @DeleteMapping("/api/v1/payroll/runs/{runId}/attendance/{recordId}")
    public ResponseEntity<ApiResponse<Void>> deleteRecord(
            @PathVariable UUID runId,
            @PathVariable Long recordId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            reviewService.deleteAttendanceRecord(runId, recordId, actor);
            return ResponseEntity.ok(ApiResponse.ok("Record soft-deleted", null));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Delete failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/attendance/bulk-update-lop ─────────
    @PostMapping("/api/v1/payroll/runs/{runId}/attendance/bulk-update-lop")
    public ResponseEntity<ApiResponse<Map<String, Object>>> bulkUpdateLop(
            @PathVariable UUID runId,
            @RequestBody Map<String, Object> body,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";

            // Parse defensively — a missing key, a string "3", or a non-list recordIds
            // must be a 400 with a usable message, not a ClassCastException → 500.
            Object idsRaw = body.get("recordIds");
            if (!(idsRaw instanceof List<?> idsList) || idsList.isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("recordIds must be a non-empty list of record ids"));
            }
            List<Long> recordIds;
            try {
                recordIds = idsList.stream()
                        .map(o -> Long.parseLong(String.valueOf(o).trim()))
                        .toList();
            } catch (NumberFormatException e) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("recordIds must contain only numeric record ids"));
            }
            Object lopRaw = body.get("lopDays");
            // Double, not int — a half-day LOP (0.5) must be settable in bulk too.
            double lopDays;
            try {
                lopDays = (lopRaw instanceof Number n)
                        ? n.doubleValue()
                        : Double.parseDouble(String.valueOf(lopRaw).trim());
            } catch (NumberFormatException e) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("lopDays must be a valid number"));
            }

            int updated = reviewService.bulkUpdateLopDays(runId, recordIds, lopDays, actor);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Bulk LOP update complete",
                    Map.of("updatedCount", updated)));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Bulk update failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/review/submit ───────────────────────
    // HR/Admin submit synced attendance for review: DRAFT → ATTENDANCE_REVIEW.
    @PostMapping("/api/v1/payroll/runs/{runId}/review/submit")
    public ResponseEntity<ApiResponse<PayrollRun>> submitForReview(
            @PathVariable UUID runId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            String role  = authorizationService.primaryRole(auth);
            PayrollRun updated = reviewService.submitForReview(runId, actor, role);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Attendance submitted for review — status: ATTENDANCE_REVIEW", updated));
        } catch (org.springframework.security.access.AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(e.getMessage()));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Submit failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/review/approve ──────────────────────
    // Approve the reviewed attendance + lock: ATTENDANCE_REVIEW → ATTENDANCE_LOCKED.
    @PostMapping("/api/v1/payroll/runs/{runId}/review/approve")
    public ResponseEntity<ApiResponse<PayrollRun>> approveAndLock(
            @PathVariable UUID runId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            String role  = authorizationService.primaryRole(auth);
            // Optional note. Not required (approving is the expected outcome) but recorded
            // permanently in approval_history when HR supplies one.
            String remarks = com.ofps.common.NoteText.limit(body != null ? body.get("remarks") : null, "The note");
            if (remarks == null || remarks.isBlank()) {
                remarks = com.ofps.common.NoteText.limit(body != null ? body.get("reason") : null, "The note");
            }
            PayrollRun updated = reviewService.approveAndLock(runId, actor, role, remarks);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Attendance approved and locked — status: ATTENDANCE_LOCKED", updated));
        } catch (org.springframework.security.access.AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(e.getMessage()));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Approve failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/review/reject ───────────────────────
    // Reject the review back to editing: ATTENDANCE_REVIEW → DRAFT. Body: { "reason": "..." }
    @PostMapping("/api/v1/payroll/runs/{runId}/review/reject")
    public ResponseEntity<ApiResponse<PayrollRun>> rejectReview(
            @PathVariable UUID runId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication auth) {
        try {
            String actor  = auth != null ? auth.getName() : "system";
            String role   = authorizationService.primaryRole(auth);
            String reason = com.ofps.common.NoteText.limit(body != null ? body.get("reason") : null, "The rejection reason");
            PayrollRun updated = reviewService.rejectReview(runId, reason, actor, role);
            return ResponseEntity.ok(ApiResponse.ok("Review rejected — run returned to DRAFT", updated));
        } catch (org.springframework.security.access.AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(e.getMessage()));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Reject failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/review/history ────────────────────────────────────
    // HR's own decision trail: every attendance review that was approved (locked) or
    // rejected (sent back to DRAFT), newest first. The HR panel previously showed only
    // a pending queue, so once HR acted the decision vanished from their view entirely.
    @GetMapping("/api/v1/payroll/review/history")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> reviewHistory(
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "false") boolean mine,
            Authentication auth) {
        try {
            String actor = (mine && auth != null) ? auth.getName() : null;
            return ResponseEntity.ok(ApiResponse.ok(
                    reviewService.getReviewDecisionHistory(actor, limit)));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load review history: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/awaiting-review ──────────────────────────────
    // Review queue: all runs currently in ATTENDANCE_REVIEW.
    @GetMapping("/api/v1/payroll/runs/awaiting-review")
    public ResponseEntity<ApiResponse<List<PayrollRun>>> awaitingReview() {
        try {
            return ResponseEntity.ok(ApiResponse.ok(reviewService.findRunsAwaitingReview()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load review queue: " + e.getMessage()));
        }
    }
}
