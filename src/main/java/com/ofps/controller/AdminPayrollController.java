package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.model.AttendancePeriod;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollAuditLog;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.service.BankFileService;
import com.ofps.service.PayPeriodCalculator;
import com.ofps.service.PayrollPreflightService;
import com.ofps.service.PayrollService;
import com.ofps.service.SalaryAnomalyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.Month;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/payroll")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class AdminPayrollController {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private PayrollRunRepository payrollRunRepository;
    @Autowired private PayrollService payrollService;
    @Autowired private PayPeriodCalculator payPeriodCalculator;
    @Autowired private AttendancePeriodRepository attendancePeriodRepository;
    @Autowired private BankFileService bankFileService;
    @Autowired private SalaryAnomalyService salaryAnomalyService;
    @Autowired private PayrollPreflightService preflightService;
    @Autowired private PayslipRepository payslipRepository;
    @Autowired private PayrollAuditLogRepository auditLogRepository;
    @Autowired private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;

    // ────────────────────────────────────────────────────────────────────────
    // POST /api/admin/payroll/process
    // ────────────────────────────────────────────────────────────────────────
    @PostMapping("/process")
    public ResponseEntity<?> processPayroll(
            @RequestBody Map<String, Object> request,
            Principal principal) {

        // ── Parse request ────────────────────────────────────────────────────
        String monthName = (String) request.get("month");
        if (monthName == null || monthName.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "month is required"));
        }

        int year;
        try {
            year = Integer.parseInt(request.get("year").toString());
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "year must be a valid integer"));
        }

        int monthNumber;
        try {
            monthNumber = Month.valueOf(monthName.toUpperCase()).getValue();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(
                    Map.of("error", "Invalid month name: " + monthName));
        }

        // ── PAYROLL GUARD: Attendance must be APPROVED ───────────────────────
        Optional<AttendancePeriod> periodOpt =
                attendancePeriodRepository.findByPayMonthAndPayYear(monthName, year);

        if (periodOpt.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Attendance for " + monthName + " " + year + " not approved. " +
                             "HR must sync and approve attendance before payroll runs.",
                    "attendanceStatus", "NOT_FOUND",
                    "action", "Go to HR → Attendance → Sync & Approve"
            ));
        }

        AttendancePeriod period = periodOpt.get();
        if (!"APPROVED".equals(period.getStatus()) && !"LOCKED".equals(period.getStatus())) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Attendance for " + monthName + " " + year + " not approved. " +
                             "HR must approve attendance before payroll runs.",
                    "attendanceStatus", period.getStatus(),
                    "action", "Go to HR → Attendance → Review & Approve"
            ));
        }

        // ── Prevent duplicate processing (also blocks re-processing a LOCKED run) ──
        // Found 2026-08-21: this only checked the two literal strings "PAID" and
        // "COMPUTED", silently letting a call through for MANAGER_REVIEW, APPROVED, or
        // PAYMENT_INITIATED — the three FSM states between them. This legacy endpoint
        // has zero live frontend callers today, but nothing at the HTTP layer stopped a
        // direct call from regressing a manager-approved or payment-initiated run back
        // to COMPUTED (and overwriting its totals/processedBy) with no audit trail —
        // /void is the only path in this controller that writes to payroll_audit_log.
        // Now blocks anything at or past COMPUTED, matching every other stage of the
        // real FSM's "don't recompute a run that's moved on" rule.
        // Pay months go in order here too: this endpoint computes a month straight to COMPUTED, so it must not be a way round
        // the run's own rule that an earlier unpaid month holds the later ones back.
        java.time.YearMonth thisMonth = java.time.YearMonth.of(year, monthNumber);
        List<PayrollRun> everyRun = payrollRunRepository.findAll();
        Optional<java.time.YearMonth> owedFirst = com.ofps.service.PayrollMonthOrder.firstOwedBefore(thisMonth, everyRun);
        if (owedFirst.isPresent()) {
            return ResponseEntity.status(409).body(Map.of(
                    "error", com.ofps.service.PayrollMonthOrder.blockedMessage(thisMonth, owedFirst.get(), everyRun, "can't be processed")));
        }

        Optional<PayrollRun> existingRun = payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(monthName, year);
        if (existingRun.isPresent()) {
            PayrollRun run = existingRun.get();
            PayrollRunStatus existingStatus = run.getStatus();
            if (existingStatus == PayrollRunStatus.PAID) {
                return ResponseEntity.badRequest().body(Map.of(
                        "error", "Payroll for " + monthName + " " + year + " is LOCKED and cannot be re-processed. " +
                                 "A locked payroll is final. Contact a system administrator to void and restart.",
                        "status", "LOCKED"
                ));
            }
            if (existingStatus != null && existingStatus.ordinal() >= PayrollRunStatus.COMPUTED.ordinal()) {
                return ResponseEntity.badRequest().body(Map.of(
                        "error", "Payroll for " + monthName + " " + year + " has already been processed (status: "
                                 + existingStatus + "). Void this run first if you need to re-compute.",
                        "status", existingStatus.name(),
                        "processedBy", run.getProcessedBy() != null ? run.getProcessedBy() : "unknown",
                        "processedAt", run.getProcessedAt() != null ? com.ofps.common.ApiTime.instant(run.getProcessedAt()) : ""
                ));
            }
        }

        // ── Determine employee scope ─────────────────────────────────────────
        List<String> requestedIds = null;
        if (request.containsKey("employeeIds") && request.get("employeeIds") instanceof List) {
            @SuppressWarnings("unchecked")
            List<String> ids = (List<String>) request.get("employeeIds");
            if (!ids.isEmpty()) requestedIds = ids;
        }

        List<Employee> employees;
        if (requestedIds != null) {
            employees = new ArrayList<>();
            for (String empId : requestedIds) {
                employeeRepository.findByEmployeeId(empId).ifPresent(employees::add);
            }
        } else {
            employees = employeeRepository.findAll();
        }

        // "Inactive" is never a real Employee.status value (7 real values exist — see
        // com.ofps.common.EmployeeStatuses), so this filter excluded no one by status,
        // and it never checked isDeleted either — a soft-deleted or Terminated employee
        // still got processed. Same bug class as QA bugs RUN-005/RUN-009 already fixed in
        // StubAttendanceProvider; this file never got the same fix. Fixed 2026-08-21.
        // The roster's own test (not in the Draft Box, employed during this month's cycle: a later joiner gets no payslip for
        // it), so someone who left part-way through the cycle is processed for the days they worked, as everywhere else.
        employees = employees.stream()
                .filter(e -> com.ofps.common.ActiveRoster.onRoster(e,
                        PayPeriodCalculator.cycleStartOf(monthNumber, year), PayPeriodCalculator.cycleEndOf(monthNumber, year)))
                .toList();

        if (employees.isEmpty()) {
            return ResponseEntity.badRequest().body(
                    Map.of("error", "No active employees found to process."));
        }

        // ── Pay period info from PayPeriodCalculator ─────────────────────────
        int workingDays = payPeriodCalculator.getWorkingDaysInPeriod(monthNumber, year);
        LocalDate salaryDay = payPeriodCalculator.getSalaryDay(monthNumber, year);
        String periodLabel = payPeriodCalculator.getPayPeriodLabel(monthNumber, year);

        // ── Process each employee ─────────────────────────────────────────────
        int processed = 0, failed = 0;
        List<String> failedEmployees = new ArrayList<>();
        double totalGross = 0, totalDeductions = 0, totalNet = 0;

        for (Employee emp : employees) {
            try {
                // PayrollService now fetches attendance internally via PayPeriodCalculator
                Payslip payslip = payrollService.generatePayslipForEmployee(
                        emp.getEmployeeId(), monthName, year, workingDays, 0);

                totalGross       += Money.dbl(payslip.getGrossSalary());
                totalDeductions  += Money.dbl(payslip.getTotalDeductions());
                totalNet         += Money.dbl(payslip.getNetSalary());
                processed++;
            } catch (Exception e) {
                failed++;
                failedEmployees.add(emp.getEmployeeId() + " (" + e.getMessage() + ")");
            }
        }

        // ── Lock the attendance period ────────────────────────────────────────
        period.setStatus("LOCKED");
        attendancePeriodRepository.save(period);

        // ── Persist PayrollRun ────────────────────────────────────────────────
        PayrollRun run = existingRun.orElse(new PayrollRun());
        run.setMonth(monthName);
        run.setYear(year);
        run.setTotalEmployees(processed);
        run.setTotalGrossPay(Money.of(BigDecimal.valueOf(Math.round(totalGross * 100.0) / 100.0)));
        run.setTotalDeductions(Money.of(BigDecimal.valueOf(Math.round(totalDeductions * 100.0) / 100.0)));
        run.setTotalNetPay(Money.of(BigDecimal.valueOf(Math.round(totalNet * 100.0) / 100.0)));
        run.setStatus(PayrollRunStatus.COMPUTED);
        run.setProcessedBy(principal != null ? principal.getName() : "admin");
        run.setProcessedAt(LocalDateTime.now());
        payrollRunRepository.save(run);

        // ── Response ──────────────────────────────────────────────────────────
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("month", monthName);
        response.put("year", year);
        response.put("processed", processed);
        response.put("failed", failed);
        response.put("failedEmployees", failedEmployees);
        response.put("totalGrossPay", run.getTotalGrossPay());
        response.put("totalDeductions", run.getTotalDeductions());
        response.put("totalNetPay", run.getTotalNetPay());
        response.put("processedBy", run.getProcessedBy());
        response.put("processedAt", com.ofps.common.ApiTime.instant(run.getProcessedAt()));
        response.put("salaryDay", salaryDay.toString());
        response.put("periodLabel", periodLabel);
        response.put("workingDays", workingDays);

        return ResponseEntity.ok(response);
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/runs
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/runs")
    public ResponseEntity<List<PayrollRun>> getPayrollRuns() {
        List<PayrollRun> runs = payrollRunRepository.findAll();
        runs.sort((a, b) -> {
            int yearCmp = Integer.compare(b.getYear(), a.getYear());
            if (yearCmp != 0) return yearCmp;
            try {
                int aMonth = Month.valueOf(a.getMonth().toUpperCase()).getValue();
                int bMonth = Month.valueOf(b.getMonth().toUpperCase()).getValue();
                return Integer.compare(bMonth, aMonth);
            } catch (Exception e) { return 0; }
        });
        return ResponseEntity.ok(runs);
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/run-status
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/run-status")
    public ResponseEntity<Map<String, Object>> getRunStatus(
            @RequestParam String month,
            @RequestParam Integer year) {

        Optional<PayrollRun> run = payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(month, year);
        Map<String, Object> result = new LinkedHashMap<>();

        // Also check attendance approval status
        Optional<AttendancePeriod> period =
                attendancePeriodRepository.findByPayMonthAndPayYear(month, year);

        int monthNumber = Month.valueOf(month.toUpperCase()).getValue();
        result.put("workingDays", payPeriodCalculator.getWorkingDaysInPeriod(monthNumber, year));
        result.put("salaryDay", payPeriodCalculator.getSalaryDay(monthNumber, year).toString());
        result.put("periodLabel", payPeriodCalculator.getPayPeriodLabel(monthNumber, year));
        result.put("daysUntilSalary", payPeriodCalculator.getDaysUntilSalary(monthNumber, year));

        // attendance_periods is the LEGACY per-month tracking table — the current
        // 8-step wizard (PayrollRun/PayrollAttendanceRecord) never writes to it, so
        // a run processed through the wizard always showed "NOT_FOUND" here even
        // with attendance genuinely locked (QA: run PAID with real totals, but this
        // bar said "Attendance: NOT_FOUND"). Fall back to the FSM run's own status
        // once it has reached ATTENDANCE_LOCKED or later.
        boolean fsmLocked = run.isPresent()
                && run.get().getStatus().ordinal() >= PayrollRunStatus.ATTENDANCE_LOCKED.ordinal();
        result.put("attendanceStatus",
                period.map(AttendancePeriod::getStatus)
                        .orElse(fsmLocked ? "LOCKED" : "NOT_FOUND"));
        result.put("attendanceApproved",
                period.map(p -> "APPROVED".equals(p.getStatus())
                        || "LOCKED".equals(p.getStatus())).orElse(fsmLocked));

        if (run.isPresent()) {
            result.put("exists", true);
            result.put("runId", run.get().getId().toString());
            result.put("status", run.get().getStatus().name());
            result.put("processedBy", run.get().getProcessedBy());
            result.put("processedAt", com.ofps.common.ApiTime.instant(run.get().getProcessedAt()));
            result.put("totalNetPay", run.get().getTotalNetPay());
            result.put("totalGrossPay", run.get().getTotalGrossPay());
            result.put("totalEmployees", run.get().getTotalEmployees());
        } else {
            result.put("exists", false);
            result.put("status", "DRAFT");
        }

        return ResponseEntity.ok(result);
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/calendar?year=2026
    // Returns all 12 months with pay period, working days, salary day
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/calendar")
    public ResponseEntity<List<Map<String, Object>>> getPayrollCalendar(
            @RequestParam(defaultValue = "0") int year) {

        if (year <= 0) year = java.time.LocalDate.now().getYear();

        List<Map<String, Object>> calendar = new ArrayList<>();
        String[] months = {"January","February","March","April","May","June",
                           "July","August","September","October","November","December"};

        for (int m = 1; m <= 12; m++) {
            Map<String, Object> item = new LinkedHashMap<>();
            String monthName = months[m - 1];
            item.put("payMonth", monthName);
            item.put("payYear", year);
            item.put("periodLabel", payPeriodCalculator.getPayPeriodLabel(m, year));
            item.put("periodStart", payPeriodCalculator.getPayPeriodStart(m, year).toString());
            item.put("periodEnd", payPeriodCalculator.getPayPeriodEnd(m, year).toString());
            item.put("workingDays", payPeriodCalculator.getWorkingDaysInPeriod(m, year));
            LocalDate salDay = payPeriodCalculator.getSalaryDay(m, year);
            item.put("salaryDay", salDay.toString());
            item.put("salaryDayFormatted",
                    salDay.format(java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy", java.util.Locale.ENGLISH)) +
                    " (" + payPeriodCalculator.getDayOfWeekName(salDay) + ")");
            item.put("daysUntilSalary", payPeriodCalculator.getDaysUntilSalary(m, year));

            Optional<AttendancePeriod> period =
                    attendancePeriodRepository.findByPayMonthAndPayYear(monthName, year);
            item.put("attendanceStatus",
                    period.map(AttendancePeriod::getStatus).orElse("NOT_SYNCED"));

            Optional<PayrollRun> run = payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(monthName, year);
            item.put("payrollStatus", run.map(r -> r.getStatus().name()).orElse("PENDING"));

            calendar.add(item);
        }
        return ResponseEntity.ok(calendar);
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/bank-validate?month=March&year=2026
    // ────────────────────────────────────────────────────────────────────────
    // Resolve the workflow run for a month/year (latest, and only once computed):
    // when one exists, its REGISTER is the source of truth for bank payouts —
    // the legacy payslip-based file remains only for pre-workflow historical months.
    private java.util.Optional<com.ofps.model.PayrollRun> registerRunFor(String month, int year) {
        return payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(month, year)
                .filter(r -> r.getStatus().ordinal() >= com.ofps.model.PayrollRunStatus.COMPUTED.ordinal());
    }

    @GetMapping("/bank-validate")
    public ResponseEntity<Map<String, Object>> validateBankDetails(
            @RequestParam String month,
            @RequestParam int year) {

        List<String> errors = registerRunFor(month, year)
                .map(r -> bankFileService.validateBankDetailsForRun(r.getId()))
                .orElseGet(() -> bankFileService.validateBankDetails(month, year));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("valid", errors.isEmpty());
        result.put("errors", errors);
        return ResponseEntity.ok(result);
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/bank-file/download?month=March&year=2026
    // Delegates to the run-scoped register when a workflow run exists for the
    // period (net payable = netPay); legacy payslip path otherwise.
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/bank-file/download")
    public ResponseEntity<byte[]> downloadBankFile(
            @RequestParam String month,
            @RequestParam int year) {

        try {
            java.util.Optional<com.ofps.model.PayrollRun> run = registerRunFor(month, year);
            byte[] excel = run.isPresent()
                    ? bankFileService.generateBankTransferExcelForRun(run.get().getId())
                    : bankFileService.generateBankTransferExcel(month, year);
            String filename = "BankTransfer_" + month + "_" + year + ".xlsx";
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(excel);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/anomalies?month=January&year=2026
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/anomalies")
    public ResponseEntity<Map<String, Object>> getAnomalies(
            @RequestParam String month,
            @RequestParam int year) {
        return ResponseEntity.ok(salaryAnomalyService.fetchAnomalies(month, year));
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/preflight?month=January&year=2026
    // Phase 0 pre-run checks — call before showing Process button
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/preflight")
    public ResponseEntity<Map<String, Object>> runPreflight(
            @RequestParam String month,
            @RequestParam int year) {
        return ResponseEntity.ok(preflightService.runPreflight(month, year));
    }

    // ────────────────────────────────────────────────────────────────────────
    // POST /api/admin/payroll/void/{runId}
    // Void a PROCESSED run — deletes payslips, resets to DRAFT.
    // Only allowed on PROCESSED (not LOCKED — locked is final).
    // ────────────────────────────────────────────────────────────────────────
    @PostMapping("/void/{runId}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> voidRun(
            @PathVariable UUID runId,
            @RequestBody(required = false) Map<String, String> body,
            Principal principal) {

        String adminUser = principal != null ? principal.getName() : "admin";
        String reason = (body != null) ? body.getOrDefault("reason", "No reason provided") : "No reason provided";

        Optional<PayrollRun> runOpt = payrollRunRepository.findById(runId);
        if (runOpt.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "PayrollRun not found: " + runId));
        }
        PayrollRun run = runOpt.get();

        if (run.getStatus() == PayrollRunStatus.PAID) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Cannot void a PAID payroll run. A paid run is final and immutable — corrections go out as arrears next cycle.",
                    "month", run.getMonth(), "year", run.getYear()
            ));
        }
        if (run.getStatus() == PayrollRunStatus.DRAFT) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Payroll is already in DRAFT state — nothing to void.",
                    "month", run.getMonth(), "year", run.getYear()
            ));
        }

        // Delete all payslips for this period
        List<Payslip> payslips = payslipRepository.findByMonthAndYear(run.getMonth(), run.getYear());
        payslipRepository.deleteAll(payslips);

        // Reset run to DRAFT
        run.setStatus(PayrollRunStatus.DRAFT);
        run.setProcessedBy(null);
        run.setProcessedAt(null);
        payrollRunRepository.save(run);

        // Write audit log
        auditLogRepository.save(PayrollAuditLog.builder()
                .runId(run.getId())
                .action("VOIDED")
                .performedBy(adminUser)
                .performedAt(LocalDateTime.now())
                .remarks("Payroll voided. Reason: " + reason +
                        ". " + payslips.size() + " payslips deleted.")
                .build());

        return ResponseEntity.ok(Map.of(
                "success", true,
                "message", "Payroll for " + run.getMonth() + " " + run.getYear() + " has been voided. " +
                           payslips.size() + " payslip(s) deleted. Run is back to DRAFT.",
                "month", run.getMonth(),
                "year", run.getYear(),
                "payslipsDeleted", payslips.size(),
                "voidedBy", adminUser
        ));
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/audit-log/{runId}
    // Returns the audit trail for a specific payroll run
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/audit-log/{runId}")
    public ResponseEntity<?> getAuditLog(@PathVariable UUID runId) {
        return ResponseEntity.ok(auditLogRepository.findByRunIdOrderByPerformedAtDesc(runId));
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/salary-comparison?month=May&year=2026
    // Compares each employee's current payslip with past 3 months.
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/salary-comparison")
    public ResponseEntity<?> getSalaryComparison(
            @RequestParam String month,
            @RequestParam int year) {

        int monthNum;
        try {
            monthNum = Month.valueOf(month.toUpperCase()).getValue();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid month: " + month));
        }

        PayrollRun run = payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(month, year).orElse(null);
        Set<String> inRun = run == null ? Set.of() : payrollRecordRepository.findByRunId(run.getId()).stream()
                .map(com.ofps.model.PayrollRecord::getEmployeeId).filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Set<String> withPayslip = payslipRepository.findByMonthAndYear(month, year).stream()
                .map(Payslip::getEmployeeId).filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        List<Employee> employees = monthPeople(run, inRun, withPayslip, monthNum, year);

        // Build past 3 months list: [{month, year}, ...]
        List<int[]> pastMonths = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            int m = monthNum - i;
            int y = year;
            if (m <= 0) { m += 12; y--; }
            pastMonths.add(new int[]{m, y});
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Employee emp : employees) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId", emp.getEmployeeId());
            row.put("name", emp.getName() != null ? emp.getName() : "");
            row.put("department", emp.getDepartment() != null ? emp.getDepartment() : "");

            Optional<Payslip> curr = payslipRepository.findByEmployeeIdAndMonthAndYear(
                    emp.getEmployeeId(), month, year);
            row.put("current", curr.map(this::buildSlipSummary).orElse(null));

            List<Map<String, Object>> history = new ArrayList<>();
            for (int[] myr : pastMonths) {
                String mName = Month.of(myr[0]).getDisplayName(
                        java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH);
                Optional<Payslip> h = payslipRepository.findByEmployeeIdAndMonthAndYear(
                        emp.getEmployeeId(), mName, myr[1]);
                h.ifPresent(p -> history.add(buildSlipSummary(p)));
            }
            row.put("history", history);
            result.add(row);
        }
        return ResponseEntity.ok(result);
    }

    /** Whom a screen about this pay month lists ({@link com.ofps.common.ActiveRoster#forMonth}). */
    private List<Employee> monthPeople(PayrollRun run, Set<String> inRun, Set<String> withPayslip, int month, int year) {
        Set<String> paid = new HashSet<>(inRun);
        paid.addAll(withPayslip);
        return com.ofps.common.ActiveRoster.forMonth(employeeRepository.findAll(), paid,
                com.ofps.common.ActiveRoster.isClosed(run),
                PayPeriodCalculator.cycleStartOf(month, year), PayPeriodCalculator.cycleEndOf(month, year));
    }

    private Map<String, Object> buildSlipSummary(Payslip p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("month", p.getMonth());
        m.put("year", p.getYear());
        m.put("grossSalary", p.getGrossSalary());
        m.put("totalDeductions", p.getTotalDeductions());
        m.put("netSalary", p.getNetSalary());
        m.put("lopDays", p.getLopDays());
        m.put("workingDays", p.getWorkingDays());
        m.put("lop", p.getLop());
        m.put("status", p.getStatus());
        return m;
    }

    // ────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/payslip-status?month=May&year=2026
    // Per-employee payslip generation status for the wizard final-check step.
    // ────────────────────────────────────────────────────────────────────────
    @GetMapping("/payslip-status")
    public ResponseEntity<?> getPayslipStatus(
            @RequestParam String month,
            @RequestParam int year) {

        // Primary source is the run's COMPUTED register (payroll_records) so the table
        // reflects the run as soon as it is processed — independent of payslip-PDF
        // generation. Legacy payslips are a fallback for months computed the old way.
        PayrollRun run = payrollRunRepository
                .findFirstByMonthAndYearOrderByCreatedAtDesc(month, year).orElse(null);
        Map<String, com.ofps.model.PayrollRecord> recordMap = new HashMap<>();
        if (run != null) {
            for (com.ofps.model.PayrollRecord r : payrollRecordRepository.findByRunId(run.getId())) {
                if (r.getEmployeeId() != null) recordMap.put(r.getEmployeeId(), r);
            }
        }

        List<Payslip> payslips = payslipRepository.findByMonthAndYear(month, year);
        Map<String, Payslip> payslipMap = new HashMap<>();
        for (Payslip p : payslips) {
            if (p.getEmployeeId() != null) payslipMap.put(p.getEmployeeId(), p);
        }

        // Salary counts as paid only once the run says so: a month whose pay date has passed may still be owed.
        int monthNumber = Month.valueOf(month.toUpperCase()).getValue();
        java.time.LocalDate payDate = payPeriodCalculator.getSalaryDay(monthNumber, year);
        boolean payDateReached = !java.time.LocalDate.now().isBefore(payDate);
        boolean runPaid = run != null && "PAID".equals(run.getStatus().name());

        // This month's people only: a later joiner is not "pending" in an earlier month.
        List<Employee> employees = monthPeople(run, recordMap.keySet(), payslipMap.keySet(), monthNumber, year);

        List<Map<String, Object>> list = new ArrayList<>();
        int generated = 0;
        for (Employee emp : employees) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("employeeId", emp.getEmployeeId());
            item.put("name", emp.getName() != null ? emp.getName() : "");
            item.put("department", emp.getDepartment() != null ? emp.getDepartment() : "");

            com.ofps.model.PayrollRecord rec = recordMap.get(emp.getEmployeeId());
            Payslip p = payslipMap.get(emp.getEmployeeId());
            boolean processed = rec != null || p != null;

            item.put("inRun", rec != null);   // has a computed record in the run → can be mailed from the run
            if (rec != null) {
                item.put("generated", true);
                item.put("grossPay", rec.getGrossEarnings());
                item.put("netPay", rec.getNetPay());
                item.put("lopDays", rec.getLopDays());
                item.put("status", rec.getStatus());
            } else if (p != null) {
                item.put("generated", true);
                item.put("grossPay", p.getGrossSalary());
                item.put("netPay", p.getNetSalary());
                item.put("lopDays", p.getLopDays());
                item.put("status", p.getStatus());
            } else {
                item.put("generated", false);
            }

            // PENDING until the pay date, then PAID; nothing for un-processed employees.
            item.put("paymentStatus",
                    !processed ? "NOT_PROCESSED"
                    : runPaid ? "PAID"
                    : "PENDING");

            if (processed) generated++;
            list.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("employees", list);
        result.put("generated", generated);
        result.put("total", employees.size());
        result.put("allGenerated", generated == employees.size() && !employees.isEmpty());
        result.put("payDate", payDate.toString());
        result.put("payDateReached", payDateReached);
        return ResponseEntity.ok(result);
    }
}
