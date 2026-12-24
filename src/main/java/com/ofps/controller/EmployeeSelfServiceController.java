package com.ofps.controller;

import com.ofps.model.PayslipDownloadLog;
import com.ofps.model.ProfileUpdateRequest;
import com.ofps.repository.PayslipDownloadLogRepository;
import com.ofps.repository.ProfileUpdateRequestRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.Map;

@RestController
@RequestMapping("/api/employee")
@CrossOrigin(origins = "*", maxAge = 3600)
public class EmployeeSelfServiceController {

    @Autowired(required = false) private com.ofps.service.NotificationService notificationService;
    @Autowired private com.ofps.repository.PayslipRepository payslipRepository;
    @Autowired private com.ofps.repository.EmployeeRepository employeeRepository;
    @Autowired private PayslipDownloadLogRepository payslipDownloadLogRepository;
    @Autowired private ProfileUpdateRequestRepository profileUpdateRequestRepository;
    @Autowired private com.ofps.service.ProfileChangeRequests changeRequests;
    @Autowired private com.ofps.service.PayslipPdfService payslipPdfService;
    @Autowired private com.ofps.service.PayslipZipService payslipZipService;
    @Autowired private com.ofps.security.AuthorizationService authz;
    @Autowired private com.ofps.service.AuditLogService auditLogService;

    // NOTE: GET /dashboard/{employeeId} and GET /profile/{employeeId} were removed
    // 2026-08-23 as dead code — confirmed via a full frontend grep to have zero
    // callers. The real dashboard endpoint the frontend uses is
    // EmployeePanelController.getDashboardStats (GET /employee/dashboard/stats,
    // see its 2026-08-21 comment), and the real profile endpoint ProfilePage.jsx
    // calls is EmployeeController.getProfile (GET /employees/profile/{employeeId},
    // note the plural "employees"). CycleCalculatorService and SalaryDayCalculator
    // were only used by the deleted getDashboard method and are removed with it;
    // employeeRepository/payslipRepository remain in use by the endpoints below.

    // ─────────────────────────────────────────────────────────────────────────
    // POST /api/employee/data-export-log
    // Fire-and-forget audit trail for the "Download Data" self-service PII
    // export (UserSettings.jsx handleDownloadData -> GET /employees/profile/{id}
    // for unmasked Aadhaar/PAN/bank details, then a client-side jsPDF build).
    // That GET never wrote to any audit table, unlike every payslip-download
    // path in this codebase (PayslipController and this controller's own
    // getSinglePayslip/getPayslipsByRange all write to PayslipDownloadLog on
    // every download). This is the employee's own data — not masked here, an
    // export feature that masked the requester's own data would defeat its
    // purpose — so this endpoint only records that the export happened; it
    // does not gate or serve the data itself. general audit_log is enough for
    // this (no need for a PayslipDownloadLog-style dedicated table). Ownership
    // is resolved from the JWT principal, never a body employeeId.
    // ─────────────────────────────────────────────────────────────────────────
    @PostMapping("/data-export-log")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<?> logDataExport(Authentication authentication) {
        String email = authz.resolvePrincipalEmail(authentication);
        var employee = email != null ? employeeRepository.findByEmail(email).orElse(null) : null;
        if (employee == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Employee profile not found"));
        }
        String actor = authentication != null ? authentication.getName() : employee.getEmployeeId();
        auditLogService.log(actor, "PII_DATA_EXPORT", "EMPLOYEE",
                "Employee " + employee.getEmployeeId() + " downloaded their own personal data archive "
                        + "(PDF; includes unmasked Aadhaar/PAN/bank account details).");
        return ResponseEntity.ok(Map.of("logged", true));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // GET /api/employee/payslips/{employeeId}?month=January&year=2026
    // Returns: PDF byte stream for single month
    // ─────────────────────────────────────────────────────────────────────────
    @com.ofps.security.LeaverMayUse
    @GetMapping(value = "/payslips/{employeeId}", produces = "application/pdf")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<byte[]> getSinglePayslip(
            @PathVariable String employeeId,
            @RequestParam String month,
            @RequestParam int year,
            HttpServletRequest request,
            Authentication authentication) {

        var payslipOpt = payslipRepository.findByEmployeeIdAndMonthAndYear(employeeId, month, year);
        if (payslipOpt.isEmpty()) {
            // No stored snapshot yet — client shows "not yet available" UI
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        // Same "self-service is Locked-only" contract as PayslipController (found 2026-08-21
        // during the Employee Payslips QA pass) — this endpoint was serving any stored
        // snapshot, including "Generated" (pre-payment) ones, leaking unconfirmed net pay.
        // HR/ADMIN keep their legitimate pre-lock preview access.
        if (!authz.hasAnyRole(authentication, "HR", "ADMIN")
                && !com.ofps.model.Payslip.isEmployeeVisible(payslipOpt.get().getStatus())) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        byte[] pdfBytes;
        try {
            // Renders from the stored Payslip snapshot (immutable — no recompute).
            pdfBytes = payslipPdfService.generatePayslipPdf(employeeId, month, year);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        // Log the download (requirement 6 history) - under the employee's id only when THEY downloaded it; an HR/Admin
        // preview goes to the audit trail, not into the employee's own download history (BUG-003).
        if (authz.isSelf(authentication, employeeId)) {
            payslipDownloadLogRepository.save(PayslipDownloadLog.builder()
                .employeeId(employeeId)
                .downloadedMonth(month)
                .downloadedYear(year)
                .downloadType("SINGLE")
                .downloadedAt(LocalDateTime.now())
                .ipAddress(com.ofps.util.ClientIpUtil.getClientIp(request))
                .build());
        } else {
            auditLogService.log(authentication != null ? authentication.getName() : "system", "PAYSLIP_DOWNLOAD", "PAYROLL",
                    "Downloaded payslip for " + employeeId + " " + month + " " + year);
        }

        String filename = String.format("Payslip_%s_%s_%d.pdf", employeeId, month, year);
        return ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=\"" + filename + "\"")
            .body(pdfBytes);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // GET /api/employee/payslips/{employeeId}/range?from=2025-11&to=2026-01
    // Returns: ZIP of PDFs for each available month in range
    // ─────────────────────────────────────────────────────────────────────────
    @com.ofps.security.LeaverMayUse
    @GetMapping(value = "/payslips/{employeeId}/range", produces = "application/zip")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<byte[]> getPayslipsByRange(
            @PathVariable String employeeId,
            @RequestParam String from,  // YYYY-MM
            @RequestParam String to,
            HttpServletRequest request,
            Authentication authentication) {

        java.time.YearMonth fromYm = java.time.YearMonth.parse(from);
        java.time.YearMonth toYm   = java.time.YearMonth.parse(to);

        // Enforce 12-month maximum
        long monthSpan = fromYm.until(toYm, java.time.temporal.ChronoUnit.MONTHS);
        if (monthSpan < 0 || monthSpan > 11) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        // Build ZIP of THIS employee's stored payslips in range (snapshots, never recomputed).
        // Locked-only for self-service (same contract as the single-PDF endpoint above);
        // HR/ADMIN keep their legitimate pre-lock preview access.
        boolean lockedOnly = !authz.hasAnyRole(authentication, "HR", "ADMIN");
        com.ofps.service.PayslipZipService.ZipResult zip;
        try {
            zip = payslipZipService.buildZip(employeeId, fromYm, toYm, lockedOnly);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        // Log range download (requirement 6 history) - same rule as the single download above.
        if (authz.isSelf(authentication, employeeId)) {
            payslipDownloadLogRepository.save(PayslipDownloadLog.builder()
                .employeeId(employeeId)
                .downloadedMonth(from + "_to_" + to)
                .downloadedYear(toYm.getYear())
                .downloadType("RANGE")
                .downloadedAt(LocalDateTime.now())
                .ipAddress(com.ofps.util.ClientIpUtil.getClientIp(request))
                .build());
        } else {
            auditLogService.log(authentication != null ? authentication.getName() : "system", "PAYSLIP_DOWNLOAD", "PAYROLL",
                    "Downloaded payslips for " + employeeId + " " + from + " to " + to);
        }

        String fromStr = from.replace("-", "");
        String toStr   = to.replace("-", "");
        String filename = String.format("Payslips_%s_%s_to_%s.zip", employeeId, fromStr, toStr);

        return ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=\"" + filename + "\"")
            .header("X-Payslip-Count", String.valueOf(zip.getCount()))
            .body(zip.getBytes());
    }

    // NOTE: GET /profile/{employeeId} (masked Aadhaar/bank profile view) was removed
    // 2026-08-23 alongside getDashboard above — zero frontend callers confirmed by
    // grep; ProfilePage.jsx calls EmployeeController.getProfile at the plural
    // /employees/profile/{employeeId} path instead.

    // ─────────────────────────────────────────────────────────────────────────
    // GET /api/employee/profile-update-requests?employeeId=EMP-DEMO
    // Returns list of profile update requests for the given employee
    // ─────────────────────────────────────────────────────────────────────────
    @GetMapping("/profile-update-requests")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> getProfileUpdateRequests(@RequestParam String employeeId) {
        var requests = profileUpdateRequestRepository.findByEmployeeIdOrderByRequestedAtDesc(employeeId);
        var result = requests.stream().map(r -> {
            var m = new java.util.LinkedHashMap<String, Object>();
            m.put("id",             r.getId());
            m.put("fieldName",      r.getFieldName());
            m.put("requestedValue", r.getRequestedValue());
            m.put("reason",         r.getReason() != null ? r.getReason() : "");
            m.put("status",         r.getStatus());
            m.put("requestedAt",    r.getRequestedAt() != null ? com.ofps.common.ApiTime.instant(r.getRequestedAt()) : "");
            m.put("reviewedBy",     r.getReviewedBy() != null ? r.getReviewedBy() : "");
            m.put("hrRemarks",      r.getRemarks() != null ? r.getRemarks() : "");
            return m;
        }).collect(java.util.stream.Collectors.toList());
        return ResponseEntity.ok(result);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // POST /api/employee/profile-update-request
    // Body: { employeeId, fieldName, requestedValue, reason }
    // Puts one field's change in Admin's queue. What the record holds now is read from the record.
    // ─────────────────────────────────────────────────────────────────────────
    @PostMapping("/profile-update-request")
    @PreAuthorize("@authz.isSelf(authentication, #body['employeeId']) or @authz.hasAnyRole(authentication,'ADMIN')")
    @Transactional
    public ResponseEntity<?> submitProfileUpdateRequest(@RequestBody Map<String, Object> body) {
        String employeeId     = (String) body.get("employeeId");
        String fieldName      = (String) body.get("fieldName");
        String requestedValue = (String) body.get("requestedValue");
        String reason         = (String) body.getOrDefault("reason", "");

        if (employeeId == null || fieldName == null || requestedValue == null) {
            return ResponseEntity.badRequest()
                .body(Map.of("error", "employeeId, fieldName and requestedValue are required."));
        }
        if (com.ofps.service.ProfileChangeRequests.isBankField(fieldName)) {
            // A bank detail on its own joins the bank change that is waiting: they are decided together.
            Map<String, Object> bank = new java.util.HashMap<>(body);
            com.ofps.service.ProfileChangeRequests.BANK_FIELDS.forEach(f -> {
                bank.remove(f);
                if (f.equalsIgnoreCase(fieldName)) bank.put(f, requestedValue);
            });
            return submitBankChangeRequest(bank);
        }

        var employee = employeeRepository.lockByEmployeeId(employeeId).orElse(null);
        if (employee == null) return noEmployee();
        var req = changeRequests.submitField(employee, fieldName, requestedValue, reason);
        tellAdmins(employeeId, fieldName, reason, req);

        return ResponseEntity.status(HttpStatus.CREATED).body(
            Map.of("message", "Your request has been submitted. Admin will review within 2 working days.")
        );
    }

    // ─────────────────────────────────────────────────────────────────────────
    // POST /api/employee/bank-change-request
    // Body: { employeeId, bankName?, bankAccountNumber?, ifscCode?, reason? }
    // One change, decided as a whole. It takes the place of a change that is already waiting.
    // ─────────────────────────────────────────────────────────────────────────
    @PostMapping("/bank-change-request")
    @PreAuthorize("@authz.isSelf(authentication, #body['employeeId']) or @authz.hasAnyRole(authentication,'ADMIN')")
    @Transactional
    public ResponseEntity<?> submitBankChangeRequest(@RequestBody Map<String, Object> body) {
        String employeeId = (String) body.get("employeeId");
        String reason     = (String) body.getOrDefault("reason", "");
        if (employeeId == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "employeeId is required."));
        }
        var employee = employeeRepository.lockByEmployeeId(employeeId).orElse(null);
        if (employee == null) return noEmployee();

        Map<String, String> sent = new java.util.HashMap<>();
        com.ofps.service.ProfileChangeRequests.BANK_FIELDS.forEach(f -> {
            if (body.get(f) != null) sent.put(f, String.valueOf(body.get(f)));
        });
        var change = changeRequests.submitBank(employee, sent, reason);
        if (change.withdrawn()) {
            return ResponseEntity.ok(Map.of("message",
                    "Your waiting bank change has been withdrawn. Your details on record stay as they are."));
        }
        tellAdmins(employeeId, "their bank details", reason, change.waiting().get(0));

        return ResponseEntity.status(HttpStatus.CREATED).body(
            Map.of("message", "Your bank change has been submitted. Admin will review within 2 working days.")
        );
    }

    private ResponseEntity<?> noEmployee() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Employee not found."));
    }

    /** Admin decides it (Approvals): tell every Admin login that it waits (until 2026-12-10 nobody was told). */
    private void tellAdmins(String employeeId, String what, String reason, ProfileUpdateRequest req) {
        if (notificationService == null) return;
        notificationService.notifyAdmins(com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS,
                "Profile update awaiting your approval — " + notificationService.nameAndId(employeeId),
                notificationService.nameAndId(employeeId) + " asks to change " + what + "."
                        + (reason == null || reason.isBlank() ? "" : " Reason: " + reason),
                "info", req.getId() == null ? null : String.valueOf(req.getId()));
    }
}
