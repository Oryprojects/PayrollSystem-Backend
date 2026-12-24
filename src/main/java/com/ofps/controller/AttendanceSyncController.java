package com.ofps.controller;

import com.ofps.model.AttendancePeriod;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.model.HrmsConfig;
import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.AttendanceSyncService;
import com.ofps.service.EmailService;
import com.ofps.service.PayPeriodCalculator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/attendance")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class AttendanceSyncController {

    @Autowired private AttendanceSyncService syncService;
    @Autowired private PayPeriodCalculator calculator;
    @Autowired private AttendancePeriodRepository periodRepo;
    @Autowired private AttendanceRecordRepository attendanceRepo;
    @Autowired private EmployeeRepository employeeRepo;
    @Autowired private CompanySettingsRepository settingsRepo;
    @Autowired private EmailService emailService;
    @Autowired private com.ofps.service.calc.LopCalculator lopCalculator;
    @Autowired private com.ofps.util.FileValidationUtil fileValidationUtil;
    @Autowired private com.ofps.repository.PayrollRunRepository payrollRunRepository;
    @Autowired private com.ofps.repository.PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;
    @Autowired private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;
    @Autowired private com.ofps.service.CompensationResolver compensationResolver;
    // ─── HRMS Config ──────────────────────────────────────────────────────────

    @GetMapping("/config")
    public ResponseEntity<Map<String, Object>> getConfig() {
        HrmsConfig config = syncService.getConfig();
        Map<String, Object> response = new HashMap<>();
        response.put("apiBaseUrl", config.getApiBaseUrl());
        String apiKey = config.getApiKey();
        if (apiKey != null && apiKey.length() > 4) {
            response.put("apiKeyMasked", "••••••••" + apiKey.substring(apiKey.length() - 4));
        } else {
            response.put("apiKeyMasked", apiKey != null ? "••••" : null);
        }
        response.put("connectionStatus", config.getConnectionStatus());
        response.put("syncEnabled", config.isSyncEnabled());
        response.put("lastSyncAt", config.getLastSyncAt());
        response.put("lastSyncedCount", config.getLastSyncedCount());
        response.put("configured", apiKey != null && !apiKey.isBlank());
        return ResponseEntity.ok(response);
    }

    @PreAuthorize("hasRole('ADMIN') or hasRole('HR')")
    @PutMapping("/config")
    public ResponseEntity<Map<String, Object>> saveConfig(@RequestBody Map<String, String> body) {
        String apiBaseUrl = body.get("apiBaseUrl");
        String apiKey = body.get("apiKey");
        if (apiBaseUrl == null || apiBaseUrl.isBlank() || apiKey == null || apiKey.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "Both API Base URL and API Key are required."));
        }
        syncService.saveConfig(apiBaseUrl.trim(), apiKey.trim());
        return ResponseEntity.ok(Map.of("success", true, "message", "HRMS integration settings saved."));
    }

    @PostMapping("/test-connection")
    public ResponseEntity<Map<String, Object>> testConnection(@RequestBody Map<String, String> body) {
        String apiBaseUrl = body.get("apiBaseUrl");
        String apiKey = body.get("apiKey");
        if (apiBaseUrl == null || apiKey == null || apiBaseUrl.isBlank() || apiKey.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "Both API Base URL and API Key are required."));
        }
        Map<String, Object> result = syncService.testConnection(apiBaseUrl.trim(), apiKey.trim());
        if (Boolean.FALSE.equals(result.get("success"))) {
            return ResponseEntity.badRequest().body(result);
        }
        return ResponseEntity.ok(result);
    }

    // ─── Basic Sync ───────────────────────────────────────────────────────────

    @PreAuthorize("hasRole('ADMIN') or hasRole('HR')")
    @PostMapping("/sync")
    public ResponseEntity<Map<String, Object>> syncFromHrms(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate fromDate = from != null ? from : LocalDate.now();
        LocalDate toDate   = to   != null ? to   : fromDate;
        LocalDate today = LocalDate.now();
        if (fromDate.isAfter(today)) fromDate = today;
        if (toDate.isAfter(today))   toDate   = today;
        return ResponseEntity.ok(syncService.syncFromHrms(fromDate, toDate));
    }

    @GetMapping("/sync-status")
    public ResponseEntity<Map<String, Object>> getSyncStatus() {
        return ResponseEntity.ok(syncService.getSyncStatus());
    }

    // ─── Attendance Sheet ─────────────────────────────────────────────────────

    @GetMapping("/sheet")
    public ResponseEntity<List<Map<String, Object>>> getAttendanceSheet(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(syncService.getAttendanceSheet(date != null ? date : LocalDate.now()));
    }

    @GetMapping("/summary")
    public ResponseEntity<Map<String, Map<String, Object>>> getMonthlySummary(
            @RequestParam int year, @RequestParam int month) {
        return ResponseEntity.ok(syncService.getMonthlySummary(year, month));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // NEW PAYROLL PERIOD ENDPOINTS
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * POST /api/attendance/sync-period
     * Manual trigger by HR — syncs the full pay period (26th prev → 25th current).
     * Body: { "payMonth": "January", "payYear": 2026 }
     */
    @PreAuthorize("hasRole('ADMIN') or hasRole('HR')")
    @PostMapping("/sync-period")
    public ResponseEntity<Map<String, Object>> syncPeriod(
            @RequestBody Map<String, Object> body,
            Principal principal) {

        String payMonth = (String) body.get("payMonth");
        int payYear;
        try {
            payYear = Integer.parseInt(body.get("payYear").toString());
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", "payYear must be an integer"));
        }

        int monthNum = calculator.getMonthNumber(payMonth);
        LocalDate start = calculator.getPayPeriodStart(monthNum, payYear);
        LocalDate end   = calculator.getPayPeriodEnd(monthNum, payYear);

        // Cap end to today so we don't try to sync future dates
        LocalDate today = LocalDate.now();
        if (end.isAfter(today)) end = today;

        Map<String, Object> syncResult = syncService.syncFromHrms(start, end);

        // Save/update AttendancePeriod record
        AttendancePeriod period = periodRepo
                .findByPayMonthAndPayYear(payMonth, payYear)
                .orElse(new AttendancePeriod());

        period.setPayMonth(payMonth);
        period.setPayYear(payYear);
        period.setPeriodStart(start);
        period.setPeriodEnd(calculator.getPayPeriodEnd(monthNum, payYear));
        period.setWorkingDaysInPeriod(calculator.getWorkingDaysInPeriod(monthNum, payYear));
        period.setSalaryDay(calculator.getSalaryDay(monthNum, payYear));
        if (!"APPROVED".equals(period.getStatus()) && !"LOCKED".equals(period.getStatus())) {
            period.setStatus("PENDING_REVIEW");
        }
        period.setSyncSource("API_MANUAL");
        period.setSyncAttempts((period.getSyncAttempts() != null ? period.getSyncAttempts() : 0) + 1);
        period.setSyncedAt(LocalDateTime.now());
        period.setSyncedBy(principal != null ? principal.getName() : "HR");
        periodRepo.save(period);

        Map<String, Object> response = new LinkedHashMap<>(syncResult);
        response.put("periodLabel", calculator.getPayPeriodLabel(monthNum, payYear));
        response.put("workingDays", calculator.getWorkingDaysInPeriod(monthNum, payYear));
        response.put("salaryDay", calculator.getSalaryDay(monthNum, payYear).toString());
        response.put("daysUntilSalary", calculator.getDaysUntilSalary(monthNum, payYear));
        return ResponseEntity.ok(response);
    }

    /**
     * GET /api/attendance/period?payMonth=January&payYear=2026
     */
    @GetMapping("/period")
    public ResponseEntity<Map<String, Object>> getPeriod(
            @RequestParam String payMonth,
            @RequestParam int payYear) {

        int monthNum = calculator.getMonthNumber(payMonth);
        LocalDate salDay = calculator.getSalaryDay(monthNum, payYear);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("payMonth", payMonth);
        result.put("payYear", payYear);
        result.put("periodLabel", calculator.getPayPeriodLabel(monthNum, payYear));
        result.put("periodStart", calculator.getPayPeriodStart(monthNum, payYear).toString());
        result.put("periodEnd", calculator.getPayPeriodEnd(monthNum, payYear).toString());
        result.put("workingDaysInPeriod", calculator.getWorkingDaysInPeriod(monthNum, payYear));
        // The LOP divisor is the cycle length (21st of the previous month to the 20th: May = 30, Sept = 31), not the
        // length of the pay month the label names; the HR banner used to print the latter.
        result.put("calendarDaysInPeriod", (int) java.time.temporal.ChronoUnit.DAYS.between(
                calculator.getPayPeriodStart(monthNum, payYear), calculator.getPayPeriodEnd(monthNum, payYear)) + 1);
        LocalDate effectiveCutoff = calculator.getEffectiveCutoffDate(monthNum, payYear);
        result.put("effectiveCutoffDate", effectiveCutoff.toString());
        result.put("effectiveCutoffFormatted",
                effectiveCutoff.format(DateTimeFormatter.ofPattern("dd MMM yyyy", java.util.Locale.ENGLISH)) +
                " (" + calculator.getDayOfWeekName(effectiveCutoff) + ")");
        // "Shifted" means the CONFIGURED cutoff day was a weekend/holiday and moved to the preceding working day. It used to be
        // compared with the cycle end (the 20th), so a cutoff configured on a working day other than the 20th (say the 18th)
        // was wrongly reported as shifted.
        LocalDate configuredCutoff = calculator.getConfiguredCutoffDate(monthNum, payYear);
        result.put("configuredCutoffDate", configuredCutoff.toString());
        result.put("configuredCutoffFormatted",
                configuredCutoff.format(DateTimeFormatter.ofPattern("dd MMM yyyy", java.util.Locale.ENGLISH)) +
                " (" + calculator.getDayOfWeekName(configuredCutoff) + ")");
        result.put("cutoffShifted", !effectiveCutoff.equals(configuredCutoff));
        int reviewDays = settingsRepo.findFirstByOrderByIdDesc()
                .map(com.ofps.model.CompanySettings::getHrReviewDays).orElse(2);
        LocalDate reviewDue = calculator.getHrReviewDueDate(monthNum, payYear, reviewDays);
        result.put("hrReviewDays", reviewDays);
        result.put("hrReviewDueDate", reviewDue.toString());
        result.put("hrReviewDueFormatted",
                reviewDue.format(DateTimeFormatter.ofPattern("dd MMM yyyy", java.util.Locale.ENGLISH)) +
                " (" + calculator.getDayOfWeekName(reviewDue) + ")");
        result.put("salaryDay", salDay.toString());
        result.put("salaryDayFormatted",
                salDay.format(DateTimeFormatter.ofPattern("dd MMM yyyy", java.util.Locale.ENGLISH)) +
                " (" + calculator.getDayOfWeekName(salDay) + ")");
        result.put("daysUntilSalary", calculator.getDaysUntilSalary(monthNum, payYear));

        periodRepo.findByPayMonthAndPayYear(payMonth, payYear)
                .ifPresent(p -> {
                    result.put("status", p.getStatus());
                    result.put("syncSource", p.getSyncSource());
                    result.put("syncedAt", p.getSyncedAt());
                    result.put("syncedBy", p.getSyncedBy());
                    result.put("approvedAt", p.getApprovedAt());
                    result.put("approvedBy", p.getApprovedBy());
                    result.put("notes", p.getNotes());
                    result.put("rejectionReason", p.getRejectionReason());
                    result.put("submittedBy", p.getSubmittedBy());
                    result.put("submittedForApprovalAt", p.getSubmittedForApprovalAt());
                });

        if (!result.containsKey("status")) result.put("status", "NOT_SYNCED");

        // Count daily attendance records in this pay period
        LocalDate periodStart = calculator.getPayPeriodStart(monthNum, payYear);
        LocalDate periodEnd   = calculator.getPayPeriodEnd(monthNum, payYear);
        List<com.ofps.model.AttendanceRecord> periodRecords =
                attendanceRepo.findByDateRange(periodStart, periodEnd);
        result.put("totalRecords", periodRecords.size());

        return ResponseEntity.ok(result);
    }

    /**
     * GET /api/attendance/review-summary?payMonth=January&payYear=2026
     * Per-employee summary for the pay period, built from daily attendance records.
     * Fetches all records in ONE query then groups by employee.
     */
    @GetMapping("/review-summary")
    public ResponseEntity<List<Map<String, Object>>> getReviewSummary(
            @RequestParam String payMonth,
            @RequestParam int payYear) {

        int monthNum    = calculator.getMonthNumber(payMonth);
        LocalDate start = calculator.getPayPeriodStart(monthNum, payYear);
        LocalDate end   = calculator.getPayPeriodEnd(monthNum, payYear);
        int workingDays = calculator.getWorkingDaysInPeriod(monthNum, payYear);
        // Use actual cycle length (e.g. Apr 26–May 25 = 30 days) for LOP formula
        int cycleDays   = (int) java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1;

        // Fetch ALL records for the period in one query, grouped by employee
        List<AttendanceRecord> allRecords = attendanceRepo.findByDateRange(start, end);
        Map<String, List<AttendanceRecord>> byEmp = new LinkedHashMap<>();
        for (AttendanceRecord r : allRecords) {
            byEmp.computeIfAbsent(r.getEmployeeId(), k -> new ArrayList<>()).add(r);
        }

        // Collapse to ONE record per calendar date per employee — attendance_records has
        // no unique (employee_id, attendance_date) constraint, so a repeated/concurrent
        // sync leaves duplicate rows for the same day, which inflated present-day counts
        // past the days in the month (observed live: 42 present in a 30-day period, a
        // 210% attendance rate). Same fix already applied in
        // PayrollAttendanceSyncService.syncFromHrms for the real payroll-attendance
        // aggregation; this read-only review-summary endpoint queries the legacy table
        // independently and never got it. Last write wins per date (see that method's
        // javadoc for why); any record without a date is kept as-is.
        for (Map.Entry<String, List<AttendanceRecord>> entry : byEmp.entrySet()) {
            List<AttendanceRecord> raw = entry.getValue();
            Map<LocalDate, AttendanceRecord> byDate = new LinkedHashMap<>();
            List<AttendanceRecord> deduped = new ArrayList<>();
            for (AttendanceRecord r : raw) {
                if (r.getAttendanceDate() != null) byDate.put(r.getAttendanceDate(), r);
                else deduped.add(r);
            }
            deduped.addAll(byDate.values());
            entry.setValue(deduped);
        }

        // "Inactive" is never a real Employee.status value (7 real values exist — see
        // com.ofps.common.EmployeeStatuses), so this filter previously excluded no one by
        // status, and never checked isDeleted either — a soft-deleted or Terminated
        // employee still showed up in the attendance review summary. Same bug class as
        // AdminPayrollController's /process fix; this endpoint never got it.
        // BuG-005: the roster for THIS cycle - the same one the attendance template, the Excel/HRMS sync
        // and the upload's completeness guard use (ActiveRoster). A status-only filter listed people who
        // joined after the cycle closed or left before it opened, so HR saw more employees than were in
        // the uploaded sheet.
        List<Employee> employees = com.ofps.common.ActiveRoster.list(employeeRepo, start, end);

        // Fallback source for months whose day-level legacy rows are empty (found
        // 2026-09-03: Jan–Apr 2026 all read 0 present / 0 absent here for every
        // employee despite having real, PAID payroll runs with real gross/LOP
        // figures — attendance_records is only ever written by the live stub/HRMS
        // sync path, so historical months whose attendance was backfilled straight
        // into PayrollAttendanceRecord, or synced via the Excel-fallback path which
        // never touches this legacy table at all, never had day-level rows to begin
        // with). Same aggregate table the HR Dashboard's "Attendance" card already
        // reads (2026-08-17 fix) — reused here, not a second implementation.
        Optional<com.ofps.model.PayrollRun> runForPeriod = payrollRunRepository.findByCycleStartAndCycleEnd(start, end);
        Map<String, com.ofps.model.PayrollAttendanceRecord> aggByEmp = runForPeriod
                .map(run -> payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(run.getId()))
                .orElseGet(List::of)
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        com.ofps.model.PayrollAttendanceRecord::getEmployeeId, r -> r, (a, b) -> b));
        // Second-tier fallback: a handful of early-2026 runs (backfilled by
        // V71__realistic_jan_to_jul_payroll_variation.sql for demo purposes) have real
        // computed payroll — real gross/LOP on real payslips — but never got
        // PayrollAttendanceRecord rows at all, only the payroll computation's own
        // per-employee record. That still carries the real presentDays/lopDays payroll
        // actually used, so it's a legitimate source, just coarser (no absent/late/half
        // breakdown, only the LOP-days total).
        Map<String, com.ofps.model.PayrollRecord> payrollRecByEmp = runForPeriod
                .map(run -> payrollRecordRepository.findByRunId(run.getId()))
                .orElseGet(List::of)
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        com.ofps.model.PayrollRecord::getEmployeeId, r -> r, (a, b) -> b));

        List<Map<String, Object>> result = new ArrayList<>();
        boolean runExistsForPeriod = runForPeriod.isPresent();

        for (Employee emp : employees) {
            List<AttendanceRecord> records = byEmp.getOrDefault(emp.getEmployeeId(), Collections.emptyList());

            // Priority fix (found 2026-09-04, comparing this endpoint's numbers against
            // the real PAID payroll register month-by-month — every one of Jan-Aug 2026
            // had at least one employee where this page's LOP disagreed with what
            // payroll actually paid, e.g. May's Thanusree Challagundla showed 5 LOP
            // days / ₹10,000 here while her real payslip that month had ZERO LOP).
            // Root cause: this used to prefer raw `attendance_records` (the legacy,
            // run-UNSCOPED table with no FK to any run) over `payroll_attendance_records`
            // (the run-SCOPED table that HR's attendance review/correction screen
            // actually reads and writes — see AttendanceReviewController — and that
            // PayrollAttendanceSyncService populates the instant any real sync,
            // HRMS/stub/Excel, runs for that run). Once a run exists, its own
            // payroll_attendance_records row for an employee IS the reviewed, corrected,
            // locked attendance that was actually paid on — it must always win over
            // whatever happens to sit in the unscoped legacy table (leftover dev/test
            // syncs for that date range, made at any time, completely unrelated to this
            // run's real review). Raw daily records are now used only as a last resort,
            // and only within a period that actually has a run — for a period with NO
            // run at all (e.g. a deleted run) they're orphaned test data, not real
            // attendance for anything payroll ever computed, so they're not shown at all
            // rather than rendering a fabricated attendance percentage.
            com.ofps.model.PayrollAttendanceRecord agg = aggByEmp.get(emp.getEmployeeId());
            com.ofps.model.PayrollRecord payrollRec = (agg == null) ? payrollRecByEmp.get(emp.getEmployeeId()) : null;
            boolean fromAggregate = agg != null;
            boolean fromPayrollRecord = !fromAggregate && payrollRec != null;
            boolean fromDaily = !fromAggregate && !fromPayrollRecord && runExistsForPeriod && !records.isEmpty();
            if (!fromDaily) records = Collections.emptyList();

            // presentDays carries half-days (a half-day adds 0.5): rounding it to a whole number made this page say
            // 23 where the Manager and Employee pages (and the pay run) say 22.5, and skewed Attendance %.
            double presentDays;
            long lateDays, halfDays, weekOffDays;
            Double absentDays;   // paid leave: can carry halves (a paid half-day adds 0.5); null = unknown
            double lopDays;
            // The run's stored working-day count can be stale or calendar-based (an upload made before a holiday
            // was added, or a figure of 30/31 on a seeded or backfilled month) and then disagrees with the
            // "Working Days" card on this very page. Show the SMALLER of the two: a sheet may mark more holidays
            // than the calendar knows, but it can never have more working days than the calendar allows.
            int effectiveWorkingDays = (fromAggregate && agg.getTotalWorkingDays() != null)
                    ? Math.min(agg.getTotalWorkingDays(), workingDays) : workingDays;
            double storedPresent = 0;
            if (fromAggregate) {
                // No day-level breakdown exists for these — only the run's own aggregate
                // totals (what payroll actually computed on and locked).
                storedPresent = agg.getPresentDays() != null ? agg.getPresentDays() : 0;
                absentDays  = agg.getAbsentDays()  != null ? agg.getAbsentDays()  : 0;
                // Present can never exceed the working days left after LOP and paid leave (HR-ATT-002, same rule as
                // the payroll-record tier below); the row is still flagged when the stored figure was higher.
                presentDays = com.ofps.common.PayrollRecordAttendance.presentWithinWorkingDays(
                        storedPresent,
                        (agg.getLopDays() != null ? agg.getLopDays() : 0.0) + absentDays,
                        effectiveWorkingDays);
                lateDays = 0;
                halfDays    = agg.getHalfDays() != null ? agg.getHalfDays() : 0;
                weekOffDays = (agg.getWeekOffDays() != null ? agg.getWeekOffDays() : 0)
                        + (agg.getPublicHolidayDays() != null ? agg.getPublicHolidayDays() : 0);
                lopDays  = agg.getLopDays() != null ? agg.getLopDays() : 0;
            } else if (fromPayrollRecord) {
                // Coarsest tier: only presentDays/lopDays survive on the payroll
                // computation itself — there is no paid-leave count, so it is unknown
                // (null -> "—" in the UI), never LOP days relabelled as absence.
                lopDays     = payrollRec.getLopDays() != null ? payrollRec.getLopDays() : 0;
                // HR-ATT-002: seeded months store calendar "days paid" (30/31); show present days on the
                // working-day basis the card above uses, never more than the working days.
                presentDays = com.ofps.common.PayrollRecordAttendance
                        .presentWithinWorkingDays(payrollRec.getPresentDays(), lopDays, workingDays);
                absentDays  = null;
                lateDays = 0; halfDays = 0; weekOffDays = 0;
            } else if (fromDaily) {
                presentDays = records.stream().filter(r -> "Present".equalsIgnoreCase(r.getStatus())).count();
                absentDays  = (double) records.stream().filter(r -> "Absent".equalsIgnoreCase(r.getStatus())).count();
                lateDays    = records.stream().filter(r -> "Late".equalsIgnoreCase(r.getStatus())).count();
                halfDays    = records.stream().filter(r -> "Half-Day".equalsIgnoreCase(r.getStatus())).count();
                weekOffDays = records.stream().filter(r ->
                        "Week Off".equalsIgnoreCase(r.getStatus()) || "Public Holiday".equalsIgnoreCase(r.getStatus())).count();
                // LOP = half-days at 0.5 each (a half-day's other half is LOP); 'Absent' is paid leave
                // and never loses pay (HRMS marks a loss-of-pay day as LOP, not as absent); divisor is calendar days in the
                // PAY MONTH (CLAUDE.md §6.2 — LopCalculator is the single authoritative
                // entry point). This used to divide by `cycleDays` (the 21st-20th cycle
                // SPAN, e.g. 31 for Jun/Aug/Sep/Nov/Feb regardless of that month's actual
                // length), which silently mismatched the real payslip LOP for any pay
                // month whose length differs from its cycle span — fixed 2026-08-11.
                long lopRows = records.stream().filter(r -> "LOP".equalsIgnoreCase(r.getStatus())).count();
                lopDays = lopRows + halfDays * 0.5;
            } else {
                // No run for this period at all (or a run with nothing synced/computed
                // yet) — nothing authoritative to show. Do NOT fall back to orphaned
                // legacy daily records; they may be leftover test data from a run that
                // no longer exists (see: a Sept 2026 run was deleted this week, but its
                // stub-sync'd attendance_records rows stayed behind and, before this fix,
                // rendered as a fabricated "105% attendance" for every employee).
                presentDays = 0; absentDays = 0.0; lateDays = 0; halfDays = 0; weekOffDays = 0; lopDays = 0;
            }

            // The gross that month was paid on: an increment approved for a LATER cycle must not change what an
            // earlier month's LOP amount shows here (CompensationResolver; unchanged when no later increment exists).
            double gross     = com.ofps.common.Money.dbl(compensationResolver.monthlyGrossFor(emp, start));
            double lopAmount = lopCalculator.calculate(gross, lopDays, monthNum, payYear);
            // presentDays means two different things depending on the tier: a real
            // working-day count (daily records / PayrollAttendanceRecord) belongs over
            // workingDays, but PayrollRecord.presentDays is "days PAID" — cycleDays minus
            // LOP, a calendar-day figure that includes weekends/holidays — so dividing
            // that by the working-day count alone overshoots 100% (e.g. 31/20 → 155%).
            // Attendance % = present / (present + paid leave + LOP): the one rule used on every screen (BUG-001).
            // It used to be present / working days, which showed 105% when present exceeded the working days
            // (HR-ATT-001) and 74.2% for a full month on the payroll-record tier (BUG-011). Paid leave is unknown
            // (null) on the payroll-record tier and counts as 0 there.
            double paidLeaveForPct = absentDays != null ? absentDays : 0.0;
            double attBasis = presentDays + lateDays + paidLeaveForPct + lopDays;
            double attPct   = attBasis > 0
                    ? Math.round((presentDays + lateDays) * 1000.0 / attBasis) / 10.0 : 0.0;
            // HR-ATT-001: present days above the working days of the cycle cannot be right (a day marked P on a
            // holiday or week-off, or a stale working-day count). Show the numbers as they are, but flag the row.
            // Not checked on the payroll-record tier: its present figure can be a calendar 'days paid' count (seeded
            // months) and is not comparable with working days.
            // Compared with this row's own working days (a sheet can mark more holidays than the calendar knows).
            int rowWorkingDays = effectiveWorkingDays;
            double flagPresent = fromAggregate ? storedPresent : presentDays;
            boolean presentExceedsWorkingDays = !fromPayrollRecord && (flagPresent + lateDays) > rowWorkingDays;

            // Per-day tile list sorted by date — empty when falling back to the
            // aggregate, since that table has no day-level granularity to show.
            List<Map<String, Object>> dailyRecords = new ArrayList<>();
            for (AttendanceRecord r : records) {
                if (r.getAttendanceDate() == null) continue;
                Map<String, Object> day = new LinkedHashMap<>();
                day.put("id", r.getId());
                day.put("date", r.getAttendanceDate().toString());
                day.put("status", r.getStatus());
                day.put("source", r.getSource());
                day.put("remarks", r.getRemarks());
                dailyRecords.add(day);
            }
            dailyRecords.sort(java.util.Comparator.comparing(d -> (String) d.get("date")));

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("employeeId",          emp.getEmployeeId());
            item.put("employeeName",         emp.getName());
            item.put("department",           emp.getDepartment());
            item.put("salary",               gross);
            item.put("presentDays",          presentDays);
            item.put("absentDays",           absentDays);
            item.put("lateDays",             lateDays);
            item.put("halfDays",             halfDays);
            item.put("weekOffDays",          weekOffDays);
            item.put("lopDays",              lopDays);
            item.put("lopAmount",            lopAmount);
            item.put("workingDaysInPeriod",  workingDays);
            item.put("workingDays",          rowWorkingDays);
            item.put("cycleDays",            cycleDays);
            item.put("attendancePercentage", attPct);
            item.put("hasIssues",            lopDays > 0 || presentExceedsWorkingDays);   // paid leave is allocated leave, not an issue
            item.put("presentExceedsWorkingDays", presentExceedsWorkingDays);
            item.put("totalRecords",         records.size());
            item.put("dailyRecords",         dailyRecords);
            // Lets the UI say "day-by-day view not available for this period" instead
            // of silently showing an empty expand for a month that really did run.
            item.put("dataSource", fromAggregate ? "PAYROLL_AGGREGATE"
                    : fromPayrollRecord ? "PAYROLL_RECORD"
                    : fromDaily ? "DAILY_RECORDS" : "NO_RUN");
            result.add(item);
        }

        return ResponseEntity.ok(result);
    }

    /**
     * GET /api/attendance/validate?payMonth=January&payYear=2026
     * Completeness check: which active employees are missing attendance records for the cycle.
     * Used as pre-flight before HR approves the period.
     */
    @GetMapping("/validate")
    public ResponseEntity<Map<String, Object>> validateCompleteness(
            @RequestParam String payMonth,
            @RequestParam int payYear) {

        int monthNum = calculator.getMonthNumber(payMonth);
        LocalDate cycleStart = calculator.getPayPeriodStart(monthNum, payYear);
        LocalDate cycleEnd   = calculator.getPayPeriodEnd(monthNum, payYear);
        int workingDays = calculator.getWorkingDaysInPeriod(monthNum, payYear);

        // See getReviewSummary() above — same "Inactive" is never a real status bug.
        List<Employee> activeEmployees = com.ofps.common.ActiveRoster.list(employeeRepo, cycleStart, cycleEnd);

        List<Map<String, Object>> missing = new ArrayList<>();
        List<Map<String, Object>> complete = new ArrayList<>();

        for (Employee emp : activeEmployees) {
            List<AttendanceRecord> records = attendanceRepo.findByEmployeeId(emp.getEmployeeId());

            // An employee is "complete" if they have at least one attendance record
            // with days that cover the cycle period
            boolean hasRecord = !records.isEmpty();
            double totalPresent = records.stream()
                    .mapToDouble(r -> r.getPresentDays() != null ? r.getPresentDays() : 0).sum();
            double totalLop = records.stream()
                    .mapToDouble(r -> r.getLopDays() != null ? r.getLopDays() : 0).sum();

            Map<String, Object> empEntry = new LinkedHashMap<>();
            empEntry.put("employeeId", emp.getEmployeeId());
            empEntry.put("employeeName", emp.getName());
            empEntry.put("department", emp.getDepartment());
            empEntry.put("presentDays", totalPresent);
            empEntry.put("lopDays", totalLop);

            if (!hasRecord) {
                empEntry.put("issue", "No attendance records found for this period");
                missing.add(empEntry);
            } else {
                complete.add(empEntry);
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("payMonth", payMonth);
        result.put("payYear", payYear);
        result.put("periodLabel", calculator.getPayPeriodLabel(monthNum, payYear));
        result.put("cycleStart", cycleStart.toString());
        result.put("cycleEnd", cycleEnd.toString());
        result.put("workingDays", workingDays);
        result.put("totalActiveEmployees", activeEmployees.size());
        result.put("completeCount", complete.size());
        result.put("missingCount", missing.size());
        result.put("isComplete", missing.isEmpty());
        result.put("missingEmployees", missing);
        return ResponseEntity.ok(result);
    }

    /**
     * DELETE /api/attendance/record/{id}
     * HR deletes a single daily attendance record.
     */
    @DeleteMapping("/record/{id}")
    public ResponseEntity<Map<String, Object>> deleteRecord(@PathVariable Long id) {
        if (!attendanceRepo.existsById(id)) {
            return ResponseEntity.status(404).body(Map.of("success", false, "message", "Record not found"));
        }
        attendanceRepo.deleteById(id);
        return ResponseEntity.ok(Map.of("success", true, "message", "Record deleted"));
    }

    /**
     * GET /api/attendance/history
     * All attendance periods (history tab).
     */
    @GetMapping("/history")
    public ResponseEntity<List<Map<String, Object>>> getHistory() {
        List<AttendancePeriod> periods = periodRepo.findAllByOrderByPayYearDescPayMonthDesc();
        List<Map<String, Object>> result = new ArrayList<>();
        for (AttendancePeriod p : periods) {
            int monthNum = calculator.getMonthNumber(p.getPayMonth());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("payMonth", p.getPayMonth());
            item.put("payYear", p.getPayYear());
            item.put("periodLabel", calculator.getPayPeriodLabel(monthNum, p.getPayYear()));
            item.put("workingDays", p.getWorkingDaysInPeriod());
            LocalDate sal = p.getSalaryDay();
            item.put("salaryDay", sal != null ? sal.toString() : null);
            item.put("salaryDayFormatted", sal != null
                    ? sal.format(DateTimeFormatter.ofPattern("dd MMM yyyy", java.util.Locale.ENGLISH)) +
                      " (" + calculator.getDayOfWeekName(sal) + ")" : null);
            item.put("status", p.getStatus());
            item.put("syncedAt", p.getSyncedAt());
            item.put("syncedBy", p.getSyncedBy());
            item.put("approvedAt", p.getApprovedAt());
            item.put("approvedBy", p.getApprovedBy());
            result.add(item);
        }
        return ResponseEntity.ok(result);
    }
}
