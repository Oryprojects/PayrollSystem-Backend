package com.ofps.controller;

import com.ofps.dto.TaxCalculationResult;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.TaxDeclaration;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.PayrollService;
import com.ofps.service.PayPeriodCalculator;
import com.ofps.service.TaxCalculationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import com.ofps.common.Money;
import java.math.BigDecimal;
import java.security.Principal;
import java.time.LocalDate;
import java.time.Month;
import java.util.*;

@RestController
@RequestMapping("/api/employee")
@PreAuthorize("isAuthenticated()")
public class EmployeePanelController {

    /**
     * How the dashboard prints a calendar date, e.g. "30 Nov 2026". Lower-case {@code yyyy} is the calendar year.
     * Upper-case {@code YYYY} is the week-based year, which rolls over early: 31 Dec 2026 belongs to week 1 of 2027,
     * so the "Next Salary Day" card used to read "31 Dec 2027" while the "38 days to go" beside it was right.
     */
    private static final java.time.format.DateTimeFormatter DISPLAY_DATE =
            java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

    static String formatSalaryDay(LocalDate day) {
        return day.format(DISPLAY_DATE);
    }

    /** The pay months payroll has not been paid for although their pay day has passed, oldest first (see {@link com.ofps.service.PendingPayMonths}). */
    private List<java.time.YearMonth> pendingMonths(LocalDate today) {
        Set<java.time.YearMonth> paid = new HashSet<>();
        for (PayrollRun run : payrollRunRepository.findAll()) {
            if (run.getStatus() != PayrollRunStatus.PAID || run.getYear() == null || run.getMonth() == null) continue;
            int month = monthOf(run.getMonth());
            if (month > 0) paid.add(java.time.YearMonth.of(run.getYear(), month));
        }
        return com.ofps.service.PendingPayMonths.of(paid, today, m -> payPeriodCalculator.getSalaryDay(m.getMonthValue(), m.getYear()));
    }

    /** A run's month as 1..12 from its name ("SEP", "September"); 0 when it is neither. */
    static int monthOf(String name) {
        String s = name == null ? "" : name.trim().toUpperCase(Locale.ENGLISH);
        for (Month m : Month.values()) {
            if (m.name().equals(s) || (s.length() == 3 && m.name().startsWith(s))) return m.getValue();
        }
        return 0;
    }

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private PayslipRepository payslipRepository;

    @Autowired
    private PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;

    @Autowired
    private PayrollRunRepository payrollRunRepository;

    @Autowired
    private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;

    @Autowired
    private PayrollService payrollService;

    @Autowired
    private PayPeriodCalculator payPeriodCalculator;

    @Autowired
    private com.ofps.service.EmployeeAttendanceDaysService attendanceDaysService;

    @Autowired
    private TaxCalculationService taxCalculationService;

    @Autowired
    private TaxDeclarationRepository taxDeclarationRepository;

    @Autowired
    private com.ofps.service.EmployeePayNews payNews;

    private Employee getEmployeeFromPrincipal(Principal principal) {
        if (principal == null) return null;
        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) return null;
        return employeeRepository.findByEmail(user.getEmail()).orElse(null);
    }

    @GetMapping("/dashboard/stats")
    public ResponseEntity<?> getDashboardStats(Principal principal) {
        Employee employee = getEmployeeFromPrincipal(principal);
        if (employee == null) {
            // 404 — authenticated but no employee profile yet (system accounts, new users)
            // Do NOT use 401 here: that triggers the frontend's token-clearing interceptor
            return ResponseEntity.status(404).body("Employee profile not found");
        }

        Map<String, Object> stats = new HashMap<>();
        stats.put("employeeName", employee.getName());
        stats.put("employeeId", employee.getEmployeeId());
        stats.put("designation", employee.getRole());
        stats.put("department", employee.getDepartment());
        
        // the gross of the latest payslip: an approved raise is shown from the payslip that brings it (2026-12-10)
        double grossSalary = Money.dbl(payNews.monthlyGrossShown(employee));
        stats.put("grossSalary", grossSalary);

        // Fetch recent payslips — LOCKED ONLY. Found 2026-08-21: this used to query every
        // status, contradicting the documented self-service contract stated in three
        // places (PayrollComputationController, PayrollPayslipBatchService,
        // PayrollFinalizeService — "employee self-service shows ONLY Locked payslips").
        // A run reaches "Generated" status at wizard step 7 (APPROVED), well before
        // PAYMENT_INITIATED/PAID — an employee could see next month's Net Pay before
        // payment was even confirmed, and generateForRun is documented idempotent, so an
        // unlocked snapshot isn't even guaranteed final. The one implementation that DID
        // filter correctly (EmployeeSelfServiceController.getDashboard) has no frontend
        // caller — this is the live endpoint the real Dashboard uses.
        List<Payslip> allPayslips = payslipRepository.findByEmployeeIdAndStatusIn(employee.getEmployeeId(), Payslip.EMPLOYEE_VISIBLE_STATUSES);
        allPayslips.sort((p1, p2) -> {
            int cmp = Integer.compare(p2.getYear(), p1.getYear());
            if (cmp == 0) {
                int m1 = Month.valueOf(p1.getMonth().toUpperCase()).getValue();
                int m2 = Month.valueOf(p2.getMonth().toUpperCase()).getValue();
                return Integer.compare(m2, m1);
            }
            return cmp;
        });

        List<Map<String, Object>> recentPayslips = new ArrayList<>();
        double netSalary = 0.0;

        if (!allPayslips.isEmpty()) {
            netSalary = Money.dbl(allPayslips.get(0).getNetSalary());
            for (int i = 0; i < Math.min(6, allPayslips.size()); i++) {
                Payslip p = allPayslips.get(i);
                Map<String, Object> slip = new HashMap<>();
                slip.put("month", p.getMonth());
                slip.put("year", p.getYear());
                slip.put("netSalary", p.getNetSalary());
                slip.put("grossSalary", p.getGrossSalary());
                slip.put("status", p.getStatus());
                recentPayslips.add(slip);
            }
        } else {
            // Estimate Net Salary (no payslips yet). Same fixed 40%/20% Basic/HRA split this
            // estimate has always used for PF/PT above — only the TDS piece changes here.
            // TDS now goes through the SAME regime-aware TaxCalculationService the real
            // payslip engine uses (PayrollService.computeCore), instead of the old
            // calculateMonthlyTDS() duplicate, which hardcoded Old-Regime slabs and ignored
            // the employee's actual declared regime (QA bug TAX-004).
            BigDecimal grossBD = Money.of(BigDecimal.valueOf(grossSalary));
            BigDecimal basic = Money.of(BigDecimal.valueOf(Math.round(grossSalary * 0.40)));
            BigDecimal hra   = Money.of(BigDecimal.valueOf(Math.round(grossSalary * 0.20)));
            BigDecimal pf = payrollService.isPfApplicable(employee)
                    ? payrollService.calculatePF(basic, Money.zero(), payrollService.isPfStatutoryCeilingEnabled())
                    : Money.zero();
            BigDecimal pt = payrollService.calculateProfessionalTax(grossBD);

            String regime = employee.getTaxRegime() != null ? employee.getTaxRegime() : "NEW_REGIME";
            LocalDate today = LocalDate.now();
            String financialYear = payrollService.getFinancialYear(today.getMonthValue(), today.getYear());
            TaxDeclaration declaration = taxDeclarationRepository
                    .findByEmployeeIdAndFinancialYear(employee.getEmployeeId(), financialYear)
                    .orElse(null);
            TaxCalculationResult taxResult = taxCalculationService.calculate(
                    grossSalary * 12, regime, declaration,
                    basic.doubleValue() * 12, hra.doubleValue() * 12);
            BigDecimal tds = Money.nearestRupee(taxResult.getMonthlyTds());

            netSalary = Money.dbl(payrollService.calculateNetSalary(
                    grossBD, Money.add(Money.add(pf, pt), tds)));
        }
        
        stats.put("netSalary", netSalary);
        stats.put("recentPayslips", recentPayslips);

        // Pay Period Info & Attendance Logic
        LocalDate now = LocalDate.now();
        int currentMonth = now.getMonthValue();
        int currentYear = now.getYear();
        
        int cutoffDom = payPeriodCalculator.getPayPeriodEnd(currentMonth, currentYear).getDayOfMonth();
        int[] payCycle = resolvePayCycle(now, cutoffDom);
        int payMonth = payCycle[0];
        int payYear = payCycle[1];

        LocalDate periodStart = payPeriodCalculator.getPayPeriodStart(payMonth, payYear);
        LocalDate periodEnd = payPeriodCalculator.getPayPeriodEnd(payMonth, payYear);
        
        Map<String, Object> periodInfo = new HashMap<>();
        // QA bug found 2026-08-21 (UAT, Final Phase): the dashboard's "Current Pay Period"
        // card labels itself with THIS period (periodLabel, above) but used to show
        // attendanceThisMonth's present/paid-leave counts unconditionally — attendanceThisMonth
        // is actually "the latest LOCKED cycle" (see the comment below), which on day one of
        // a brand-new period is still last month's fully-locked, fully-present data. The
        // result: a period that has just started, with nothing synced yet, showed a full
        // present-day count under its own label. Exposing the current period's own
        // month/year here lets the frontend only show attendanceThisMonth's figures when
        // they genuinely belong to THIS period, not silently borrow the prior one's.
        periodInfo.put("month", java.time.Month.of(payMonth).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH));
        periodInfo.put("year",  payYear);
        periodInfo.put("periodLabel", payPeriodCalculator.getPayPeriodLabel(payMonth, payYear));
        periodInfo.put("workingDaysInPeriod", payPeriodCalculator.getWorkingDaysInPeriod(payMonth, payYear));
        LocalDate salaryDay = payPeriodCalculator.getSalaryDay(payMonth, payYear);
        periodInfo.put("salaryDayFormatted", formatSalaryDay(salaryDay));
        periodInfo.put("daysUntilSalary", payPeriodCalculator.getDaysUntilSalary(payMonth, payYear));
        // When payroll is behind (no run paid for months whose pay day has passed), the cards show the latest payslip, so the next
        // salary day is the oldest month still owed, not the calendar's: with SEP paid and NOV owed it is 30 Nov, even if that is
        // already behind us (daysUntilNextSalaryDay is then negative: overdue). The months owed are listed so the page can say why.
        List<java.time.YearMonth> owed = pendingMonths(now);
        List<String> owedLabels = new ArrayList<>();
        for (java.time.YearMonth ym : owed) owedLabels.add(com.ofps.service.PendingPayMonths.label(ym));
        periodInfo.put("pendingPayMonths", owedLabels);
        if (!owed.isEmpty()) {
            java.time.YearMonth oldest = owed.get(0);
            LocalDate owedDay = payPeriodCalculator.getSalaryDay(oldest.getMonthValue(), oldest.getYear());
            periodInfo.put("nextSalaryDayFormatted", formatSalaryDay(owedDay));
            periodInfo.put("nextSalaryDayMonth", com.ofps.service.PendingPayMonths.label(oldest));
            periodInfo.put("daysUntilNextSalaryDay", java.time.temporal.ChronoUnit.DAYS.between(now, owedDay));
        }
        stats.put("payPeriodInfo", periodInfo);

        // Attendance summary — sourced the same way as GET /api/employee/attendance
        // (locked PayrollAttendanceRecord, then locked Payslip), not the mostly-empty
        // legacy attendance_records table. The two endpoints previously disagreed: this
        // one showed "no attendance" while the real cycle data (and locked payslips) lived
        // in payroll_attendance_records, sourced via getAttendance() below.
        List<Map<String, Object>> formattedRecords = buildFormattedAttendanceRecords(employee);
        formattedRecords.sort((a, b) -> {
            LocalDate da = (LocalDate) a.get("attendanceDate");
            LocalDate db = (LocalDate) b.get("attendanceDate");
            if (da == null || db == null) return 0;
            return db.compareTo(da);
        });

        Map<String, Object> latestCycle = formattedRecords.isEmpty() ? null : formattedRecords.get(0);

        double presentDays = 0, paidLeaveDays = 0, lopDays = 0;
        String attMonth = "", attYear = "";
        if (latestCycle != null) {
            presentDays = ((Number) latestCycle.getOrDefault("presentDays", 0)).doubleValue();
            paidLeaveDays = ((Number) latestCycle.getOrDefault("paidLeaveDays", 0)).doubleValue();
            lopDays     = ((Number) latestCycle.getOrDefault("lopDays", 0)).doubleValue();
            attMonth = String.valueOf(latestCycle.get("month"));
            attYear  = String.valueOf(latestCycle.get("year"));
        }

        Map<String, Object> attendanceStats = new HashMap<>();
        attendanceStats.put("presentDays",  presentDays);
        attendanceStats.put("paidLeaveDays", paidLeaveDays);
        attendanceStats.put("lopDays",      lopDays);
        attendanceStats.put("attendancePercentage", attendancePercentage(presentDays, paidLeaveDays, lopDays));
        attendanceStats.put("month",        attMonth);
        attendanceStats.put("year",         attYear);
        attendanceStats.put("totalRecords", formattedRecords.size());
        stats.put("attendanceThisMonth", attendanceStats);

        // BUG-012: the KPI cards used to mix periods: Present / Paid Leave / Attendance % came from the latest
        // attendance month while Net Pay came from the latest payslip month (May vs August). The cards now share one
        // period: the month of the latest payslip, with that same month's attendance. Only when no payslip exists
        // (Net Pay is an estimate) does the attendance month stand alone. attendanceThisMonth above is unchanged:
        // the "Current Pay Period" card needs the latest attendance month.
        Map<String, Object> kpiRecord = latestCycle;
        boolean kpiAligned = false;
        if (!allPayslips.isEmpty()) {
            Payslip latestSlip = allPayslips.get(0);
            String slipKey = monthKey(latestSlip.getMonth(), latestSlip.getYear());
            for (Map<String, Object> r : formattedRecords) {
                if (slipKey.equals(monthKey(r.get("month"), r.get("year")))) { kpiRecord = r; kpiAligned = true; break; }
            }
        }
        Map<String, Object> kpiAttendance = new HashMap<>();
        if (kpiRecord != null) {
            double kp = ((Number) kpiRecord.getOrDefault("presentDays", 0)).doubleValue();
            Object kpl = kpiRecord.get("paidLeaveDays");           // absent = unknown (payslip-derived month), shown as "—"
            double kl = ((Number) kpiRecord.getOrDefault("lopDays", 0)).doubleValue();
            kpiAttendance.put("presentDays", kp);
            kpiAttendance.put("paidLeaveDays", kpl instanceof Number ? ((Number) kpl).doubleValue() : null);
            kpiAttendance.put("lopDays", kl);
            kpiAttendance.put("attendancePercentage", attendancePercentage(kp,
                    kpl instanceof Number ? ((Number) kpl).doubleValue() : 0.0, kl));
            kpiAttendance.put("month", String.valueOf(kpiRecord.get("month")));
            kpiAttendance.put("year", String.valueOf(kpiRecord.get("year")));
        }
        stats.put("kpiAttendance", kpiAttendance);

        Map<String, Object> netPayPeriod = new HashMap<>();
        netPayPeriod.put("estimated", allPayslips.isEmpty());
        if (!allPayslips.isEmpty()) {
            netPayPeriod.put("month", allPayslips.get(0).getMonth());
            netPayPeriod.put("year", allPayslips.get(0).getYear());
        }
        netPayPeriod.put("sameAsAttendance", kpiAligned);
        stats.put("netPayPeriod", netPayPeriod);

        // Build cycle summaries for the Recent Attendance widget
        List<Map<String, Object>> attendanceSummaries = new ArrayList<>();
        formattedRecords.stream()
            .limit(3)
            .forEach(r -> {
                Map<String, Object> summary = new HashMap<>();
                summary.put("month", r.get("month"));
                summary.put("year", r.get("year"));
                summary.put("presentDays", r.get("presentDays"));
                summary.put("paidLeaveDays", r.get("paidLeaveDays"));
                summary.put("lopDays", r.get("lopDays"));
                summary.put("attendancePercentage", attendancePercentage(
                        ((Number) r.getOrDefault("presentDays", 0)).doubleValue(),
                        ((Number) r.getOrDefault("paidLeaveDays", 0)).doubleValue(),
                        ((Number) r.getOrDefault("lopDays", 0)).doubleValue()));
                summary.put("status", r.get("status"));
                attendanceSummaries.add(summary);
            });
        stats.put("recentAttendance", attendanceSummaries);

        return ResponseEntity.ok(stats);
    }

    // ── GET /api/employee/ess/profile — returns full profile for the logged-in employee ──
    @GetMapping("/ess/profile")
    public ResponseEntity<?> getEssProfile(Principal principal) {
        Employee employee = getEmployeeFromPrincipal(principal);
        if (employee == null) {
            return ResponseEntity.status(404).body("Employee profile not found");
        }

        String rawAadhaar    = employee.getAadhaarNumber() != null ? employee.getAadhaarNumber() : "";
        String maskedAadhaar = rawAadhaar.length() >= 4
                ? "**** **** " + rawAadhaar.substring(rawAadhaar.length() - 4)
                : "**** **** ****";

        String rawAccount    = employee.getBankAccountNumber() != null ? employee.getBankAccountNumber() : "";
        String maskedAccount = rawAccount.length() >= 4
                ? "**** **** **** " + rawAccount.substring(rawAccount.length() - 4)
                : "**** **** ****";

        Map<String, Object> profile = new java.util.LinkedHashMap<>();
        profile.put("personal", Map.of(
            "name",        employee.getName()           != null ? employee.getName()           : "",
            "email",       employee.getEmail()          != null ? employee.getEmail()          : "",
            "phone",       employee.getPhone()          != null ? employee.getPhone()          : "",
            "address",     employee.getAddress()        != null ? employee.getAddress()        : "",
            "dob",         employee.getDateOfBirth()    != null ? employee.getDateOfBirth().toString() : "",
            "gender",      employee.getGender()         != null ? employee.getGender()         : "",
            "bloodGroup",  employee.getBloodGroup()     != null ? employee.getBloodGroup()     : ""
        ));
        profile.put("work", Map.of(
            "empId",           employee.getEmployeeId()     != null ? employee.getEmployeeId()   : "",
            "designation",     employee.getDesignation()    != null ? employee.getDesignation()  : "",
            "department",      employee.getDepartment()     != null ? employee.getDepartment()   : "",
            "reportingManager",employee.getReportingManager()!= null ? employee.getReportingManager() : "",
            "doj",             employee.getJoinDate()       != null ? employee.getJoinDate().toString() : "",
            "employmentType",  employee.getEmploymentType() != null ? employee.getEmploymentType() : "Full-time",
            "status",          employee.getStatus()         != null ? employee.getStatus()       : "Active"
        ));
        profile.put("statutory", Map.of(
            "pan",     employee.getPanNumber() != null ? employee.getPanNumber() : "",
            "aadhaar", maskedAadhaar,
            "uan",     employee.getUan()       != null ? employee.getUan()       : "",
            "pfNumber",employee.getPfNumber()  != null ? employee.getPfNumber()  : ""
        ));
        profile.put("bank", Map.of(
            "bankName",   employee.getBankName()  != null ? employee.getBankName()  : "",
            "accountNo",  maskedAccount,
            "ifscCode",   employee.getIfscCode()  != null ? employee.getIfscCode()  : ""
        ));
        profile.put("grossSalary", payNews.monthlyGrossShown(employee));
        profile.put("taxRegime",   employee.getTaxRegime() != null ? employee.getTaxRegime() : "NEW_REGIME");

        return ResponseEntity.ok(profile);
    }

    @GetMapping("/attendance")
    public ResponseEntity<?> getAttendance(
            Principal principal,
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Integer year) {
            
        Employee employee = getEmployeeFromPrincipal(principal);
        if (employee == null) {
            return ResponseEntity.status(404).body("Employee profile not found");
        }
        
        List<Map<String, Object>> formattedRecords = buildFormattedAttendanceRecords(employee);
        // Frontend month/year navigator (UserAttendance.jsx) expects the response
        // scoped to the selected cycle — previously these params were accepted but
        // never applied, so every month/year selection returned the same full
        // history and the navigator had no visible effect. Filter here, then
        // recompute the summary from what's actually being returned so the KPI
        // cards and the row data never disagree.
        if (month != null && year != null) {
            formattedRecords = formattedRecords.stream()
                    .filter(rec -> matchesMonthYear(rec, month, year))
                    .collect(java.util.stream.Collectors.toList());
        }
        // Newest month first, like the dashboard. The page opens on the first row of the unfiltered call ("open on the
        // newest month that has attendance"); in insertion order that was whichever tier happened to add its rows first,
        // so an employee with September data could land on May (BUG-005).
        sortNewestMonthFirst(formattedRecords);

        // Sum as doubles: presentDays/lopDays can be half-days (21.5). The old longValue()
        // truncation made this page's Attendance % disagree with the dashboard (BUG-001).
        double presentSum = 0, paidLeaveSum = 0, lopSum = 0;
        boolean paidLeaveKnown = false;   // false when every record came from a payslip (no paid-leave count)
        for (Map<String, Object> rec : formattedRecords) {
            Object p = rec.get("presentDays");
            Object a = rec.get("paidLeaveDays");
            Object l = rec.get("lopDays");
            if (p instanceof Number) presentSum += ((Number) p).doubleValue();
            if (a instanceof Number) { paidLeaveSum += ((Number) a).doubleValue(); paidLeaveKnown = true; }
            if (l instanceof Number) lopSum += ((Number) l).doubleValue();
        }

        Map<String, Object> summary = new HashMap<>();
        summary.put("present", presentSum);
        summary.put("paidLeave", paidLeaveSum);
        summary.put("paidLeaveKnown", paidLeaveKnown);
        summary.put("lop",     lopSum);
        summary.put("attendancePercentage", attendancePercentage(presentSum, paidLeaveSum, lopSum));
        summary.put("total",   formattedRecords.size());

        Map<String, Object> response = new HashMap<>();
        response.put("summary", summary);
        response.put("records", formattedRecords);
        // BUG-011: HR/Admin/Manager see a month as soon as it is synced, but an employee only sees it once HR
        // locks it (so nobody sees numbers that can still change). Say so, instead of an unexplained empty page.
        // A boolean only: no unconfirmed figures leave the server.
        response.put("underReview", formattedRecords.isEmpty() && month != null && year != null
                && hasAttendanceUnderReview(employee, month, year));

        // The cycle these figures belong to, so the page can show how present / LOP / paid days tie to it (BUG-008).
        Map<String, Object> cycle = (month != null && year != null) ? cycleInfo(month, year) : null;
        if (cycle != null) response.put("cycle", cycle);

        return ResponseEntity.ok(response);
    }

    /**
     * The signed-in employee's attendance for one pay month, day by day (BUG-008): which days were present, paid leave
     * or loss of pay, and which were weekends or holidays - so they can check that none of those cost them pay.
     * Own data only; a month HR has not locked yet answers {@code available:false, reason:UNDER_REVIEW}.
     */
    @GetMapping("/attendance/days")
    public ResponseEntity<?> getAttendanceDays(Principal principal,
                                               @RequestParam Integer month,
                                               @RequestParam Integer year) {
        Employee employee = getEmployeeFromPrincipal(principal);
        if (employee == null) {
            return ResponseEntity.status(404).body("Employee profile not found");
        }
        if (month < 1 || month > 12) {
            return ResponseEntity.badRequest().body("month must be between 1 and 12");
        }
        return ResponseEntity.ok(attendanceDaysService.view(employee, month, year));
    }

    /**
     * The 21st-to-20th cycle of a pay month: its dates, its calendar days (the LOP divisor), how many of those are
     * working days (Mon-Fri minus company holidays) and how many are weekends / holidays. Null when the month is not a
     * real month or the calculator has nothing for it.
     */
    private Map<String, Object> cycleInfo(int month, int year) {
        if (payPeriodCalculator == null || month < 1 || month > 12) return null;
        LocalDate start = payPeriodCalculator.getPayPeriodStart(month, year);
        LocalDate end = payPeriodCalculator.getPayPeriodEnd(month, year);
        int calendarDays = payPeriodCalculator.getCalendarDaysInPeriod(month, year);
        if (start == null || end == null || calendarDays <= 0) return null;
        int workingDays = payPeriodCalculator.getWorkingDaysInPeriod(month, year);
        Map<String, Object> cycle = new LinkedHashMap<>();
        cycle.put("start", start);
        cycle.put("end", end);
        cycle.put("calendarDays", calendarDays);
        cycle.put("workingDays", workingDays);
        cycle.put("nonWorkingDays", Math.max(0, calendarDays - workingDays));   // weekends and public holidays: always paid
        return cycle;
    }

    /** One query for all the runs a list of rows points at (was one findById round-trip per row). */
    private Map<java.util.UUID, PayrollRun> loadRuns(java.util.Collection<java.util.UUID> runIds) {
        java.util.Set<java.util.UUID> ids = new java.util.HashSet<>();
        for (java.util.UUID id : runIds) if (id != null) ids.add(id);
        Map<java.util.UUID, PayrollRun> byId = new HashMap<>();
        if (ids.isEmpty()) return byId;
        for (PayrollRun r : payrollRunRepository.findAllById(ids)) byId.put(r.getId(), r);
        return byId;
    }

    /** True when this employee has synced attendance for the month whose run is still before ATTENDANCE_LOCKED. */
    private boolean hasAttendanceUnderReview(Employee employee, int month, int year) {
        List<PayrollAttendanceRecord> parRecs =
                payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse(employee.getEmployeeId());
        if (parRecs.isEmpty() && employee.getId() != null) {
            parRecs = payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse(String.valueOf(employee.getId()));
        }
        Map<java.util.UUID, PayrollRun> runsById = loadRuns(
                parRecs.stream().map(PayrollAttendanceRecord::getRunId).collect(java.util.stream.Collectors.toList()));
        for (PayrollAttendanceRecord par : parRecs) {
            PayrollRun run = par.getRunId() != null ? runsById.get(par.getRunId()) : null;
            if (run == null || run.getStatus() == null || run.getYear() == null || run.getMonth() == null) continue;
            if (run.getStatus().ordinal() >= PayrollRunStatus.ATTENDANCE_LOCKED.ordinal()) continue;
            if (run.getYear() == year && matchesMonthYear(Map.of("month", run.getMonth(), "year", run.getYear()), month, year)) {
                return true;
            }
        }
        return false;
    }

    /** Attendance history for an employee, sourced (in priority order) from
     *  PayrollAttendanceRecord whose parent run has reached ATTENDANCE_LOCKED or later,
     *  then Locked-status Payslip rows. Empty if neither exists yet — no fabricated data.
     *  Shared by getAttendance() and getDashboardStats() so the
     *  two never disagree about what "recent attendance" means for this employee. */
    private List<Map<String, Object>> buildFormattedAttendanceRecords(Employee employee) {
        String empId = employee.getEmployeeId();

        // 1. Try PayrollAttendanceRecord (Admin Panel locked attendance data)
        List<PayrollAttendanceRecord> parRecs = payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse(empId);
        if (parRecs.isEmpty() && employee.getId() != null) {
            parRecs = payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse(String.valueOf(employee.getId()));
        }

        List<Map<String, Object>> formattedRecords = new ArrayList<>();

        // QA bug found 2026-08-21 (Employee Attendance sub-area): this method's own javadoc
        // claims PayrollAttendanceRecord is "locked cycle data", but nothing here ever checked
        // the parent run's status. HR syncs (and re-syncs) attendance starting in DRAFT, well
        // before ATTENDANCE_LOCKED — without this guard an employee's "My Attendance" page
        // could show mid-review numbers HR is still editing, including unresolved anomaly rows.
        // Same class of "self-service must show only confirmed data" contract already enforced
        // for payslips (getDashboardStats()/PayslipController — see the Locked-only fixes
        // above). A record with no run (or a run we can't resolve) can't be confirmed locked,
        // so it's excluded rather than shown unguarded; if that empties the list out, fall
        // through to the Payslip/synthetic branches below exactly as if parRecs had been empty.
        Map<java.util.UUID, PayrollRun> runsById = loadRuns(
                parRecs.stream().map(PayrollAttendanceRecord::getRunId).collect(java.util.stream.Collectors.toList()));
        for (PayrollAttendanceRecord par : parRecs) {
            PayrollRun run = (par.getRunId() != null) ? runsById.get(par.getRunId()) : null;
            if (run == null || run.getStatus() == null
                    || run.getStatus().ordinal() < PayrollRunStatus.ATTENDANCE_LOCKED.ordinal()) {
                continue;
            }

            // "absentDays" on the record IS paid leave: HRMS "A" (allocated leave) + half of each paid half-day (HP).
            double paidLeave = par.getAbsentDays() != null ? par.getAbsentDays() : 0.0;
            double l = par.getLopDays() != null ? par.getLopDays() : 0;
            // Migration-seeded months store "days paid" (30 or 31, calendar days) as present; never show more present days than the
            // working days of the cycle - the same rule HR and Manager already apply (HR-ATT-002), so every screen agrees.
            double storedPresent = par.getPresentDays() != null ? par.getPresentDays() : 22;
            int parWorking = run.getYear() != null && run.getMonth() != null ? workingDaysOf(run.getMonth(), run.getYear()) : 0;
            double p = parWorking > 0
                    ? com.ofps.common.PayrollRecordAttendance.presentWithinWorkingDays(storedPresent, l + paidLeave, parWorking)
                    : storedPresent;

            Map<String, Object> rec = new HashMap<>();
            rec.put("month",        run.getMonth() != null ? canonicalMonth(run.getMonth()) : "Latest");
            rec.put("year",         run.getYear() != null ? run.getYear() : LocalDate.now().getYear());
            rec.put("presentDays",  p);
            rec.put("paidLeaveDays", paidLeave);
            rec.put("lopDays",      l);
            rec.put("status",       par.isAnomaly() ? "Anomaly" : "Synced");
            rec.put("attendanceDate", run.getCycleEnd() != null ? run.getCycleEnd() : LocalDate.now());
            formattedRecords.add(rec);
        }

        // 2. Payslip repository — fills every month the run-based records above don't cover.
        // Same final-only contract as above (and as PayslipController's self-service endpoints):
        // a "Generated" payslip's workingDays/lopDays aren't confirmed yet either.
        //
        // This used to run only when formattedRecords was completely empty, so as soon as ANY
        // month had a run-based record, a month that only had a payslip (e.g. August: payslip
        // issued, no locked attendance record) was dropped and My Attendance said "No records"
        // next to a visible payslip (BUG-005). Run-based records still win for the months they cover.
        java.util.Set<String> covered = new java.util.HashSet<>();
        for (Map<String, Object> r : formattedRecords) {
            covered.add(monthKey(r.get("month"), r.get("year")));
        }
        List<Payslip> payslips = payslipRepository.findByEmployeeIdAndStatusIn(empId, Payslip.EMPLOYEE_VISIBLE_STATUSES);
        if (payslips.isEmpty() && employee.getId() != null) {
            payslips = payslipRepository.findByEmployeeIdAndStatusIn(String.valueOf(employee.getId()), Payslip.EMPLOYEE_VISIBLE_STATUSES);
        }

        for (Payslip ps : payslips) {
            if (!covered.add(monthKey(ps.getMonth(), ps.getYear()))) continue;   // month already has a record

            int totalWork = ps.getWorkingDays() != null ? ps.getWorkingDays() : 22;
            double lop = ps.getLopDays() != null ? ps.getLopDays() : 0;
            // Migration-seeded payslips store calendar days in workingDays (31), so 31 - 2 LOP read as "29 present" next to
            // 21 working days, while HR and Manager showed 19. Same cap as the payroll-record tier: never above the working days.
            double p = com.ofps.common.PayrollRecordAttendance.presentWithinWorkingDays(
                    Math.max(0, totalWork - lop), lop, workingDaysOf(ps.getMonth(), ps.getYear()));

            Map<String, Object> rec = new HashMap<>();
            // The month as the payslip stores it can be "Aug" / "AUGUST" / "8" (historical imports); the page matches and
            // opens months by name, so hand it the canonical one - a payslip the employee can see must never be
            // filtered out of its own month (BUG-005).
            rec.put("month",        canonicalMonth(ps.getMonth()));
            rec.put("year",         ps.getYear());
            rec.put("presentDays",  p);
            // No "paidLeaveDays" key on purpose: a payslip stores working days and LOP days but no
            // paid-leave count, and paid leave and LOP are separate categories in real attendance, so a
            // hardcoded 0 here put "LOP 2 / paid leave 0" side by side as if it were a fact (BUG-008).
            // Consumers read a missing value as "unknown" ("—").
            rec.put("lopDays",      lop);
            rec.put("status",       "Locked");
            rec.put("attendanceDate", ps.getPayDate() != null ? ps.getPayDate() : LocalDate.now());
            formattedRecords.add(rec);
        }
        // 3. The run's payroll record — for a PAID run whose attendance rows are missing (BUG-011: HR showed August,
        // the employee page was empty). Only a PAID run counts as confirmed, same final-only contract as payslips.
        // Present and LOP are real; paid leave is unknown (no "paidLeaveDays" key), exactly as for a payslip.
        List<com.ofps.model.PayrollRecord> payrollRecs = payrollRecordRepository.findByEmployeeId(empId);
        Map<java.util.UUID, PayrollRun> payrollRunsById = loadRuns(
                payrollRecs.stream().map(com.ofps.model.PayrollRecord::getRunId).collect(java.util.stream.Collectors.toList()));
        for (com.ofps.model.PayrollRecord pr : payrollRecs) {
            PayrollRun run = pr.getRunId() != null ? payrollRunsById.get(pr.getRunId()) : null;
            if (run == null || run.getStatus() != PayrollRunStatus.PAID || run.getMonth() == null) continue;
            if (!covered.add(monthKey(run.getMonth(), run.getYear()))) continue;   // month already has a record

            Map<String, Object> rec = new HashMap<>();
            rec.put("month",        canonicalMonth(run.getMonth()));
            rec.put("year",         run.getYear() != null ? run.getYear() : LocalDate.now().getYear());
            int prWorking = run.getYear() != null ? workingDaysOf(run.getMonth(), run.getYear()) : 0;
            rec.put("presentDays",  com.ofps.common.PayrollRecordAttendance.presentWithinWorkingDays(
                    pr.getPresentDays(), pr.getLopDays(), prWorking));   // never more than the working days (HR-ATT-002)
            rec.put("lopDays",      pr.getLopDays() != null ? pr.getLopDays() : 0.0);
            rec.put("status",       "Locked");
            rec.put("attendanceDate", run.getCycleEnd() != null ? run.getCycleEnd() : LocalDate.now());
            formattedRecords.add(rec);
        }
        // QA bug found 2026-08-21: a "3. Fallback" branch used to fabricate 6 months of
        // made-up attendance (22 present / 0 absent / status "Approved") for an employee
        // with no real synced-and-locked data yet, indistinguishable from genuine rows and
        // making the real empty state (UserAttendance.jsx) unreachable. Removed — an
        // employee with nothing confirmed yet should see the real empty state, not invented
        // numbers.

        return keepLatestPerMonth(formattedRecords);
    }

    /** Working days (Mon-Fri minus company holidays) of a pay month's cycle; 0 when the month label is unrecognised. */
    private int workingDaysOf(Object month, Object year) {
        int m = monthNumber(month);   // "July", "JUL", "7" all work: a payslip stored as "Jul" must be capped like "July"
        if (payPeriodCalculator == null || m == 0 || year == null) return 0;   // unrecognised month: leave the stored figure as is
        try {
            return payPeriodCalculator.getWorkingDaysInPeriod(m, Integer.parseInt(year.toString().trim()));
        } catch (IllegalArgumentException ignored) {
            return 0;
        }
    }

    /** Month+year identity for a record or payslip, tolerant of how the month was spelled
     *  ("August", "AUG", "8"); null/unknown months can never collide with a real month. */
    private static String monthKey(Object month, Object year) {
        String m = month == null ? null : PayPeriodCalculator.canonicalMonthName(month.toString());
        return (m != null ? m.toUpperCase() : "?" + month) + "|" + year;
    }

    /** One record per month/year: when a month was re-run, more than one locked record can
     *  exist for it — keep only the updated one (latest cycle end / pay date). Rows without a
     *  real month name ("Latest") can't be matched to a month, so they are left alone. */
    static List<Map<String, Object>> keepLatestPerMonth(List<Map<String, Object>> records) {
        Map<String, Map<String, Object>> latest = new java.util.LinkedHashMap<>();
        List<Map<String, Object>> unkeyed = new ArrayList<>();
        for (Map<String, Object> rec : records) {
            Object m = rec.get("month");
            if (m == null || "Latest".equals(m.toString())) { unkeyed.add(rec); continue; }
            String key = m.toString().trim().toUpperCase() + "|" + rec.get("year");
            Map<String, Object> cur = latest.get(key);
            if (cur == null || isNewer(rec, cur)) latest.put(key, rec);
        }
        List<Map<String, Object>> out = new ArrayList<>(latest.values());
        out.addAll(unkeyed);
        return out;
    }

    private static boolean isNewer(Map<String, Object> a, Map<String, Object> b) {
        Object da = a.get("attendanceDate");
        Object db = b.get("attendanceDate");
        if (da instanceof LocalDate && db instanceof LocalDate) return ((LocalDate) da).isAfter((LocalDate) db);
        return false;
    }

    /** Pay cycle {month, year} that {@code today} falls in. Days up to and including the cycle
     *  end day belong to the current month's cycle; later days roll into the next month's, and
     *  from December that means January of the NEXT year. Month and year must use the same
     *  cutoff — the year used to test a hardcoded 25, so Dec 21-25 resolved to January of the
     *  current (past) year. */
    static int[] resolvePayCycle(LocalDate today, int cutoffDom) {
        int month = today.getMonthValue();
        int year = today.getYear();
        if (today.getDayOfMonth() <= cutoffDom) return new int[] { month, year };
        return month == 12 ? new int[] { 1, year + 1 } : new int[] { month + 1, year };
    }

    /** Single source of truth for Attendance % on the employee dashboard and My Attendance:
     *  present / (present + paid leave + LOP) * 100, one decimal — i.e. days present out of all working
     *  days of the period. Paid leave lowers the % (it is time not worked) but never lowers pay; only LOP
     *  does. Null when there is no data. */
    private static Double attendancePercentage(double present, double paidLeave, double lop) {
        double total = present + paidLeave + lop;
        if (total <= 0) return null;
        return Math.round(present / total * 1000.0) / 10.0;
    }

    /** True when a formatted attendance row's "month" and "year" match the requested numeric month (1-12) and year.
     *  The month may be spelled "August", "AUGUST", "Aug", "8" or "08" (see {@link #monthNumber}); "Latest" is not a
     *  real month and can't match. */
    private boolean matchesMonthYear(Map<String, Object> rec, Integer month, Integer year) {
        Object yearObj = rec.get("year");
        if (yearObj == null) return false;
        try {
            if (Integer.parseInt(yearObj.toString().trim()) != year) return false;
        } catch (NumberFormatException e) {
            return false;
        }
        return monthNumber(rec.get("month")) == month;
    }

    /** 1-12 for any spelling of a month ("August", "AUGUST", "Aug", "Sept", "8", "08"); 0 when it isn't a month. */
    private static int monthNumber(Object month) {
        String canonical = month == null ? null : PayPeriodCalculator.canonicalMonthName(month.toString());
        return canonical == null ? 0 : Month.valueOf(canonical.toUpperCase(Locale.ENGLISH)).getValue();
    }

    /** The canonical month name ("August") for whatever was stored; the value itself when it isn't a month at all. */
    private static Object canonicalMonth(Object month) {
        String canonical = month == null ? null : PayPeriodCalculator.canonicalMonthName(month.toString());
        return canonical != null ? canonical : month;
    }

    /** Newest month first (year, then calendar month). A row without a real month ("Latest") has no place in that
     *  order and goes last. The sort is stable, so equal months keep their order. */
    static void sortNewestMonthFirst(List<Map<String, Object>> records) {
        records.sort((a, b) -> Long.compare(monthOrdinal(b), monthOrdinal(a)));
    }

    private static long monthOrdinal(Map<String, Object> rec) {
        int m = monthNumber(rec.get("month"));
        if (m == 0 || rec.get("year") == null) return Long.MIN_VALUE;
        try {
            return Integer.parseInt(rec.get("year").toString().trim()) * 12L + m;
        } catch (NumberFormatException e) {
            return Long.MIN_VALUE;
        }
    }
}
