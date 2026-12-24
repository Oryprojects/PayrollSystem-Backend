package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayslipDownloadLog;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipDownloadLogRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.PayrollService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.Month;
import java.time.YearMonth;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@RestController
@RequestMapping("/api/employee")
public class PayslipController {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PayslipRepository payslipRepository;
    @Autowired private PayrollService payrollService;
    @Autowired private com.ofps.service.PayslipPdfService payslipPdfService;
    @Autowired private PayslipDownloadLogRepository downloadLogRepository;
    @Autowired private com.ofps.service.EmailService emailService;
    @Autowired private com.ofps.service.AuditLogService auditLogService;
    @Autowired private com.ofps.service.PdfPasswordService pdfPasswordService;
    @Autowired private com.ofps.repository.CompanyPayrollSettingsRepository payrollSettingsRepository;
    @Autowired private com.ofps.security.AuthorizationService authz;
    @Autowired private com.ofps.service.SalaryRevisedMarker salaryRevisedMarker;
    @Autowired private com.ofps.service.PayPeriodCalculator payPeriodCalculator;

    // ── Helper ────────────────────────────────────────────────────────────────

    /** The pay month's cycle start, to match a payslip to the month a revision first showed in; null for a month that cannot be read. */
    private java.time.LocalDate cycleOf(Payslip p) {
        int month = parseMonth(p.getMonth());
        return month == 0 || p.getYear() == null ? null : payPeriodCalculator.getPayPeriodStart(month, p.getYear());
    }

    private Employee resolveEmployee(Principal principal) {
        if (principal == null) return null;
        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) return null;
        return employeeRepository.findByEmail(user.getEmail()).orElse(null);
    }

    // ── Generate payslip (admin/HR triggered) ─────────────────────────────────

    @PostMapping("/generate-payslip")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<?> generatePayslip(@RequestBody Map<String, Object> request) {
        try {
            String employeeId = (String) request.get("employeeId");
            String month = (String) request.get("month");
            Integer year = request.get("year") instanceof Integer
                    ? (Integer) request.get("year")
                    : Integer.parseInt(request.get("year").toString());

            int monthNumber    = Month.valueOf(month.toUpperCase()).getValue();
            int totalDaysInMonth = YearMonth.of(year, monthNumber).lengthOfMonth();
            int absentDays     = request.containsKey("absentDays")
                    ? Integer.parseInt(request.get("absentDays").toString()) : 0;

            Payslip payslip = payrollService.generatePayslipForEmployee(
                    employeeId, month, year, totalDaysInMonth, absentDays);
            return ResponseEntity.ok(payslip);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body("Invalid month format provided.");
        } catch (Exception e) {
            return ResponseEntity.badRequest().body("Error generating payslip: " + e.getMessage());
        }
    }

    // ── List all payslips for the logged-in employee ──────────────────────────

    @com.ofps.security.LeaverMayUse
    @GetMapping("/payslips")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<List<Payslip>> getMyPayslips(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.ok(Collections.emptyList());

        // LOCKED ONLY — see the identical fix and full rationale in
        // EmployeePanelController.getDashboardStats() (found 2026-08-21). This endpoint
        // backs UserPayslips.jsx, the other live self-service surface that had the same
        // "shows every status" contract violation.
        List<Payslip> payslips = new java.util.ArrayList<>(
                payslipRepository.findByEmployeeIdAndStatusIn(employee.getEmployeeId(), Payslip.EMPLOYEE_VISIBLE_STATUSES));
        // Sort newest first: year desc, then real calendar month desc within same year
        // (was: fallback to DB id within the same year, which is insertion order, not
        // calendar order — same bug as EmployeePanelController.getDashboardStats(), fixed
        // there first; HRController/ManagerController's equivalent team-payslip endpoints
        // already used the correct Month-based comparator below).
        payslips.sort((a, b) -> {
            Integer ya = a.getYear(), yb = b.getYear();
            if (ya == null && yb == null) return Long.compare(b.getId(), a.getId());
            if (ya == null) return 1;
            if (yb == null) return -1;
            int cmp = Integer.compare(yb, ya);
            if (cmp != 0) return cmp;
            int ma = monthValue(a.getMonth());
            int mb = monthValue(b.getMonth());
            cmp = Integer.compare(mb, ma);
            return cmp != 0 ? cmp : Long.compare(b.getId(), a.getId());
        });
        // the first month on a revised salary says so, once
        java.util.Map<java.time.LocalDate, com.ofps.service.SalaryRevisedMarker.Revised> revised =
                salaryRevisedMarker.firstMonthsOf(employee.getEmployeeId());
        if (!revised.isEmpty()) {
            payslips.forEach(p -> {
                java.time.LocalDate cycle = cycleOf(p);
                if (cycle != null) p.setSalaryRevised(revised.get(cycle));
            });
        }
        return ResponseEntity.ok(payslips);
    }

    private static int monthValue(String month) {
        try { return Month.valueOf(month.toUpperCase()).getValue(); }
        catch (Exception e) { return 0; }
    }

    // ── Payslip detail for one period (BUG-001 UI-EMP-DASH-003) ──────────────
    // GET /api/employee/payslips/{year}/{month}   month = 1..12 or a name ("July"/"Jul")
    // Backs the detail view opened from the dashboard's Recent Payslips and My Payslips.
    // Same Locked/PAID-only contract as getMyPayslips(); PAN/UAN are masked server-side
    // so the unmasked values never reach the browser.

    @com.ofps.security.LeaverMayUse
    @GetMapping("/payslips/{year}/{month}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<?> getMyPayslipDetail(@PathVariable int year, @PathVariable String month,
                                                Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.notFound().build();

        int monthNo = parseMonth(month);
        if (monthNo == 0) return ResponseEntity.badRequest().body(Map.of("message", "Invalid month."));

        // Scan instead of an exact-string lookup: historical imports stored "JANUARY"/"Jan".
        Payslip p = payslipRepository
                .findByEmployeeIdAndStatusIn(employee.getEmployeeId(), Payslip.EMPLOYEE_VISIBLE_STATUSES)
                .stream()
                .filter(s -> s.getYear() != null && s.getYear() == year && parseMonth(s.getMonth()) == monthNo)
                .max(java.util.Comparator.comparing(Payslip::getId))
                .orElse(null);
        if (p == null) return ResponseEntity.notFound().build();

        Map<String, Object> d = new java.util.LinkedHashMap<>();
        d.put("id", p.getId());
        d.put("employeeId", p.getEmployeeId());
        d.put("employeeName", p.getEmployeeName());
        d.put("month", p.getMonth());
        d.put("year", p.getYear());
        d.put("payDate", p.getPayDate());
        d.put("status", p.getStatus());
        d.put("workingDays", p.getWorkingDays());
        d.put("lopDays", p.getLopDays());
        d.put("basicSalary", p.getBasicSalary());
        d.put("hra", p.getHra());
        d.put("da", p.getDa());
        d.put("convenienceAllowance", p.getConvenienceAllowance());
        d.put("medicalAllowance", p.getMedicalAllowance());
        d.put("specialAllowance", p.getSpecialAllowance());
        d.put("performanceAllowance", p.getPerformanceAllowance());
        d.put("arrears", p.getArrears());
        d.put("bonus", p.getBonus());
        d.put("otherAllowances", p.getOtherAllowances());
        d.put("grossSalary", p.getGrossSalary());
        d.put("pf", p.getPf());
        d.put("esi", p.getEsi());
        d.put("professionalTax", p.getProfessionalTax());
        d.put("tds", p.getTds());
        d.put("lop", p.getLop());
        d.put("totalDeductions", p.getTotalDeductions());
        d.put("netSalary", p.getNetSalary());
        d.put("taxRegime", p.getTaxRegime());
        d.put("maskedPan", maskKeepLast4(employee.getPanNumber()));
        d.put("maskedUan", maskKeepLast4(employee.getUan()));
        java.time.LocalDate cycle = cycleOf(p);
        d.put("salaryRevised", cycle == null ? null : salaryRevisedMarker.firstMonthsOf(employee.getEmployeeId()).get(cycle));
        return ResponseEntity.ok(d);
    }

    /** 1..12, a full or 3+ letter month name, else 0. */
    private static int parseMonth(String month) {
        if (month == null) return 0;
        String s = month.trim();
        try {
            int n = Integer.parseInt(s);
            return n >= 1 && n <= 12 ? n : 0;
        } catch (NumberFormatException ignored) { /* fall through to name match */ }
        if (s.length() < 3) return 0;
        for (Month m : Month.values()) {
            if (m.name().equalsIgnoreCase(s) || m.name().startsWith(s.toUpperCase())) return m.getValue();
        }
        return 0;
    }

    private static String maskKeepLast4(String v) {
        if (v == null || v.isBlank()) return "";
        String s = v.trim();
        return s.length() <= 4 ? "XXXX" : "X".repeat(s.length() - 4) + s.substring(s.length() - 4);
    }

    // ── Get a single payslip by ID (ownership validated) ─────────────────────

    @com.ofps.security.LeaverMayUse
    @GetMapping("/payslip/{id}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<?> getPayslipById(@PathVariable Long id, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.notFound().build();

        Payslip payslip = payslipRepository.findById(id).orElse(null);
        if (payslip == null) return ResponseEntity.notFound().build();

        if (!Objects.equals(payslip.getEmployeeId(), employee.getEmployeeId()))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

        // Same "self-service shows only Locked payslips" contract as getMyPayslips()
        // above (found 2026-08-21) — without this, an employee who already knows/guesses
        // a payslip's numeric id could still fetch an unlocked ("Generated") snapshot
        // directly, bypassing the list endpoint's now-correct filtering.
        if (!Payslip.isEmployeeVisible(payslip.getStatus())) return ResponseEntity.notFound().build();

        return ResponseEntity.ok(payslip);
    }

    private java.util.Optional<Payslip> findPayslipForPeriod(String employeeId, String month, int year) {
        return payslipRepository.findByEmployeeIdAndMonthAndYear(employeeId, month, year)
                .or(() -> payslipRepository.findByEmployeeIdAndMonthIgnoreCaseAndYear(employeeId, month, year));
    }

    // ── Download payslip PDF (auth-gated, logged) ─────────────────────────────

    @com.ofps.security.LeaverMayUse
    @GetMapping("/payslip/{employeeId}/{month}/{year}/pdf")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<byte[]> getPayslipPdf(
            @PathVariable String employeeId,
            @PathVariable String month,
            @PathVariable int year,
            Principal principal,
            Authentication authentication,
            HttpServletRequest request) {
        // Ownership is enforced by @PreAuthorize above: the principal must BE this
        // employee, or hold HR/ADMIN. The old in-method check silently passed for
        // any authenticated user without an employee record — never trust a path
        // employeeId for ownership (CLAUDE.md §5).

        // Self-service downloads are Locked-only (same contract as getMyPayslips()/
        // getPayslipById() above, found 2026-08-21) — HR/ADMIN are NOT restricted here,
        // since they legitimately need to preview/verify a payslip PDF before it's
        // locked as part of the Run Payroll wizard.
        if (!authz.hasAnyRole(authentication, "HR", "ADMIN")) {
            boolean locked = findPayslipForPeriod(employeeId, month, year)
                    .map(p -> Payslip.isEmployeeVisible(p.getStatus()))
                    .orElse(false);
            if (!locked) return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }

        try {
            byte[] pdfBytes = payslipPdfService.generatePayslipPdf(employeeId, month, year);

            // Log the download (best-effort — never fail the PDF response)
            try {
                // The employee's download history is THEIR downloads. An HR/Admin preview of the PDF (the payroll
                // "Paid" step) used to be written under the employee's id too, so it showed up in their My Downloads
                // with HR's time and no request behind it (BUG-003). Those go to the audit trail only.
                if (authz.isSelf(authentication, employeeId)) {
                    String ip = (request != null) ? request.getRemoteAddr() : "unknown";
                    downloadLogRepository.save(
                        PayslipDownloadLog.builder()
                            .employeeId(employeeId)
                            .downloadedMonth(month)
                            .downloadedYear(year)
                            .downloadType("SINGLE")
                            .downloadedAt(LocalDateTime.now())
                            .ipAddress(ip)
                            .build());
                }
                // General audit trail (history requirement) → live audit_log table
                String actor = (principal != null) ? principal.getName() : employeeId;
                auditLogService.log(actor, "PAYSLIP_DOWNLOAD", "PAYROLL",
                        "Downloaded payslip for " + employeeId + " " + month + " " + year);
            } catch (Exception ignored) {}

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentDispositionFormData(
                    "attachment", "Payslip_" + employeeId + "_" + month + "_" + year + ".pdf");
            headers.setCacheControl("must-revalidate, post-check=0, pre-check=0");

            return new ResponseEntity<>(pdfBytes, headers, HttpStatus.OK);
        } catch (Exception e) {
            return new ResponseEntity<>(HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    // ── POST: Request payslip — always delivered to registered company email ──

    @com.ofps.security.LeaverMayUse
    @PostMapping("/payslip/{employeeId}/{month}/{year}/download")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId)")
    public ResponseEntity<Map<String, Object>> requestPayslipByEmail(
            @PathVariable String employeeId,
            @PathVariable String month,
            @PathVariable int year,
            @RequestBody(required = false) Map<String, Object> body,
            Principal principal,
            HttpServletRequest request) {

        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "message", "Authentication required"));
        }

        // Ownership check — employee can only request their own payslip
        Employee emp = resolveEmployee(principal);
        if (emp == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("success", false, "message", "Employee profile not found"));
        }
        if (!emp.getEmployeeId().equals(employeeId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "message", "Access denied"));
        }

        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        String toEmail = user != null ? user.getEmail() : null;
        if (toEmail == null || toEmail.isBlank()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", "No registered email found for your account"));
        }

        // Same Locked-only self-service contract as the other payslip endpoints above
        // (found 2026-08-21) — this path is self-only (no HR/ADMIN branch), so the check
        // is unconditional.
        boolean locked = findPayslipForPeriod(employeeId, month, year)
                .map(p -> Payslip.isEmployeeVisible(p.getStatus()))
                .orElse(false);
        if (!locked) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("success", false, "message", "Payslip not available yet for " + month + " " + year));
        }

        String purpose = (body != null && body.get("purpose") != null)
                ? body.get("purpose").toString()
                : "personal";

        try {
            byte[] pdfBytes = payslipPdfService.generatePayslipPdf(employeeId, month, year);

            // Password-protect before it leaves the system — same scheme as bulk
            // dispatch (PayslipDispatchService). The email template tells the
            // employee the PDF is protected, and this path previously wasn't.
            String scheme = payrollSettingsRepository.findFirstByOrderByIdAsc()
                    .map(com.ofps.model.CompanyPayrollSettings::getPayslipPasswordScheme)
                    .orElse("PAN");
            byte[] encrypted = pdfPasswordService.encrypt(
                    pdfBytes, pdfPasswordService.resolvePassword(emp, scheme));

            // One timestamp for the whole request, used for BOTH the download-history row and the response, so what
            // the wizard shows and what My Downloads later lists can never differ (BUG-003). It is taken just before
            // the hand-off to SMTP - the mail's own Date header is stamped at the start of the send - not after it
            // returns, so a slow mail server cannot push it a few seconds (a minute, at a boundary) past the time
            // the mail client shows. If the send throws, no row is written and no response carries this time.
            // Microseconds, which is what the database keeps, so the response and the stored row are the same instant.
            LocalDateTime sentAt = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);

            // Always deliver via email — no direct browser download
            emailService.sendPayslipWithAttachment(toEmail, emp.getName(), month, year,
                    encrypted, pdfPasswordService.passwordHint(emp, scheme));

            // Audit log
            try {
                String ip = request != null ? request.getRemoteAddr() : "unknown";
                downloadLogRepository.save(
                    PayslipDownloadLog.builder()
                        .employeeId(employeeId)
                        .downloadedMonth(month)
                        .downloadedYear(year)
                        .downloadType("EMAIL")
                        .downloadedAt(sentAt)
                        .ipAddress(ip)
                        .purpose(purpose)
                        .emailCopySent(true)
                        .build());
            } catch (Exception e) {
                // The mail is gone, so the employee still gets their success screen - but a missing history row is
                // exactly the kind of mismatch they report, so it must show up in the server log.
                System.err.println("[PayslipController] payslip mailed to " + employeeId + " but the download-history row "
                        + "could not be saved: " + e.getMessage());
            }

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Payslip sent to " + toEmail,
                    "sentTo", toEmail,
                    "sentAt", toInstantString(sentAt, ZoneId.systemDefault())));

        } catch (Exception e) {
            System.err.println("[PayslipController] Email delivery failed: " + e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("success", false, "message", "Could not send email: " + e.getMessage()));
        }
    }

    // ── Preview payslip data as JSON ─────────────────────────────────────────

    @com.ofps.security.LeaverMayUse
    @GetMapping("/payslip/{employeeId}/{month}/{year}")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<?> getPayslipPreview(
            @PathVariable String employeeId,
            @PathVariable String month,
            @PathVariable int year,
            Principal principal) {

        // Access enforced by @PreAuthorize (self, or HR/ADMIN for support flows).
        return findPayslipForPeriod(employeeId, month, year)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    // ── Download history for the logged-in employee ───────────────────────────

    @com.ofps.security.LeaverMayUse
    @GetMapping("/payslip-downloads")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<?> getDownloadHistory(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.notFound().build();

        ZoneId zone = ZoneId.systemDefault();
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (PayslipDownloadLog l : downloadLogRepository
                .findByEmployeeIdOrderByDownloadedAtDesc(employee.getEmployeeId())) {
            if (!isOwnRequest(l)) continue;
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", l.getId());
            row.put("employeeId", l.getEmployeeId());
            row.put("downloadedMonth", l.getDownloadedMonth());
            row.put("downloadedYear", l.getDownloadedYear());
            row.put("downloadType", l.getDownloadType());
            row.put("downloadedAt", toInstantString(l.getDownloadedAt(), zone));
            row.put("purpose", l.getPurpose());
            row.put("emailCopySent", l.getEmailCopySent());
            rows.add(row);
        }
        return ResponseEntity.ok(Map.of("downloads", rows));
    }

    /**
     * What "My Downloads" lists: the payslips the employee asked to have emailed to them. Rows HR/Admin created under the
     * employee's id - a bulk send ({@code hr_bulk_send}) or a PDF preview (SINGLE/RANGE) - are HR's actions with HR's
     * times; listed next to the employee's own request they read as a time mismatch (BUG-003). They stay in the table
     * and in the audit trail.
     */
    static boolean isOwnRequest(PayslipDownloadLog l) {
        return PayslipDownloadLog.TYPE_EMAIL.equals(l.getDownloadType())
                && !PayslipDownloadLog.PURPOSE_HR_BULK_SEND.equals(l.getPurpose());
    }

    /** Server-local {@code LocalDateTime} -> ISO-8601 instant ("...Z"). The column has no zone,
     *  and serialised as-is the browser reads "2026-09-24T10:05:00" as ITS OWN local time, so
     *  every timestamp was shifted by the server/browser offset (BUG-003). An explicit-zone
     *  string lets the browser convert correctly whatever zone the server runs in. */
    static String toInstantString(LocalDateTime t, ZoneId zone) {
        return t == null ? null : t.atZone(zone).toInstant().toString();
    }
}
