package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.payroll.InitiateSummaryDTO;
import com.ofps.exception.ResourceNotFoundException;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.PayrollInitiateService;
import com.ofps.service.PayrollRunService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payroll/runs")
@CrossOrigin(origins = {
        "http://localhost:5173",
        "http://localhost:5174",
        "http://127.0.0.1:5173",
        "http://127.0.0.1:5174"
})
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class PayrollRunController {

    @Autowired private PayrollRunService payrollRunService;
    @Autowired private PayrollInitiateService payrollInitiateService;
    @Autowired private PayrollAuditLogRepository auditLogRepository;
    @Autowired private AuthorizationService authorizationService;
    @Autowired private com.ofps.repository.PayrollRunRepository payrollRunRepository;
    @Autowired private com.ofps.service.PayrollFinalizeService payrollFinalizeService;
    @Autowired private com.ofps.service.EmailService emailService;
    @Autowired private com.ofps.repository.PayrollApprovalRepository payrollApprovalRepository;
    @Autowired private com.ofps.service.PayrollComputationService payrollComputationService;
    @Autowired private com.ofps.service.PayrollRunResetService payrollRunResetService;

    // ── GET /api/v1/payroll/runs/initiate-summary ─────────────────────────────
    // Literal path — Spring MVC resolves before /{runId}
    @GetMapping("/initiate-summary")
    public ResponseEntity<ApiResponse<InitiateSummaryDTO>> getInitiateSummary(
            @RequestParam(value = "periodLabel", required = false) String periodLabel) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(payrollInitiateService.getInitiateSummary(periodLabel)));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load summary: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/initiate ────────────────────────────────────
    // Body: { "periodLabel": "JAN 2025", "runOldPayroll": false }
    // runOldPayroll is the "Run Old Payroll" override switch — it lets ADMIN (only)
    // create a fresh run for a period whose pay date has already passed, which is
    // otherwise refused outright (CLAUDE.md §7: closed periods take arrears, not a
    // backdated run). HR can flip the switch in the UI but the actual bypass is
    // enforced here as ADMIN-only, independent of the frontend.
    @PostMapping("/initiate")
    public ResponseEntity<ApiResponse<PayrollRun>> initiateRun(
            @RequestBody Map<String, Object> body,
            Authentication authentication) {
        try {
            String periodLabel = body.get("periodLabel") != null ? body.get("periodLabel").toString() : null;
            if (periodLabel == null || periodLabel.isBlank()) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("periodLabel is required (e.g. JAN 2025)"));
            }
            boolean isAdmin = authorizationService.hasAnyRole(authentication, "ADMIN");
            boolean runOldPayroll = Boolean.TRUE.equals(body.get("runOldPayroll")) || isAdmin;
            if (runOldPayroll && !isAdmin) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(ApiResponse.error("Only an Admin can run old (closed-period) payroll."));
            }
            String actor = authentication != null ? authentication.getName() : "system";
            PayrollRun run = payrollInitiateService.initiateRun(
                    actor, periodLabel, LocalDate.now(), runOldPayroll);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(ApiResponse.ok("Payroll cycle initiated for " + periodLabel, run));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Initiation failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs ─────────────────────────────────────────────
    // Body: { periodLabel, cycleStart, cycleEnd, payDate, createdBy }
    @PostMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<PayrollRun>> createRun(
            @RequestBody Map<String, String> body) {
        try {
            String periodLabel = body.get("periodLabel");
            LocalDate cycleStart = LocalDate.parse(body.get("cycleStart"));
            LocalDate cycleEnd   = LocalDate.parse(body.get("cycleEnd"));
            LocalDate payDate    = LocalDate.parse(body.get("payDate"));
            UUID createdBy = body.containsKey("createdBy")
                    ? UUID.fromString(body.get("createdBy")) : null;

            PayrollRun run = payrollRunService.createRun(
                    periodLabel, cycleStart, cycleEnd, payDate, createdBy);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(ApiResponse.ok("PayrollRun created", run));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("Invalid request: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs?status=MANAGER_REVIEW ────────────────────────
    // List runs, optionally filtered by status. MANAGER needs this to find runs
    // awaiting department approval; the register/approvals endpoints gate what
    // they can see beyond run metadata.
    @GetMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<java.util.List<PayrollRun>>> listRuns(
            @RequestParam(required = false) String status,
            org.springframework.security.core.Authentication auth) {
        try {
            java.util.List<PayrollRun> runs;
            if (status != null && !status.isBlank()) {
                runs = payrollRunRepository.findByStatus(PayrollRunStatus.valueOf(status));
            } else {
                runs = payrollRunRepository.findAllOrderByYearDesc();
            }
            // QA bug RUN-016: a manager-rejected department leaves the run frozen at
            // MANAGER_REVIEW (see PayrollApprovalService.rejectByManager) rather than
            // bouncing its status, so the run list alone can't tell "still pending" apart
            // from "a manager flagged it." Enrich with the rejection signal so the UI can
            // show "Rejected — needs fixes" + reason instead of a misleadingly-pending label.
            // A run that an earlier unpaid month holds back (pay months go in order) is marked, so the list can say so.
            java.util.List<PayrollRun> every = payrollRunRepository.findAll();
            // A manager hears only of a rejection of their own reports' pay: another Reporting Manager's reason is not theirs.
            boolean everything = authorizationService.hasAnyRole(auth, "HR", "ADMIN");
            String me = everything || runs.stream().noneMatch(r -> r.getStatus() == PayrollRunStatus.MANAGER_REVIEW)
                    ? null : authorizationService.resolvePrincipalEmail(auth);
            for (PayrollRun run : runs) {
                if (run.getStatus() != PayrollRunStatus.PAID) {
                    java.time.YearMonth month = com.ofps.service.PayrollMonthOrder.monthOf(run);
                    com.ofps.service.PayrollMonthOrder.firstOwedBefore(month, every)
                            .ifPresent(owed -> run.setHeldBy(com.ofps.service.PayrollMonthOrder.label(owed)));
                }
                if (run.getStatus() == PayrollRunStatus.MANAGER_REVIEW) {
                    payrollApprovalRepository.findByRunId(run.getId()).stream()
                        .filter(a -> a.getStatus() == com.ofps.model.PayrollApproval.ApprovalStatus.REJECTED)
                        .filter(a -> everything || com.ofps.service.PayrollApprovalService.decides(a.getDepartmentName(), me))
                        .findFirst()
                        .ifPresent(a -> {
                            run.setHasRejectedDepartment(true);
                            run.setRejectionReason(a.getRejectionReason());
                        });
                }
            }
            if (!authorizationService.hasAnyRole(auth, "HR", "ADMIN")) {
                runs = runs.stream().map(PayrollRunController::withoutCompanyTotals).toList();
            }
            return ResponseEntity.ok(ApiResponse.ok(runs));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("Invalid status: " + status));
        }
    }

    /**
     * A manager picks pay months from this list; what the whole company is paid is not theirs to see (API-BUG-07). Their
     * own reports' figures come from the register and the department summary. A copy, so the stored run is never touched.
     */
    private static PayrollRun withoutCompanyTotals(PayrollRun run) {
        PayrollRun copy = new PayrollRun();
        org.springframework.beans.BeanUtils.copyProperties(run, copy);
        copy.setTotalEmployees(null);
        copy.setTotalGrossPay(null);
        copy.setTotalDeductions(null);
        copy.setTotalNetPay(null);
        return copy;
    }

    // ── GET /api/v1/payroll/runs/active ───────────────────────────────────────
    // Literal path — Spring prefers this over /{runId} for "active"
    @GetMapping("/active")
    public ResponseEntity<ApiResponse<PayrollRun>> getActiveRun() {
        return payrollRunService.findMostRecentActiveRun()
                .map(run -> ResponseEntity.ok(ApiResponse.ok(run)))
                .orElse(ResponseEntity.ok(ApiResponse.ok("No active payroll run", null)));
    }

    // ── GET /api/v1/payroll/runs/last-locked ──────────────────────────────────
    // The most recent run whose attendance actually got locked in (ATTENDANCE_LOCKED
    // or later, including PAID) — i.e. the period genuinely used for payroll, as
    // opposed to /active which is the newest in-flight (possibly still-empty) run.
    @GetMapping("/last-locked")
    public ResponseEntity<ApiResponse<PayrollRun>> getLastLockedRun() {
        return payrollRunService.findLastAttendanceLockedRun()
                .map(run -> ResponseEntity.ok(ApiResponse.ok(run)))
                .orElse(ResponseEntity.ok(ApiResponse.ok("No attendance-locked payroll run yet", null)));
    }

    // ── GET /api/v1/payroll/runs/{runId} ──────────────────────────────────────
    @GetMapping("/{runId}")
    public ResponseEntity<ApiResponse<PayrollRun>> getRun(@PathVariable UUID runId) {
        try {
            PayrollRun run = payrollRunService.getActiveRun(runId);
            return ResponseEntity.ok(ApiResponse.ok(run));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ApiResponse.error(e.getMessage()));
        }
    }

    // ── PATCH /api/v1/payroll/runs/{runId}/status ─────────────────────────────
    // Body: { "targetStatus": "ATTENDANCE_LOCKED", "actorId": "uuid-string", "reason": "..." }
    // The service validates BOTH the transition map (400/409) and the caller's
    // role (403). SYSTEM-only transitions are never reachable here because the
    // resolved role is always a real user role (ADMIN / HR).
    // Not open to MANAGER: this moves the whole run, other managers' people included.
    // A manager approves or rejects through .../approvals/approve|reject, which is
    // limited to their own reports (the service still moves the run on their behalf).
    @PatchMapping("/{runId}/status")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<ApiResponse<PayrollRun>> transitionStatus(
            @PathVariable UUID runId,
            @RequestBody Map<String, String> body,
            Authentication authentication) {
        PayrollRunStatus target;
        try {
            target = PayrollRunStatus.valueOf(body.get("targetStatus"));
        } catch (IllegalArgumentException | NullPointerException e) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("Invalid targetStatus: " + body.get("targetStatus")));
        }
        try {
            UUID actorId = body.containsKey("actorId") && body.get("actorId") != null
                    ? UUID.fromString(body.get("actorId")) : null;
            String reason = body.get("reason");
            String actorRole = authorizationService.primaryRole(authentication);
            PayrollRun run = payrollRunService.transitionStatus(runId, target, actorId, actorRole, reason);
            return ResponseEntity.ok(ApiResponse.ok("Status updated to " + target, run));
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error(e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/mark-paid ───────────────────────────
    // Finalize the run: PAYMENT_INITIATED → PAID and run the PAID-side cascade, atomically.
    // The FSM transition (guard + role check + audit) stays owned by PayrollRunService;
    // PayrollFinalizeService only orchestrates transition + the PAID-side cascade.
    @PostMapping("/{runId}/mark-paid")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<PayrollRun>> markPaid(
            @PathVariable UUID runId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication authentication) {
        try {
            String actor = authentication != null ? authentication.getName() : "system";
            String role = authorizationService.primaryRole(authentication);
            LocalDate paymentDate = null;
            String paymentReference = null;
            if (body != null) {
                String date = body.get("paymentDate");
                if (date != null && !date.isBlank()) {
                    try {
                        paymentDate = LocalDate.parse(date.trim());
                    } catch (java.time.format.DateTimeParseException e) {
                        return ResponseEntity.badRequest().body(ApiResponse.error("The payment date must be a date like 2026-08-31."));
                    }
                }
                paymentReference = body.get("paymentReference");
            }
            PayrollRun run = payrollFinalizeService.markPaid(runId, actor, role, paymentDate, paymentReference);
            return ResponseEntity.ok(ApiResponse.ok("Run finalized — marked PAID", run));
        } catch (ResponseStatusException e) {
            // e.g. a month held back by an earlier unpaid one, or a bad payment date: say why, with the right status
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to mark run as paid: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/recompute-lop-divisor ──────────────
    // ONE-TIME, AUDITED correction for the 2026-09-02 LOP-divisor rule change
    // (CLAUDE.md §6.2). Deliberately bypasses the PAID-immutability guard —
    // see PayrollComputationService#recomputeInPlacePreservingAttendance's
    // javadoc for why this specific bypass is safe (attendance untouched, no
    // notification/email, fully audit-logged). ADMIN only. Not a general
    // recompute API — do not call this outside that migration.
    @PostMapping("/{runId}/recompute-lop-divisor")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<?>> recomputeLopDivisor(
            @PathVariable UUID runId,
            Authentication authentication) {
        try {
            String actor = authentication != null ? authentication.getName() : "system";
            var result = payrollComputationService.recomputeInPlacePreservingAttendance(runId, actor);
            return ResponseEntity.ok(ApiResponse.ok("Run recomputed under the new LOP-divisor rule", result));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to recompute run: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/recover-records-from-payslips ──────
    // INCIDENT RECOVERY ONLY — 2026-09-02. See
    // PayrollComputationService#recoverRecordsFromPayslips javadoc. ADMIN only.
    @PostMapping("/{runId}/recover-records-from-payslips")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<?>> recoverRecordsFromPayslips(
            @PathVariable UUID runId,
            Authentication authentication) {
        try {
            String actor = authentication != null ? authentication.getName() : "system";
            var result = payrollComputationService.recoverRecordsFromPayslips(runId, actor);
            return ResponseEntity.ok(ApiResponse.ok("Run records recovered from payslips", result));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to recover run: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/backfill-attendance ────────────────
    // ONE-TIME BACKFILL ONLY — 2026-09-02. See
    // PayrollComputationService#backfillMissingAttendanceRecord javadoc.
    // Purely additive (refuses to touch an existing record). ADMIN only.
    // Body: { employeeId, employeeName, department, totalWorkingDays, lopDays,
    //         totalMonthDays?, weekOffDays?, publicHolidayDays? }
    @PostMapping("/{runId}/backfill-attendance")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<?>> backfillAttendance(
            @PathVariable UUID runId,
            @RequestBody Map<String, Object> body,
            Authentication authentication) {
        try {
            String actor = authentication != null ? authentication.getName() : "system";
            String employeeId = (String) body.get("employeeId");
            String employeeName = (String) body.get("employeeName");
            String department = (String) body.get("department");
            int totalWorkingDays = ((Number) body.get("totalWorkingDays")).intValue();
            int lopDays = ((Number) body.get("lopDays")).intValue();
            Integer totalMonthDays = body.get("totalMonthDays") != null ? ((Number) body.get("totalMonthDays")).intValue() : null;
            Integer weekOffDays = body.get("weekOffDays") != null ? ((Number) body.get("weekOffDays")).intValue() : null;
            Integer publicHolidayDays = body.get("publicHolidayDays") != null ? ((Number) body.get("publicHolidayDays")).intValue() : null;

            var result = payrollComputationService.backfillMissingAttendanceRecord(
                    runId, employeeId, employeeName, department, totalWorkingDays, lopDays,
                    totalMonthDays, weekOffDays, publicHolidayDays, actor);
            return ResponseEntity.ok(ApiResponse.ok("Attendance record backfilled", result));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to backfill attendance: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/revert-for-resample ────────────────
    // ONE-TIME, EXPLICITLY-AUTHORIZED EXCEPTION — 2026-09-02. See
    // PayrollRunResetService#revertPaidRunForResample javadoc: this deliberately
    // bypasses the PAID-immutability guard to revert a run to DRAFT and clear its
    // real attendance so it can be resynced with sample/stub data. NOT a general
    // "undo PAID" endpoint. ADMIN only.
    @PostMapping("/{runId}/revert-for-resample")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<PayrollRun>> revertForResample(
            @PathVariable UUID runId,
            Authentication authentication) {
        try {
            String actor = authentication != null ? authentication.getName() : "system";
            PayrollRun run = payrollRunResetService.revertPaidRunForResample(runId, actor);
            return ResponseEntity.ok(ApiResponse.ok("Run reverted to DRAFT and attendance cleared for resample", run));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to revert run: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/audit ────────────────────────────────
    @GetMapping("/{runId}/audit")
    public ResponseEntity<ApiResponse<?>> getAuditLog(@PathVariable UUID runId) {
        try {
            payrollRunService.getActiveRun(runId); // validates existence
            var logs = auditLogRepository.findByRunIdOrderByPerformedAtDesc(runId);
            return ResponseEntity.ok(ApiResponse.ok(logs));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ApiResponse.error(e.getMessage()));
        }
    }

    // ── GET /{runId}/rejection-reason ─────────────────────────────────────────
    // Latest HR attendance-review rejection note for the run (drives the admin's
    // "send correction to HRMS" banner). Empty string when the run was never rejected.
    // Also reports whether a correction request was already emailed for THIS rejection
    // (i.e. an HRMS_CORRECTION_REQUEST log more recent than the rejection itself) — the
    // "Send correction request to HRMS" button stays disabled once that's true, so a
    // second click can't fire a duplicate email. Scanning DESC (newest first) and
    // stopping at the rejection note itself keeps this scoped to the CURRENT rejection:
    // an older correction email from a prior reject→fix→reject cycle doesn't count.
    @GetMapping("/{runId}/rejection-reason")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getRejectionReason(@PathVariable UUID runId) {
        payrollRunService.getActiveRun(runId);
        String reason = "";
        boolean alreadySent = false;
        for (var log : auditLogRepository.findByRunIdOrderByPerformedAtDesc(runId)) {
            if ("HRMS_CORRECTION_REQUEST".equals(log.getAction())) {
                alreadySent = true;
                continue;
            }
            String n = log.getNotes();
            if (n != null && n.contains("Attendance review rejected")) {
                int i = n.indexOf(": ");
                reason = i >= 0 ? n.substring(i + 2) : n;
                break; // this is the most recent rejection — anything after it is older history
            }
        }
        if (reason.isEmpty()) alreadySent = false; // never rejected — nothing to have sent
        return ResponseEntity.ok(ApiResponse.ok(
                Map.of("reason", reason, "correctionRequestSent", alreadySent)));
    }

    // ── POST /{runId}/hrms-feedback ───────────────────────────────────────────
    // ADMIN forwards HR's attendance-rejection reason (+ optional note) to the
    // HRMS team so they can correct source data. Body: { toEmail, message }.
    @PostMapping("/{runId}/hrms-feedback")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> sendHrmsFeedback(
            @PathVariable UUID runId,
            @RequestBody Map<String, String> body,
            Authentication authentication) {
        PayrollRun run;
        try {
            run = payrollRunService.getActiveRun(runId);
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        }
        String toEmail = body.get("toEmail");
        if (toEmail == null || toEmail.isBlank()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("HRMS recipient email is required."));
        }
        String adminNote = com.ofps.common.NoteText.limit(body.getOrDefault("message", ""), "The note");
        String hrReason = auditLogRepository.findByRunIdOrderByPerformedAtDesc(runId).stream()
                .map(l -> l.getNotes())
                .filter(n -> n != null && n.contains("Attendance review rejected"))
                .findFirst()
                .map(n -> { int i = n.indexOf(": "); return i >= 0 ? n.substring(i + 2) : n; })
                .orElse("");
        String actor = authentication != null ? authentication.getName() : "admin";
        try {
            emailService.sendHrmsCorrectionRequest(toEmail, run.getPeriodLabel(),
                    String.valueOf(run.getCycleStart()), String.valueOf(run.getCycleEnd()),
                    hrReason, adminNote, actor);
            var log = new com.ofps.model.PayrollAuditLog();
            log.setRunId(runId);
            log.setAction("HRMS_CORRECTION_REQUEST");
            log.setPerformedBy(actor);
            log.setPerformedAt(java.time.LocalDateTime.now());
            log.setNotes("Correction request emailed to HRMS (" + toEmail + "). HR reason: " + hrReason
                    + (adminNote.isBlank() ? "" : " | Admin note: " + adminNote));
            auditLogRepository.save(log);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Correction request emailed to HRMS at " + toEmail,
                    Map.of("sent", true, "toEmail", toEmail, "hrReason", hrReason)));
        } catch (Exception e) {
            // Delivery failed (e.g. SMTP down) — echo the composed text so the admin
            // can forward it manually. Never lose the correction request.
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(ApiResponse.error(
                    "Could not email HRMS (" + e.getMessage() + "). HR reason to forward manually: " + hrReason));
        }
    }
}
