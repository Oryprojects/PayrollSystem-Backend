package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.payroll.*;
import com.ofps.model.PayrollRun;
import com.ofps.service.PayrollComputationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class PayrollComputationController {

    @Autowired private PayrollComputationService computationService;
    @Autowired private com.ofps.service.PayrollPayslipBatchService payslipBatchService;
    @Autowired private com.ofps.service.PayslipDispatchService payslipDispatchService;
    @Autowired private com.ofps.service.AsyncPayslipDispatcher asyncPayslipDispatcher;
    @Autowired private com.ofps.service.BankFileService bankFileService;
    @Autowired private com.ofps.service.PdfPasswordService pdfPasswordService;
    @Autowired private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;
    @Autowired private com.ofps.repository.EmployeeRepository employeeRepository;
    @Autowired private com.ofps.repository.CompanyPayrollSettingsRepository payrollSettingsRepository;
    @Autowired private com.ofps.security.AuthorizationService authz;
    @Autowired private com.ofps.service.PayrollApprovalService approvalService;

    // ── POST /api/v1/payroll/runs/{runId}/dispatch ────────────────────────────
    // Wizard step 8: email the (frozen) payslips, password-protected. LOCKED/FINALIZED
    // runs only. Validation is synchronous (rejects un-locked runs); the send runs async.
    @PostMapping("/api/v1/payroll/runs/{runId}/dispatch")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR')")
    public ResponseEntity<ApiResponse<?>> dispatchPayslips(@PathVariable UUID runId,
            @RequestBody(required = false) Map<String, Object> body) {
        return startDispatch(runId, body, false, "Dispatch");
    }

    // ── POST /api/v1/payroll/runs/{runId}/dispatch/retry ──────────────────────
    // Retries FAILED sends only. Optional {"employeeIds": [...]} narrows it to those employees; without it, every failed one.
    @PostMapping("/api/v1/payroll/runs/{runId}/dispatch/retry")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR')")
    public ResponseEntity<ApiResponse<?>> retryDispatch(@PathVariable UUID runId,
            @RequestBody(required = false) Map<String, Object> body) {
        return startDispatch(runId, body, true, "Retry");
    }

    /**
     * Shared by send and retry. Validates synchronously (409 if not dispatchable / already sending, 400 for a bad selection),
     * marks exactly the covered employees PENDING, then hands those same ids to the async dispatcher. The response lists them,
     * so the screen knows whose progress to follow.
     */
    private ResponseEntity<ApiResponse<?>> startDispatch(UUID runId, Map<String, Object> body, boolean onlyFailed, String what) {
        try {
            payslipDispatchService.assertDispatchable(runId);   // 409 if not PAYMENT_INITIATED/PAID
            java.util.Set<String> selection = null;
            if (body != null && body.get("employeeIds") != null) {
                java.util.List<String> ids = new java.util.ArrayList<>();
                if (body.get("employeeIds") instanceof java.util.Collection<?> c) for (Object o : c) ids.add(o == null ? null : o.toString());
                selection = payslipDispatchService.validateSelection(runId, ids);   // 400 if empty / not in this run
            }
            java.util.List<String> queued = payslipDispatchService.queue(runId, selection, onlyFailed);
            if (queued.isEmpty()) {
                return ResponseEntity.ok(ApiResponse.ok(
                        onlyFailed ? "Nothing to retry - no failed payslips." : "Everyone in this run already has their payslip.",
                        Map.of("queued", queued)));
            }
            asyncPayslipDispatcher.dispatch(runId, false, new java.util.LinkedHashSet<>(queued));   // off-thread render+encrypt+email
            return ResponseEntity.accepted().body(ApiResponse.ok(
                    what + " started for " + queued.size() + " employee" + (queued.size() == 1 ? "" : "s"),
                    Map.of("queued", queued)));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(ApiResponse.error(what + " failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/dispatch-status ──────────────────────
    @GetMapping("/api/v1/payroll/runs/{runId}/dispatch-status")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR')")
    public ResponseEntity<ApiResponse<?>> dispatchStatus(@PathVariable UUID runId) {
        return ResponseEntity.ok(ApiResponse.ok(payslipDispatchService.getStatus(runId)));
    }

    // ── GET /api/v1/payroll/runs/{runId}/payslip-passwords ───────────────────
    // Returns the resolved PDF password for every employee in a payroll run.
    // Restricted to ADMIN/HR — never exposed to employees.
    @GetMapping("/api/v1/payroll/runs/{runId}/payslip-passwords")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR')")
    public ResponseEntity<ApiResponse<?>> getPayslipPasswords(@PathVariable UUID runId) {
        try {
            String scheme = payrollSettingsRepository.findFirstByOrderByIdAsc()
                    .map(com.ofps.model.CompanyPayrollSettings::getPayslipPasswordScheme)
                    .orElse("PAN");

            List<com.ofps.model.PayrollRecord> records = payrollRecordRepository.findByRunId(runId);
            List<Map<String, String>> result = new java.util.ArrayList<>();
            for (com.ofps.model.PayrollRecord rec : records) {
                com.ofps.model.Employee emp =
                        employeeRepository.findByEmployeeId(rec.getEmployeeId()).orElse(null);
                if (emp == null) continue;
                String password = pdfPasswordService.resolvePassword(emp, scheme);
                Map<String, String> row = new java.util.LinkedHashMap<>();
                row.put("employeeId", emp.getEmployeeId());
                row.put("name", emp.getName() != null ? emp.getName() : "—");
                row.put("password", password);
                row.put("scheme", scheme);
                result.add(row);
            }
            // Sort by employee ID for consistent display
            result.sort(java.util.Comparator.comparing(m -> m.get("employeeId")));
            return ResponseEntity.ok(ApiResponse.ok("Payslip passwords resolved", result));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to resolve passwords: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/generate-payslips ───────────────────

    // Wizard step 7: batch-generate immutable Payslip snapshots for every employee in
    // the run (APPROVED/LOCKED only). Persists data; PDFs render per-download.
    @PostMapping("/api/v1/payroll/runs/{runId}/generate-payslips")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<com.ofps.dto.payroll.PayslipBatchResultDTO>> generatePayslips(
            @PathVariable UUID runId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            com.ofps.dto.payroll.PayslipBatchResultDTO result =
                    payslipBatchService.generateForRun(runId, actor);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Payslips generated: " + result.getGenerated()
                            + " (" + result.getSkippedLocked() + " locked, " + result.getFailed() + " failed)",
                    result));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Payslip generation failed: " + e.getMessage()));
        }
    }
    @Autowired private com.ofps.security.AuthorizationService authorizationService;

    // ── POST /api/v1/payroll/runs/{runId}/compute ─────────────────────────────
    // ADMIN triggers ATTENDANCE_LOCKED → PROCESSING; the system finishes with
    // PROCESSING → COMPUTED. The LOP formula is the admin-configured
    // company_settings.lop_formula — it is no longer accepted per-request.
    @PostMapping("/api/v1/payroll/runs/{runId}/compute")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<PayrollComputationResultDTO>> computePayroll(
            @PathVariable UUID runId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            String role  = authorizationService.primaryRole(auth);
            PayrollComputationResultDTO result = computationService.computeAll(runId, actor, role);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Payroll computed: " + result.getSuccessCount() + " records", result));
        } catch (org.springframework.security.access.AccessDeniedException e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Computation failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/computation-summary ─────────────────
    @GetMapping("/api/v1/payroll/runs/{runId}/computation-summary")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR')")
    public ResponseEntity<ApiResponse<ComputationSummaryDTO>> getComputationSummary(
            @PathVariable UUID runId) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(computationService.getComputationSummary(runId)));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/recompute/{employeeId} ─────────────
    @PostMapping("/api/v1/payroll/runs/{runId}/recompute/{employeeId}")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<PayrollComputationResultDTO>> recomputeEmployee(
            @PathVariable UUID runId,
            @PathVariable String employeeId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            PayrollComputationResultDTO result =
                    computationService.recomputeEmployee(runId, employeeId, actor);
            return ResponseEntity.ok(ApiResponse.ok("Recomputed employee " + employeeId, result));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Recompute failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/payroll-register ────────────────────
    // MANAGER has read access: approval (MANAGER_REVIEW) is each Reporting Manager's review
    // of the computed register, so managers must be able to see the numbers —
    // but ONLY for the people who report to them, in whatever department, not the
    // whole company (found 2026-08-23: any authenticated MANAGER got every
    // employee in the run). ADMIN/HR remain unrestricted.
    @GetMapping("/api/v1/payroll/runs/{runId}/payroll-register")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR','ROLE_MANAGER')")
    public ResponseEntity<ApiResponse<List<PayrollRegisterRowDTO>>> getPayrollRegister(
            @PathVariable UUID runId, Authentication auth) {
        try {
            List<PayrollRegisterRowDTO> rows = computationService.getPayrollRegister(runId);
            if (!authz.hasAnyRole(auth, "ADMIN", "HR")) {
                // By reporting line, never by department: the same people this manager is asked to approve. A manager's
                // sign-in may have no employee record at all, and so no department.
                java.util.Set<String> team = new java.util.HashSet<>(authz.directReportIds(auth));
                // a manager with no manager above them approves their own pay with their team's, so its line is one of these
                String me = authz.ownEmployeeId(auth);
                if (approvalService.approvesOwnPay(me, authz.resolvePrincipalEmail(auth))) team.add(me);
                rows = rows.stream()
                        .filter(r -> team.contains(r.getEmployeeId()))
                        .collect(java.util.stream.Collectors.toList());
            }
            return ResponseEntity.ok(ApiResponse.ok(rows));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/my-pay ───────────────────────────────
    // The caller's OWN line of the run, read-only, and whose approval it waits on. A manager checks their own calculation here:
    // it is approved by their own Reporting Manager, or by themselves when they have no manager above them. Only the status and who decides are shown, not the rest of that approval: the other people in it are not the caller's.
    @GetMapping("/api/v1/payroll/runs/{runId}/my-pay")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR','ROLE_MANAGER')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getMyPay(@PathVariable UUID runId, Authentication auth) {
        try {
            String me = authz.ownEmployeeId(auth);
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            out.put("employeeId", me);
            PayrollRegisterRowDTO row = me == null ? null : computationService.getPayrollRegister(runId).stream()
                    .filter(r -> me.equalsIgnoreCase(r.getEmployeeId()))
                    .findFirst().orElse(null);
            out.put("row", row);
            ApprovalStatusDTO.DepartmentApproval approval = row == null ? null : approvalService.approvalOf(runId, me);
            if (approval != null) {
                Map<String, Object> a = new java.util.LinkedHashMap<>();
                a.put("status", approval.getStatus());
                a.put("approver", approvalService.approverNameOf(approval.getDepartmentName()));
                a.put("approverEmail", approval.getApproverEmail());
                a.put("byYou", approvalService.approvesOwnPay(me, authz.resolvePrincipalEmail(auth)));
                a.put("decidedAt", "REJECTED".equals(approval.getStatus()) ? approval.getRejectedAt() : approval.getApprovedAt());
                out.put("approval", a);
            } else {
                out.put("approval", null);
            }
            return ResponseEntity.ok(ApiResponse.ok(out));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/department-summary ─────────────────
    // Read-only report: computed payroll totals grouped by department for one run.
    // ADMIN/HR see everyone. A MANAGER sees only their own direct reports (grouped by department), so the
    // totals reconcile with the dashboard's Team Net Pay and Team Payslips (MGR-PAY-001, owner decision 2026-10-06).
    // The approval register above uses the same team.
    @GetMapping("/api/v1/payroll/runs/{runId}/department-summary")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR','ROLE_MANAGER')")
    public ResponseEntity<ApiResponse<List<com.ofps.dto.payroll.DepartmentPayrollSummaryDTO>>> getDepartmentSummary(
            @PathVariable UUID runId, Authentication auth) {
        try {
            java.util.Set<String> scope = authz.hasAnyRole(auth, "ADMIN", "HR") ? null : authz.directReportIds(auth);
            return ResponseEntity.ok(ApiResponse.ok(computationService.getDepartmentSummary(runId, scope)));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/bank-file ───────────────────────────
    // Run-scoped NEFT bank file, built from the per-run computed register (not the
    // legacy month/year payslips). Correct as soon as the run is COMPUTED/APPROVED.
    @GetMapping("/api/v1/payroll/runs/{runId}/bank-file")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR')")
    public ResponseEntity<?> downloadRunBankFile(@PathVariable UUID runId) {
        try {
            byte[] xlsx = bankFileService.generateBankTransferExcelForRun(runId);
            return ResponseEntity.ok()
                    .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"BankTransfer_" + runId + ".xlsx\"")
                    .contentType(org.springframework.http.MediaType.parseMediaType(
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(xlsx);
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Bank file generation failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/bank-file/validate ──────────────────
    @GetMapping("/api/v1/payroll/runs/{runId}/bank-file/validate")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR')")
    public ResponseEntity<ApiResponse<List<String>>> validateRunBankFile(@PathVariable UUID runId) {
        return ResponseEntity.ok(ApiResponse.ok(bankFileService.validateBankDetailsForRun(runId)));
    }

    // ── GET /api/v1/payroll/runs/{runId}/pre-run-anomalies ───────────────────
    @GetMapping("/api/v1/payroll/runs/{runId}/pre-run-anomalies")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<List<PreRunAnomalyDTO>>> getPreRunAnomalies(
            @PathVariable UUID runId) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(computationService.getPreRunAnomalies(runId)));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/math-verification ───────────────────
    @GetMapping("/api/v1/payroll/runs/{runId}/math-verification")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_HR')")
    public ResponseEntity<ApiResponse<MathVerificationResultDTO>> getMathVerification(
            @PathVariable UUID runId) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(computationService.getMathVerification(runId)));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/confirm-calculations ───────────────
    // HR/Admin confirm the computed register: COMPUTED → MANAGER_REVIEW
    @PostMapping("/api/v1/payroll/runs/{runId}/confirm-calculations")
    @PreAuthorize("hasAnyAuthority('ROLE_HR','ROLE_ADMIN')")
    public ResponseEntity<ApiResponse<PayrollRun>> confirmCalculations(
            @PathVariable UUID runId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            String role  = authorizationService.primaryRole(auth);
            PayrollRun run = computationService.confirmCalculations(runId, actor, role);
            return ResponseEntity.ok(ApiResponse.ok("Calculations confirmed — sent to manager review", run));
        } catch (org.springframework.security.access.AccessDeniedException e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error(e.getMessage()));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Confirm failed: " + e.getMessage()));
        }
    }
}
