package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayslipDownloadLog;
import com.ofps.repository.CompanyPayrollSettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipDownloadLogRepository;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.service.AttendanceSyncService;
import com.ofps.service.EmailService;
import com.ofps.service.PayslipPdfService;
import com.ofps.service.PdfPasswordService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/hr")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class HRController {

    @Autowired
    private com.ofps.service.EmployeeAttendanceDaysService attendanceDaysService;

    @Autowired
    private com.ofps.service.AttendanceRegisterService attendanceRegisterService;


    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private AttendanceSyncService attendanceSyncService;

    @Autowired
    private PayslipRepository payslipRepository;

    @Autowired
    private com.ofps.service.PayPeriodCalculator payPeriodCalculator;

    @Autowired
    private PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;

    @Autowired
    private PayrollRunRepository payrollRunRepository;

    @Autowired
    private PayslipPdfService payslipPdfService;

    @Autowired
    private EmailService emailService;

    @Autowired
    private PdfPasswordService pdfPasswordService;

    @Autowired
    private PayslipDownloadLogRepository payslipDownloadLogRepository;

    @Autowired
    private CompanyPayrollSettingsRepository companyPayrollSettingsRepository;

    @GetMapping("/attendance-sheet")
    public ResponseEntity<List<Map<String, Object>>> getAttendanceSheet(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {

        // Delegate to AttendanceSyncService which reads from attendance_records table
        // with fallback to employee list if no synced data exists
        List<Map<String, Object>> sheet = attendanceSyncService.getAttendanceSheet(date);

        return ResponseEntity.ok(sheet);
    }

    // ═══════════════════════════════════════════════════════════════════════
    //  PER-EMPLOYEE HISTORY — powers the HR employee profile tabs.
    //  HR is company-wide by design (no reporting-manager ownership check);
    //  access is gated by the class-level HR/ADMIN @PreAuthorize.
    // ═══════════════════════════════════════════════════════════════════════

    private Optional<Employee> resolveEmployee(String empId) {
        Optional<Employee> empOpt = employeeRepository.findByEmployeeId(empId);
        if (empOpt.isEmpty()) {
            try {
                Long id = Long.parseLong(empId);
                empOpt = employeeRepository.findById(id);
            } catch (NumberFormatException ignored) {}
        }
        return empOpt;
    }

    @Transactional(readOnly = true)
    @GetMapping("/employees/{empId}/attendance-history")
    public ResponseEntity<List<Map<String, Object>>> getEmployeeAttendanceHistory(
            @PathVariable String empId) {

        Optional<Employee> empOpt = resolveEmployee(empId);
        if (empOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Employee emp = empOpt.get();
        String actualEmpId = emp.getEmployeeId();

        List<Map<String, Object>> result = new ArrayList<>();

        // Two-tier, Locked-only chain — matches the identical fix already applied to
        // ManagerController.getEmployeeAttendanceHistory (found 2026-08-21 there). This
        // used to fall through a 5-tier cascade — PayrollAttendanceRecord unfiltered by
        // run lock status, two different AttendanceRecord shapes built on the retired
        // AttendanceCycle model (never populated by the live sync pipeline), a Payslip
        // fallback unfiltered by status, and finally a fabricated "22 present / 1 CL /
        // Approved" synthetic row set indistinguishable from real data — so an HR user
        // opening a brand-new employee's profile with zero real attendance on file saw
        // what looked like a normal, fully-approved 6-month history that never happened.
        // Now: real locked data, or an honest empty list.

        // 1. PayrollAttendanceRecord, but only for runs that have reached
        // ATTENDANCE_LOCKED or later — a still-DRAFT/under-review cycle is not final.
        List<PayrollAttendanceRecord> parRecs = payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse(actualEmpId);
        if (parRecs.isEmpty() && emp.getId() != null) {
            parRecs = payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse(String.valueOf(emp.getId()));
        }

        for (PayrollAttendanceRecord par : parRecs) {
            PayrollRun run = (par.getRunId() != null) ? payrollRunRepository.findById(par.getRunId()).orElse(null) : null;
            if (run == null || run.getStatus() == null
                    || run.getStatus().ordinal() < com.ofps.model.PayrollRunStatus.ATTENDANCE_LOCKED.ordinal()) {
                continue;
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month",       run.getMonth() != null ? run.getMonth() : "Latest Cycle");
            row.put("year",        run.getYear() != null ? run.getYear() : LocalDate.now().getYear());
            row.put("presentDays", par.getPresentDays() != null ? par.getPresentDays().doubleValue() : 0.0);
            row.put("absentDays",  par.getAbsentDays() != null ? par.getAbsentDays().doubleValue() : 0.0);
            row.put("lopDays",     par.getLopDays() != null ? par.getLopDays().doubleValue() : 0.0);
            row.put("clDays",      par.getLeaveDays() != null ? par.getLeaveDays().doubleValue() : 0.0);
            row.put("slDays",      0.0);
            row.put("elDays",      0.0);
            row.put("otHours",     0.0);
            row.put("status",      par.isAnomaly() ? "Anomaly" : "Synced");
            row.put("remarks",     par.getNotes() != null && !par.getNotes().isBlank() ? par.getNotes() : (par.getSyncSource() != null ? par.getSyncSource() + " sync" : "Admin Panel Synced Attendance"));
            result.add(row);
        }

        if (!result.isEmpty()) {
            return ResponseEntity.ok(result);
        }

        // 2. Locked payslips — same Locked-only contract used across the rest of the app.
        List<Payslip> payslips = payslipRepository.findByEmployeeIdAndStatusIn(actualEmpId, Payslip.EMPLOYEE_VISIBLE_STATUSES);
        if (payslips.isEmpty() && emp.getId() != null) {
            payslips = payslipRepository.findByEmployeeIdAndStatusIn(String.valueOf(emp.getId()), Payslip.EMPLOYEE_VISIBLE_STATUSES);
        }
        for (Payslip p : payslips) {
            int totalWork = p.getWorkingDays() != null ? p.getWorkingDays() : 22;
            double lop = p.getLopDays() != null ? p.getLopDays() : 0;
            // Seeded months keep the pay MONTH's length in workingDays (31), so 31 - 2 LOP read as "29 present" beside
            // 21 working days. Same cap as the employee and manager panels: present never exceeds the cycle's working days.
            double present = com.ofps.common.PayrollRecordAttendance.presentWithinWorkingDays(
                    Math.max(0, totalWork - lop), lop,
                    payPeriodCalculator != null ? payPeriodCalculator.workingDaysOf(p.getMonth(), p.getYear()) : 0);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month",       p.getMonth());
            row.put("year",        p.getYear());
            row.put("presentDays", present);
            // No "absentDays" (paid leave): a payslip has no paid-leave count, so it is unknown ("—" in the UI),
            // not a made-up 0 shown beside the LOP figure (BUG-008).
            row.put("lopDays",     lop);
            row.put("clDays",      0.0);
            row.put("slDays",      0.0);
            row.put("elDays",      0.0);
            row.put("otHours",     0.0);
            row.put("status",      "Locked");
            row.put("remarks",     "Payslip processed cycle");
            result.add(row);
        }

        return ResponseEntity.ok(result);
    }

    /**
     * One employee's attendance for one pay month, day by day - the same view the employee has, for HR (UI-HR attendance).
     * Real day rows where they were loaded; for a locked/paid month recorded as totals only, the calendar only when the totals leave no
     * choice about any day (no leave, no LOP). Otherwise {@code available:false} says the dates were not kept.
     */
    /**
     * The whole company for one pay month: a register (employees x cycle days) plus the exceptions list (every LOP / leave / half
     * day, and rows that need checking). Each row is the employee's own staff calendar, so nothing here is invented.
     */
    @GetMapping("/attendance-register")
    public ResponseEntity<?> getAttendanceRegister(@RequestParam Integer month, @RequestParam Integer year) {
        if (month < 1 || month > 12) return ResponseEntity.badRequest().body(Map.of("message", "month must be between 1 and 12"));
        return ResponseEntity.ok(attendanceRegisterService.build(month, year));
    }

    @GetMapping("/employees/{empId}/attendance-days")
    public ResponseEntity<?> getEmployeeAttendanceDays(@PathVariable String empId,
                                                       @RequestParam Integer month, @RequestParam Integer year) {
        Optional<Employee> empOpt = resolveEmployee(empId);
        if (empOpt.isEmpty()) return ResponseEntity.notFound().build();
        if (month < 1 || month > 12) return ResponseEntity.badRequest().body(Map.of("message", "month must be between 1 and 12"));
        return ResponseEntity.ok(attendanceDaysService.view(empOpt.get(), month, year, true));
    }

    @GetMapping("/employees/{empId}/payslips")
    public ResponseEntity<List<Map<String, Object>>> getEmployeePayslips(@PathVariable String empId) {

        Optional<Employee> empOpt = resolveEmployee(empId);
        if (empOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        String actualEmpId = empOpt.get().getEmployeeId();

        List<Payslip> payslips = payslipRepository.findByEmployeeId(actualEmpId)
                .stream()
                .sorted(Comparator.comparingInt((Payslip p) -> p.getYear() != null ? p.getYear() : 0)
                        .thenComparing(p -> {
                            try { return Month.valueOf(p.getMonth().toUpperCase()).getValue(); }
                            catch (Exception e) { return 0; }
                        }).reversed())
                .collect(Collectors.toList());

        List<Map<String, Object>> result = new ArrayList<>();
        for (Payslip ps : payslips) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id",               ps.getId());
            row.put("month",            ps.getMonth());
            row.put("year",             ps.getYear());
            row.put("basicSalary",      ps.getBasicSalary());
            row.put("hra",              ps.getHra());
            row.put("specialAllowance", ps.getSpecialAllowance());
            row.put("grossSalary",      ps.getGrossSalary());
            row.put("pf",               ps.getPf());
            row.put("esi",              ps.getEsi());
            row.put("professionalTax",  ps.getProfessionalTax());
            row.put("tds",              ps.getTds());
            row.put("lop",              ps.getLop());
            row.put("lopDays",          ps.getLopDays());
            row.put("totalDeductions",  ps.getTotalDeductions());
            row.put("netSalary",        ps.getNetSalary());
            row.put("workingDays",      ps.getWorkingDays());
            row.put("status",           ps.getStatus());
            row.put("payDate",          ps.getPayDate());
            row.put("taxRegime",        ps.getTaxRegime());
            result.add(row);
        }
        return ResponseEntity.ok(result);
    }

    // ═══════════════════════════════════════════════════════════════════════
    //  HR BULK PAYSLIP SEND
    //  POST /api/hr/payslip/send-bulk
    //  Body: { employeeIds: ["EMP-001", ...], month: "July", year: 2026 }
    //  HR/Admin can send payslips to a selected subset of employees.
    //  Each payslip is password-encrypted before sending (same scheme as
    //  PayslipDispatchService) and logged in payslip_download_log.
    // ═══════════════════════════════════════════════════════════════════════

    @PostMapping("/payslip/send-bulk")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> sendBulkPayslips(
            @RequestBody Map<String, Object> body) {

        List<String> employeeIds = (List<String>) body.getOrDefault("employeeIds", List.of());
        String month = (String) body.getOrDefault("month", "");
        int year;
        try {
            year = Integer.parseInt(body.getOrDefault("year", 0).toString());
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid year"));
        }

        if (employeeIds.isEmpty() || month.isBlank()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "employeeIds and month are required"));
        }

        String scheme = companyPayrollSettingsRepository.findFirstByOrderByIdAsc()
                .map(s -> s.getPayslipPasswordScheme())
                .orElse("PAN");

        List<Map<String, Object>> results = new ArrayList<>();
        int sent = 0, failed = 0;

        for (String empId : employeeIds) {
            Employee emp = employeeRepository.findByEmployeeId(empId).orElse(null);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId", empId);

            if (emp == null || emp.getEmail() == null || emp.getEmail().isBlank()) {
                row.put("status", "FAILED");
                row.put("reason", "Employee not found or no email on file");
                failed++;
                results.add(row);
                continue;
            }

            try {
                byte[] pdf       = payslipPdfService.generatePayslipPdf(empId, month, year);
                String password  = pdfPasswordService.resolvePassword(emp, scheme);
                byte[] encrypted = pdfPasswordService.encrypt(pdf, password);
                emailService.sendPayslipWithAttachment(
                        emp.getEmail(), emp.getName(), month, year,
                        encrypted, pdfPasswordService.passwordHint(emp, scheme));

                // Audit log
                try {
                    payslipDownloadLogRepository.save(
                        PayslipDownloadLog.builder()
                            .employeeId(empId)
                            .downloadedMonth(month)
                            .downloadedYear(year)
                            .downloadType(PayslipDownloadLog.TYPE_EMAIL)
                            .downloadedAt(LocalDateTime.now())
                            .purpose(PayslipDownloadLog.PURPOSE_HR_BULK_SEND)
                            .emailCopySent(true)
                            .build());
                } catch (Exception ignored) {}

                row.put("status", "SENT");
                row.put("sentTo", emp.getEmail());
                row.put("name",   emp.getName());
                sent++;
            } catch (Exception ex) {
                row.put("status", "FAILED");
                row.put("reason", ex.getMessage());
                failed++;
            }
            results.add(row);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("total",   employeeIds.size());
        resp.put("sent",    sent);
        resp.put("failed",  failed);
        resp.put("month",   month);
        resp.put("year",    year);
        resp.put("results", results);
        return ResponseEntity.ok(resp);
    }
}
