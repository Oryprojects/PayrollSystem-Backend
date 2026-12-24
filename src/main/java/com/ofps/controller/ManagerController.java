package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.model.AttendancePeriod;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.User;
import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.PayPeriodCalculator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.time.Month;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/manager")
@PreAuthorize("@authz.hasAnyRole(authentication,'MANAGER','ADMIN')")
public class ManagerController {

    @Autowired
    private com.ofps.service.EmployeeAttendanceDaysService attendanceDaysService;


    @Autowired private EmployeeRepository         employeeRepository;
    @Autowired private UserRepository             userRepository;
    @Autowired private AttendanceRecordRepository attendanceRecordRepository;
    @Autowired private AttendancePeriodRepository attendancePeriodRepository;
    @Autowired private PayslipRepository          payslipRepository;
    @Autowired private PayPeriodCalculator        payPeriodCalculator;
    @Autowired private PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;
    @Autowired private PayrollRunRepository payrollRunRepository;
    @Autowired private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;
    @Autowired private com.ofps.repository.AttendanceFlagRepository attendanceFlagRepository;
    @Autowired private com.ofps.service.NotificationService notificationService;
    @Autowired private com.ofps.repository.CompanySettingsRepository companySettingsRepository;

    // ─── Auth helper ──────────────────────────────────────────────────────────

    private String getManagerEmail(Principal principal) {
        if (principal == null) return null;
        return userRepository.findByUsername(principal.getName())
                .map(User::getEmail).orElse(null);
    }

    private List<Employee> getTeam(String managerEmail) {
        if (managerEmail == null || managerEmail.isBlank()) return List.of();
        Set<Employee> team = new LinkedHashSet<>();
        team.addAll(employeeRepository.findByReportingManagerIgnoreCase(managerEmail));
        Employee mgr = employeeRepository.findByEmailIgnoreCase(managerEmail).orElse(null);
        if (mgr != null) {
            if (mgr.getEmployeeId() != null && !mgr.getEmployeeId().isBlank()) {
                team.addAll(employeeRepository.findByReportingManagerIgnoreCase(mgr.getEmployeeId()));
            }
            if (mgr.getName() != null && !mgr.getName().isBlank()) {
                team.addAll(employeeRepository.findByReportingManagerIgnoreCase(mgr.getName()));
            }
        }
        return team.stream()
                .filter(e -> !Boolean.TRUE.equals(e.getIsDeleted()))
                .collect(Collectors.toList());
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  DASHBOARD
    // ═══════════════════════════════════════════════════════════════════════════

    @GetMapping("/dashboard/stats")
    public ResponseEntity<Map<String, Object>> getDashboardStats(Principal principal) {
        String email = getManagerEmail(principal);
        if (email == null) return ResponseEntity.badRequest().build();

        List<Employee> team = getTeam(email);
        int teamSize = team.size();
        Set<String> teamIds = team.stream().map(Employee::getEmployeeId).collect(Collectors.toSet());

        LocalDate today    = LocalDate.now();
        String curMonth    = today.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH);
        int    curYear     = today.getYear();

        // Attendance — sourced from the MOST RECENT payroll run's synced attendance
        // (PayrollAttendanceRecord), filtered to this manager's direct reports. The
        // legacy query this replaced matched on AttendanceRecord.cycle (an
        // AttendanceCycle association from the pre-redesign attendance model) against
        // the CURRENT calendar month — nothing in the live HRMS-sync/Excel-fallback
        // pipeline (PayrollAttendanceSyncService) ever writes that association, so it
        // was always empty. PayrollAttendanceRecord is what both sync paths actually
        // populate and what payroll is actually computed from.
        // Never surface a run whose attendance cycle hasn't actually finished yet —
        // same fix as the admin/HR dashboards (found 2026-09-01): something outside
        // this app kept creating/advancing a September run while today is still only
        // 1 Sep, well before that cycle's own 20 Sep close.
        java.time.LocalDate todayForCycleGuard = java.time.LocalDate.now();
        // findAllOrderByYearDesc only orders by year — ties within a year fall back to
        // whatever order the DB happens to return, which isn't guaranteed to be month-
        // descending. The "last PAID run" pick below (for Team Net Pay) depends on
        // strict chronological order, same fix as Admin's/HR's dashboard controllers.
        List<PayrollRun> allRuns = payrollRunRepository.findAllOrderByYearDesc().stream()
                .sorted(Comparator
                        .comparingInt(PayrollRun::getYear)
                        .thenComparingInt((PayrollRun r) -> monthNumber(r.getMonth()))
                        .reversed())
                .filter(r -> r.getCycleEnd() == null || !r.getCycleEnd().isAfter(todayForCycleGuard))
                .toList();
        PayrollRun lastSyncedRun = null;
        List<PayrollAttendanceRecord> teamAttendance = List.of();
        for (PayrollRun r : allRuns) {
            List<PayrollAttendanceRecord> recs = payrollAttendanceRecordRepository
                    .findByRunIdAndDeletedFalse(r.getId()).stream()
                    .filter(rec -> teamIds.contains(rec.getEmployeeId()))
                    .toList();
            if (!recs.isEmpty()) {
                lastSyncedRun = r;
                teamAttendance = recs;
                break;
            }
        }

        double presentTotal = 0, absentTotal = 0, lopTotal = 0, totalWorkingDays = 0;
        for (PayrollAttendanceRecord r : teamAttendance) {
            presentTotal += r.getPresentDays() != null ? r.getPresentDays() : 0;
            absentTotal  += r.getAbsentDays()  != null ? r.getAbsentDays()  : 0;
            lopTotal     += r.getLopDays()     != null ? r.getLopDays()     : 0;
            totalWorkingDays += r.getTotalWorkingDays() != null ? r.getTotalWorkingDays() : 0;
        }
        int withData = teamAttendance.size();

        // Team members with no row in that run are "pending sync"
        int pendingSync = teamSize - withData;

        // Rate = present / totalWorkingDays (matches the admin/HR dashboards' own
        // methodology). Previously divided by (present + absent) only, silently
        // excluding LOP from the denominator entirely — inflated the rate whenever any
        // LOP existed. Found 2026-09-01 alongside the same paid-leave-not-shown gap.
        double attendanceRate = totalWorkingDays > 0
                ? Math.min(100.0, (presentTotal / totalWorkingDays) * 100.0) : 0.0;

        // Latest payroll total — the last genuinely PAID run, not lastSyncedRun (which
        // only requires synced attendance and can still be sitting in DRAFT/PROCESSING/
        // MANAGER_REVIEW). Found 2026-09-10: keying this off lastSyncedRun showed the
        // newest synced-but-not-yet-paid cycle's ₹0/"0 payslips" here — no Payslip rows
        // exist until a run reaches PAYMENT_INITIATED/PAID — inconsistent with what the
        // Admin/HR dashboards showcase as "the last payroll," which only ever surfaces a
        // finished, immutable PAID result. Matches that same pattern here.
        PayrollRun lastPaidRun = allRuns.stream()
                .filter(r -> r.getStatus() == PayrollRunStatus.PAID)
                .findFirst()
                .orElse(null);
        String payMonth = lastPaidRun != null ? lastPaidRun.getMonth()
                : today.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH);
        int payYear = lastPaidRun != null ? lastPaidRun.getYear() : curYear;
        List<String> empIds = team.stream().map(Employee::getEmployeeId).collect(Collectors.toList());
        // Exact sum (BigDecimal, 2 dp): this used to be summed as doubles and then rounded to whole rupees, so the card
        // could not match the Team Payslips page, which adds up the same payslips to the paisa (MGR-DASH-001).
        java.math.BigDecimal totalNetPay = java.math.BigDecimal.ZERO;
        int payslipsFound  = 0;
        Map<String, Payslip> slipsByEmployee = payslipsByEmployee(payMonth, payYear);   // one query, not one per member
        for (String id : empIds) {
            Payslip ps = slipsByEmployee.get(id);
            if (ps != null) {
                if (ps.getNetSalary() != null) totalNetPay = totalNetPay.add(ps.getNetSalary());
                payslipsFound++;
            }
        }

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("teamSize",       teamSize);
        // One decimal, not whole days: half-day attendance exists, and the per-employee
        // table shows 18.5 / 1.5 etc., so whole-day rounding made the cards disagree with it.
        stats.put("presentTotal",   Math.round(presentTotal * 10.0) / 10.0);
        stats.put("absentTotal",    Math.round(absentTotal * 10.0) / 10.0);
        stats.put("lopTotal",       Math.round(lopTotal * 10.0) / 10.0);
        stats.put("attendanceRate", Math.round(attendanceRate * 10.0) / 10.0);
        stats.put("pendingSync",    pendingSync);
        // currentMonth drives the "{month} overview" / "Team This Month — {month}"
        // headers — must track the same cycle-guarded lastSyncedRun as
        // attendancePeriod below, not raw today.getMonth(). Found 2026-09-01: this
        // still said "September" while every figure under it (from the guarded
        // lastSyncedRun) correctly showed August's real numbers — the header and the
        // data it labeled disagreed with each other.
        stats.put("currentMonth",   lastSyncedRun != null ? lastSyncedRun.getMonth() : curMonth);
        stats.put("attendancePeriod", lastSyncedRun != null
                ? lastSyncedRun.getMonth() + " " + lastSyncedRun.getYear() : null);
        stats.put("totalNetPay",    totalNetPay.setScale(2, java.math.RoundingMode.HALF_UP).doubleValue());
        stats.put("payslipsFound",  payslipsFound);
        // The pay month Team Net Pay belongs to. It is the last PAID run, which can differ from the attendance month the
        // other cards show, so the dashboard labels it and Team Payslips opens on the same month (MGR-DASH-001).
        stats.put("netPayMonth",    payMonth);
        stats.put("netPayYear",     payYear);
        stats.put("netPayPeriod",   payMonth + " " + payYear);
        return ResponseEntity.ok(stats);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  TEAM
    // ═══════════════════════════════════════════════════════════════════════════

    @GetMapping("/team")
    public ResponseEntity<List<Map<String, Object>>> getMyTeam(Principal principal) {
        String email = getManagerEmail(principal);
        if (email == null) return ResponseEntity.badRequest().build();

        List<Employee> team = getTeam(email);
        List<Map<String, Object>> result = new ArrayList<>();

        for (Employee emp : team) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("employeeId",   emp.getEmployeeId());
            m.put("name",         emp.getName());
            m.put("email",        emp.getEmail());
            m.put("phone",        emp.getPhone());
            m.put("department",   emp.getDepartment());
            m.put("designation",  emp.getDesignation() != null ? emp.getDesignation() : emp.getRole());
            m.put("employmentType", emp.getEmploymentType());
            m.put("status",       emp.getStatus());
            m.put("joinDate",     emp.getJoinDate());
            m.put("workLocation", emp.getWorkLocation());
            m.put("workState",    emp.getWorkState());
            m.put("profilePicture", emp.getProfilePicture());
            result.add(m);
        }
        return ResponseEntity.ok(result);
    }

    @GetMapping("/team/{empId}")
    public ResponseEntity<Map<String, Object>> getTeamMember(
            @PathVariable String empId, Principal principal) {
        String email = getManagerEmail(principal);
        if (email == null) return ResponseEntity.badRequest().build();

        Employee emp = employeeRepository.findByEmployeeId(empId).orElse(null);
        if (emp == null || !email.equalsIgnoreCase(emp.getReportingManager())
                || Boolean.TRUE.equals(emp.getIsDeleted())) {
            return ResponseEntity.notFound().build();
        }

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeId",     emp.getEmployeeId());
        m.put("name",           emp.getName());
        m.put("email",          emp.getEmail());
        m.put("phone",          emp.getPhone());
        m.put("department",     emp.getDepartment());
        m.put("designation",    emp.getDesignation() != null ? emp.getDesignation() : emp.getRole());
        m.put("employmentType", emp.getEmploymentType());
        m.put("status",         emp.getStatus());
        m.put("joinDate",       emp.getJoinDate());
        m.put("probationEndDate", emp.getProbationEndDate());
        m.put("workLocation",   emp.getWorkLocation());
        m.put("workState",      emp.getWorkState());
        m.put("gender",         emp.getGender());
        m.put("dateOfBirth",    emp.getDateOfBirth());
        m.put("bloodGroup",     emp.getBloodGroup());
        m.put("nationality",    emp.getNationality());
        m.put("address",        emp.getAddress());
        m.put("profilePicture", emp.getProfilePicture());
        m.put("salary",         emp.getSalary());
        m.put("annualCtc",      emp.getAnnualCtc());
        // Bank / statutory — omitted intentionally (manager scope)
        return ResponseEntity.ok(m);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  ATTENDANCE
    // ═══════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    @GetMapping("/team/attendance")
    public ResponseEntity<List<Map<String, Object>>> getTeamAttendance(
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Integer year,
            Principal principal) {

        String email = getManagerEmail(principal);
        if (email == null) return ResponseEntity.badRequest().build();

        LocalDate today = LocalDate.now();
        int m = month != null ? month : today.getMonthValue();
        int y = year  != null ? year  : today.getYear();
        String monthName = Month.of(m).getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH);

        List<Employee> team = getTeam(email);

        // Period-level sync metadata
        Optional<AttendancePeriod> periodOpt = attendancePeriodRepository
                .findByPayMonthAndPayYear(monthName, y);
        String periodSyncSource = periodOpt.map(AttendancePeriod::getSyncSource).orElse(null);
        String periodStatus     = periodOpt.map(AttendancePeriod::getStatus).orElse("NOT_SYNCED");

        LocalDate periodStart = payPeriodCalculator.getPayPeriodStart(m, y);
        LocalDate periodEnd   = payPeriodCalculator.getPayPeriodEnd(m, y);
        int workingDaysFallback = payPeriodCalculator.getWorkingDaysInPeriod(m, y);
        int cycleDaysFallback   = (int) java.time.temporal.ChronoUnit.DAYS.between(periodStart, periodEnd) + 1;

        // Per-employee attendance for the requested month — sourced from the PayrollRun
        // matching that month's PayrollAttendanceRecord rows, not the legacy daily
        // attendance_records/AttendanceCycle model. Same root cause as the dashboard
        // fix: the live HRMS-sync/Excel-fallback pipeline (PayrollAttendanceSyncService)
        // never writes daily attendance_records rows at all for an Excel-synced run, so
        // this table was empty/stale for the common case regardless of what payroll
        // actually used. AttendancePeriod-based periodStatus/status below is untouched —
        // that's a separate approval-tracking concern, not part of this fix.
        Set<String> teamIds = team.stream().map(Employee::getEmployeeId).collect(Collectors.toSet());
        Optional<PayrollRun> runOpt = payrollRunRepository.findByMonthAndYear(monthName, y);
        // BUG-011: HR finds the run by its cycle dates, so a run whose month/year label does not match the selected
        // month was visible to HR and Admin but not here. Fall back to the same cycle-window lookup.
        if (runOpt.isEmpty()) runOpt = payrollRunRepository.findByCycleStartAndCycleEnd(periodStart, periodEnd);
        Map<String, PayrollAttendanceRecord> recByEmp = new LinkedHashMap<>();
        if (runOpt.isPresent()) {
            for (PayrollAttendanceRecord rec : payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(runOpt.get().getId())) {
                if (teamIds.contains(rec.getEmployeeId())) recByEmp.put(rec.getEmployeeId(), rec);
            }
        }

        // BUG-011: a run can have computed payroll (HR's review shows it) but no attendance rows at all — the
        // Manager page then listed the whole team as "No Data". Same fallback tier HR uses: the run's payroll record.
        Map<String, com.ofps.model.PayrollRecord> payrollRecByEmp = new LinkedHashMap<>();
        if (runOpt.isPresent()) {
            for (com.ofps.model.PayrollRecord pr : payrollRecordRepository.findByRunId(runOpt.get().getId())) {
                if (teamIds.contains(pr.getEmployeeId())) payrollRecByEmp.put(pr.getEmployeeId(), pr);
            }
        }

        // The banner above the table shows this. Same anti-pattern as the per-row
        // status fix above: AttendancePeriod is never written by the modern
        // FSM-driven sync flow, so periodSyncSource/periodStatus stayed null/
        // NOT_SYNCED — and the banner told the manager attendance "hasn't synced
        // yet" — for every real, already-PAID run. Only override once the run
        // actually has synced records (recByEmp non-empty); a run that exists but
        // hasn't been synced yet should still show the "not synced" banner.
        if (!recByEmp.isEmpty() || !payrollRecByEmp.isEmpty()) {
            // What the month was really built from is on the attendance rows (EXCEL_UPLOAD, HRMS, ...), so the commonest
            // value there wins. AttendancePeriod.syncSource cannot say: locking a month writes the constant "AUTO_SYNC"
            // on it whatever the source was, which told the manager that an Excel-uploaded month was "sourced from HRMS
            // API sync". The period's own value is used only when the rows have none (older months: MANUAL_UPLOAD...).
            String fromRows = recByEmp.values().stream()
                    .map(PayrollAttendanceRecord::getSyncSource)
                    .filter(Objects::nonNull)
                    .collect(Collectors.groupingBy(src -> src, LinkedHashMap::new, Collectors.counting()))
                    .entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .map(Map.Entry::getKey).orElse(null);
            if (fromRows != null) {
                periodSyncSource = fromRows;
            } else if (periodSyncSource == null || "AUTO_SYNC".equals(periodSyncSource)) {
                periodSyncSource = recByEmp.isEmpty() ? "PAYROLL_RECORD" : "HRMS";
            }
            if ("NOT_SYNCED".equals(periodStatus)) {
                periodStatus = runOpt.get().getStatus().name();
            }
        }

        List<Map<String, Object>> result = new ArrayList<>();

        for (Employee emp : team) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId",       emp.getEmployeeId());
            row.put("name",             emp.getName());
            row.put("department",       emp.getDepartment());
            row.put("designation",      emp.getDesignation() != null ? emp.getDesignation() : emp.getRole());
            row.put("periodSyncSource", periodSyncSource);
            row.put("periodStatus",     periodStatus);

            PayrollAttendanceRecord rec = recByEmp.get(emp.getEmployeeId());
            // The stored count can be stale or calendar-based and then disagrees with the calendar's working days;
            // never show more working days than the calendar allows (see AttendanceSyncController).
            int workingDays = rec != null && rec.getTotalWorkingDays() != null
                    ? Math.min(rec.getTotalWorkingDays(), workingDaysFallback) : workingDaysFallback;
            int cycleDays   = rec != null && rec.getTotalMonthDays()   != null ? rec.getTotalMonthDays()   : cycleDaysFallback;

            if (rec != null) {
                double absent = rec.getAbsentDays()       != null ? rec.getAbsentDays()        : 0;
                double present = com.ofps.common.PayrollRecordAttendance.presentWithinWorkingDays(
                        rec.getPresentDays() != null ? rec.getPresentDays() : 0.0,
                        (rec.getLopDays() != null ? rec.getLopDays() : 0.0) + absent, workingDays);
                int halfDay  = rec.getHalfDays()          != null ? rec.getHalfDays()          : 0;
                int weekOff  = (rec.getWeekOffDays()      != null ? rec.getWeekOffDays()      : 0)
                             + (rec.getPublicHolidayDays() != null ? rec.getPublicHolidayDays() : 0);
                double lopDays = rec.getLopDays()         != null ? rec.getLopDays()           : 0;
                double pct   = workingDays > 0
                        ? Math.min(100.0, Math.round((present / (double) workingDays) * 1000.0) / 10.0)
                        : 0.0;

                row.put("presentDays",    present);
                // UI-MGR-ATT-004: presentDays above is capped to the working days, which hid a recorded figure that cannot
                // be right (a day marked P on a holiday/week-off, or a stale working-day count). Same rule as the HR page
                // (HR-ATT-001): flag it and say what was recorded. Only on this tier - a payroll record's present figure can
                // be a calendar "days paid" count (seeded months) and is not comparable with working days.
                double recordedPresent = rec.getPresentDays() != null ? rec.getPresentDays() : 0.0;
                row.put("recordedPresentDays",        recordedPresent);
                row.put("presentExceedsWorkingDays",  recordedPresent > workingDays);
                row.put("absentDays",     absent);
                row.put("lateDays",       0);   // no "late" concept in the real cycle-based model
                row.put("halfDays",       halfDay);
                row.put("weekOffDays",    weekOff);
                row.put("lopDays",        lopDays);
                row.put("elDays",         0);
                row.put("otHours",        0);
                row.put("attendanceRate", pct);
                row.put("workingDays",    workingDays);
                row.put("cycleDays",      cycleDays);
                row.put("totalRecords",   1);
                row.put("hasData",        true);
                row.put("source",         rec.getSyncSource());
            } else if (payrollRecByEmp.containsKey(emp.getEmployeeId())) {
                com.ofps.model.PayrollRecord pr = payrollRecByEmp.get(emp.getEmployeeId());
                double lopDays = pr.getLopDays()     != null ? pr.getLopDays()     : 0;
                // HR-ATT-002: never show more present days than working days (seeded months store calendar days paid)
                double present = com.ofps.common.PayrollRecordAttendance.presentWithinWorkingDays(pr.getPresentDays(), lopDays, workingDays);
                double pct = present + lopDays > 0
                        ? Math.min(100.0, Math.round((present / (present + lopDays)) * 1000.0) / 10.0) : 0.0;
                row.put("presentDays",    present);
                // no "absentDays": a payroll record has no paid-leave count, so it is unknown ("—"), not a made-up 0
                row.put("lateDays",       0);
                row.put("halfDays",       0);
                row.put("weekOffDays",    0);
                row.put("lopDays",        lopDays);
                row.put("elDays",         0);
                row.put("otHours",        0);
                row.put("attendanceRate", pct);
                row.put("workingDays",    workingDays);
                row.put("cycleDays",      cycleDays);
                row.put("totalRecords",   1);
                row.put("hasData",        true);
                row.put("source",         "PAYROLL_RECORD");
            } else {
                row.put("presentDays",    0);
                row.put("absentDays",     0);
                row.put("lateDays",       0);
                row.put("halfDays",       0);
                row.put("weekOffDays",    0);
                row.put("lopDays",        0);
                row.put("elDays",         0);
                row.put("otHours",        0);
                row.put("attendanceRate", 0.0);
                row.put("workingDays",    workingDays);
                row.put("cycleDays",      cycleDays);
                row.put("totalRecords",   0);
                row.put("hasData",        false);
                row.put("source",         null);
            }
            // The dashboard/attendance-table status pill reads this ("Approved" /
            // "Pending" / "Paid" / falls back to "No Data"). Previously derived solely
            // from the legacy AttendancePeriod row, which the modern per-run sync flow
            // never writes to — so periodStatus was always NOT_SYNCED and this was null
            // for every row of every real (FSM-driven) run, PAID included (found
            // 2026-09-07 alongside the identical bug on the HR Attendance page's status
            // pill). Prefer the real run's FSM status when one exists for this period.
            row.put("status", attendanceStatusLabel(periodStatus, Boolean.TRUE.equals(row.get("hasData")),
                    runOpt.map(PayrollRun::getStatus).orElse(null)));
            result.add(row);
        }
        return ResponseEntity.ok(result);
    }

    // Attendance approval is period-level (see AttendancePeriod.status / PayrollRun.status),
    // not per-employee, so every row for a given period shares the same label here.
    private static String attendanceStatusLabel(String periodStatus, boolean hasData, PayrollRunStatus runStatus) {
        if (!hasData) return null;
        if (runStatus != null) {
            if (runStatus == PayrollRunStatus.PAID) return "Paid";
            if (runStatus == PayrollRunStatus.ATTENDANCE_LOCKED || runStatus == PayrollRunStatus.PROCESSING
                    || runStatus == PayrollRunStatus.COMPUTED || runStatus == PayrollRunStatus.MANAGER_REVIEW
                    || runStatus == PayrollRunStatus.APPROVED || runStatus == PayrollRunStatus.PAYMENT_INITIATED) {
                return "Approved";
            }
            return "Pending"; // DRAFT or ATTENDANCE_REVIEW
        }
        // No run exists for this period (e.g. an old Excel-imported period that
        // predates the FSM) — fall back to the legacy period record.
        if ("APPROVED".equals(periodStatus)) return "Approved";
        if ("SUBMITTED_FOR_APPROVAL".equals(periodStatus) || "PENDING_REVIEW".equals(periodStatus)) return "Pending";
        return null;
    }

    /** One direct report's attendance for one pay month, day by day (same view as HR's and the employee's own). */
    @Transactional(readOnly = true)
    @GetMapping("/team/attendance/days/{empId}")
    public ResponseEntity<?> getTeamMemberAttendanceDays(@PathVariable String empId, @RequestParam Integer month,
                                                         @RequestParam Integer year, Principal principal) {
        String email = getManagerEmail(principal);
        if (email == null) return ResponseEntity.badRequest().build();
        // Same rule as the history endpoint: a direct report that has not been soft-deleted - anyone else is a 404, not a 403.
        Employee emp = employeeRepository.findByEmployeeId(empId).orElse(null);
        if (emp == null || !email.equalsIgnoreCase(emp.getReportingManager()) || Boolean.TRUE.equals(emp.getIsDeleted())) {
            return ResponseEntity.notFound().build();
        }
        if (month < 1 || month > 12) return ResponseEntity.badRequest().body(Map.of("message", "month must be between 1 and 12"));
        return ResponseEntity.ok(attendanceDaysService.view(emp, month, year, true));
    }

    @Transactional(readOnly = true)
    @GetMapping("/team/attendance/history/{empId}")
    public ResponseEntity<List<Map<String, Object>>> getEmployeeAttendanceHistory(
            @PathVariable String empId, Principal principal) {

        String email = getManagerEmail(principal);
        if (email == null) return ResponseEntity.badRequest().build();

        // isDeleted is checked here to match getTeamMember() — found 2026-08-21: this
        // endpoint (and getEmployeePayslips, same fix below) only checked reportingManager,
        // so a manager could still pull attendance history for a soft-deleted former direct
        // report even though that same employee's Profile tab correctly 404s.
        Employee emp = employeeRepository.findByEmployeeId(empId).orElse(null);
        if (emp == null || !email.equalsIgnoreCase(emp.getReportingManager())
                || Boolean.TRUE.equals(emp.getIsDeleted())) {
            return ResponseEntity.notFound().build();
        }

        String actualEmpId = emp.getEmployeeId();

        // QA bug found 2026-08-21 (Final Phase design audit): this endpoint used to be a
        // 5-tier fallback cascade across PayrollAttendanceRecord (unfiltered by run lock
        // status), two different AttendanceRecord shapes (cycle-aggregate, then daily-
        // grouped), a Payslip fallback (also unfiltered by status), and finally a
        // fabricated "22 present / 1 CL" synthetic row set indistinguishable from real
        // data — the exact dual-store/premature-disclosure/fabricated-data anti-pattern
        // already fixed on the Employee side (EmployeePanelController.
        // buildFormattedAttendanceRecords) but reintroduced here for the Manager's view
        // of a direct report. AttendanceRecord is the "mostly-empty legacy
        // attendance_records table" per that same fix's comment — consolidated to the
        // identical two-tier, Locked-only chain, with a real empty result (no
        // fabrication) when neither source has anything confirmed yet.
        //
        // QA bug found 2026-09-07: that two-tier chain picked ONE source and stopped —
        // "tier 1 non-empty" meant tier 2 was never even queried. PayrollAttendanceRecord
        // only exists for cycles run through the newer FSM (a handful of the most recent
        // months), while Locked Payslips go back to an employee's join date. A manager
        // opening "Attendance Trend (last 6 months)" for someone with years of history
        // still only saw the 2-3 most recent months tier 1 happened to have, with the
        // other, older, real months silently dropped instead of falling back to tier 2 to
        // fill the gap. Fixed by merging both sources keyed by (year, month) — tier 1 wins
        // for any period both sources cover (it's the more detailed, run-linked figure),
        // tier 2 fills in everything tier 1 doesn't have — then sorting the merged result
        // newest-first, matching what the frontend's `slice(0, 6)` "latest N months"
        // logic already assumes about ordering.
        Map<String, Map<String, Object>> byPeriod = new LinkedHashMap<>();

        // 1. PayrollAttendanceRecord, but only for runs that have reached
        // ATTENDANCE_LOCKED or later — a still-DRAFT/under-review cycle is HR's work in
        // progress, not something a manager should see as if it were final.
        List<PayrollAttendanceRecord> parRecs = payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse(actualEmpId);
        if (parRecs.isEmpty() && emp.getId() != null) {
            parRecs = payrollAttendanceRecordRepository.findByEmployeeIdAndDeletedFalse(String.valueOf(emp.getId()));
        }

        for (PayrollAttendanceRecord par : parRecs) {
            PayrollRun run = (par.getRunId() != null) ? payrollRunRepository.findById(par.getRunId()).orElse(null) : null;
            if (run == null || run.getStatus() == null
                    || run.getStatus().ordinal() < PayrollRunStatus.ATTENDANCE_LOCKED.ordinal()) {
                continue;
            }

            String monthName = run.getMonth() != null ? run.getMonth() : "Latest Cycle";
            int year = run.getYear() != null ? run.getYear() : LocalDate.now().getYear();

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month",       monthName);
            row.put("year",        year);
            row.put("presentDays", par.getPresentDays() != null ? par.getPresentDays().doubleValue() : 0.0);
            row.put("absentDays",  par.getAbsentDays() != null ? par.getAbsentDays().doubleValue() : 0.0);
            row.put("lopDays",     par.getLopDays() != null ? par.getLopDays().doubleValue() : 0.0);
            row.put("elDays",      0.0);
            row.put("otHours",     0.0);
            row.put("status",      par.isAnomaly() ? "Anomaly" : "Synced");
            row.put("remarks",     par.getNotes() != null && !par.getNotes().isBlank() ? par.getNotes() : (par.getSyncSource() != null ? par.getSyncSource() + " sync" : "Admin Panel Synced Attendance"));
            byPeriod.put(periodKey(monthName, year), row);
        }

        // 2. Locked payslips — fills in any (year, month) tier 1 doesn't cover. Same
        // Locked-only contract used across the rest of the app.
        List<Payslip> payslips = payslipRepository.findByEmployeeIdAndStatusIn(actualEmpId, Payslip.EMPLOYEE_VISIBLE_STATUSES);
        if (payslips.isEmpty() && emp.getId() != null) {
            payslips = payslipRepository.findByEmployeeIdAndStatusIn(String.valueOf(emp.getId()), Payslip.EMPLOYEE_VISIBLE_STATUSES);
        }
        for (Payslip p : payslips) {
            String key = periodKey(p.getMonth(), p.getYear());
            if (byPeriod.containsKey(key)) continue; // tier 1 already has this period

            int totalWork = p.getWorkingDays() != null ? p.getWorkingDays() : 22;
            double lop = p.getLopDays() != null ? p.getLopDays() : 0;
            // Seeded months keep the pay MONTH's length in workingDays (31), so 31 - 2 LOP read as "29 present" beside
            // 21 working days. Same cap as the employee and HR panels: present never exceeds the cycle's working days.
            double present = com.ofps.common.PayrollRecordAttendance.presentWithinWorkingDays(
                    Math.max(0, totalWork - lop), lop, payPeriodCalculator.workingDaysOf(p.getMonth(), p.getYear()));

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month",       p.getMonth());
            row.put("year",        p.getYear());
            row.put("presentDays", present);
            // No "absentDays" (paid leave): a payslip has no paid-leave count, so it is unknown ("—" in the UI),
            // not a made-up 0 shown beside the LOP figure (BUG-008).
            row.put("lopDays",     lop);
            row.put("elDays",      0.0);
            row.put("otHours",     0.0);
            row.put("status",      "Locked");
            row.put("remarks",     "Payslip processed cycle");
            byPeriod.put(key, row);
        }

        List<Map<String, Object>> result = new ArrayList<>(byPeriod.values());
        result.sort((a, b) -> {
            int yearCmp = Integer.compare((Integer) b.get("year"), (Integer) a.get("year"));
            if (yearCmp != 0) return yearCmp;
            return Integer.compare(monthNumber((String) b.get("month")), monthNumber((String) a.get("month")));
        });
        return ResponseEntity.ok(result);
    }

    /** Stable "year-monthNumber" merge key so PayrollAttendanceRecord and Payslip rows
     *  for the same real period collapse into one entry regardless of which source
     *  supplied them. Falls back to the raw month string for a non-calendar label
     *  (e.g. "Latest Cycle") so it still merges/sorts deterministically. */
    private static String periodKey(String monthName, int year) {
        int m = monthNumber(monthName);
        return year + "-" + (m > 0 ? m : monthName);
    }

    private static int monthNumber(String monthName) {
        if (monthName == null) return -1;
        try {
            return Month.valueOf(monthName.trim().toUpperCase()).getValue();
        } catch (IllegalArgumentException ex) {
            return -1;
        }
    }

    @PostMapping("/team/attendance/flag")
    public ResponseEntity<Map<String, String>> flagAttendance(
            @RequestBody Map<String, String> payload, Principal principal) {

        String managerEmail = getManagerEmail(principal);
        String employeeId   = payload.get("employeeId");
        String month        = payload.get("month");
        String reason       = com.ofps.common.NoteText.limit(payload.get("reason"), "The note");

        if (employeeId == null || managerEmail == null) {
            return ResponseEntity.badRequest().build();
        }

        // Verify the employee belongs to this manager
        Employee emp = employeeRepository.findByEmployeeId(employeeId).orElse(null);
        if (emp == null || !managerEmail.equalsIgnoreCase(emp.getReportingManager())) {
            return ResponseEntity.status(403).build();
        }

        // MGR-ATT-003: the flag is now a stored queue entry HR works from (HR > Attendance Approvals > Flagged by managers),
        // not only a notification. This used to send a notification and confirm "HR team has been notified" with nothing
        // saved, so HR had no list to open. The notification stays as a heads-up.
        if (reason == null || reason.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "A note for HR is required."));
        }
        if (month == null || month.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "The period is required."));
        }
        String emp2 = emp.getName() != null ? emp.getName() : employeeId;
        com.ofps.model.AttendanceFlag flag = new com.ofps.model.AttendanceFlag();
        flag.setEmployeeId(employeeId);
        flag.setEmployeeName(emp2);
        flag.setDepartment(emp.getDepartment());
        flag.setPeriodLabel(month.trim());
        String[] parts = month.trim().split("\\s+");
        if (parts.length == 2) {
            flag.setPeriodMonth(parts[0]);
            try { flag.setPeriodYear(Integer.parseInt(parts[1])); } catch (NumberFormatException ignored) { /* label only */ }
        }
        flag.setManagerEmail(managerEmail);
        flag.setManagerNote(reason.trim());
        flag.setCreatedBy(managerEmail);
        flag = attendanceFlagRepository.save(flag);

        try {
            notificationService.notifyHrTeam(
                    com.ofps.model.NotificationPreference.Category.GENERAL,
                    "Attendance Anomaly Flagged — " + emp2,
                    managerEmail + " flagged " + emp2 + " (" + employeeId + ") for " + month + ": " + reason.trim(),
                    "warning", employeeId);
        } catch (Exception e) {
            // the flag is saved; a mail problem must not turn a recorded flag into a failed request
            System.err.println("[ManagerController] flag heads-up notification failed: " + e.getMessage());
        }

        Map<String, String> resp = new HashMap<>();
        resp.put("message", "Attendance anomaly flagged. It is now in HR's Flagged queue.");
        resp.put("flagId", String.valueOf(flag.getId()));
        return ResponseEntity.ok(resp);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  PAYSLIPS
    // ═══════════════════════════════════════════════════════════════════════════

    /** Every payslip of one pay month keyed by employee id: one query instead of one per team member. */
    private Map<String, Payslip> payslipsByEmployee(String monthName, int year) {
        Map<String, Payslip> byEmployee = new HashMap<>();
        for (Payslip p : payslipRepository.findByMonthAndYear(monthName, year)) {
            if (p.getEmployeeId() != null) byEmployee.putIfAbsent(p.getEmployeeId(), p);
        }
        return byEmployee;
    }

    @GetMapping("/team/payslips")
    public ResponseEntity<List<Map<String, Object>>> getTeamPayslipsSummary(
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Integer year,
            Principal principal) {

        String email = getManagerEmail(principal);
        if (email == null) return ResponseEntity.badRequest().build();

        LocalDate today = LocalDate.now();
        int m = month != null ? month : today.getMonthValue();
        int y = year  != null ? year  : today.getYear();
        String monthName = Month.of(m).getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH);

        List<Employee> team = getTeam(email);
        List<Map<String, Object>> result = new ArrayList<>();
        Map<String, Payslip> slipsByEmployee = payslipsByEmployee(monthName, y);   // one query, not one per member

        for (Employee emp : team) {
            Optional<Payslip> psOpt = Optional.ofNullable(slipsByEmployee.get(emp.getEmployeeId()));

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId",  emp.getEmployeeId());
            row.put("name",        emp.getName());
            row.put("department",  emp.getDepartment());
            row.put("designation", emp.getDesignation() != null ? emp.getDesignation() : emp.getRole());

            if (psOpt.isPresent()) {
                Payslip ps = psOpt.get();
                row.put("month",          ps.getMonth());
                row.put("year",           ps.getYear());
                row.put("grossSalary",    ps.getGrossSalary());
                row.put("netSalary",      ps.getNetSalary());
                row.put("totalDeductions",ps.getTotalDeductions());
                row.put("lopDays",        ps.getLopDays());
                row.put("pf",             ps.getPf());
                row.put("tds",            ps.getTds());
                row.put("status",         ps.getStatus());
                row.put("payDate",        ps.getPayDate());
                row.put("hasPayslip",     true);
            } else {
                row.put("hasPayslip", false);
                row.put("month", monthName);
                row.put("year",  y);
            }
            result.add(row);
        }
        return ResponseEntity.ok(result);
    }

    @GetMapping("/team/payslips/{empId}")
    public ResponseEntity<List<Map<String, Object>>> getEmployeePayslips(
            @PathVariable String empId, Principal principal) {

        String email = getManagerEmail(principal);
        if (email == null) return ResponseEntity.badRequest().build();

        // See getEmployeeAttendanceHistory() above for why isDeleted is checked here too.
        Employee emp = employeeRepository.findByEmployeeId(empId).orElse(null);
        if (emp == null || !email.equalsIgnoreCase(emp.getReportingManager())
                || Boolean.TRUE.equals(emp.getIsDeleted())) {
            return ResponseEntity.notFound().build();
        }

        List<Payslip> payslips = payslipRepository.findByEmployeeId(empId)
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
            row.put("id",             ps.getId());
            row.put("month",          ps.getMonth());
            row.put("year",           ps.getYear());
            row.put("basicSalary",    ps.getBasicSalary());
            row.put("hra",            ps.getHra());
            row.put("conveyanceAllowance", ps.getConvenienceAllowance());
            row.put("medicalAllowance", ps.getMedicalAllowance());
            row.put("specialAllowance", ps.getSpecialAllowance());
            row.put("grossSalary",    ps.getGrossSalary());
            row.put("pf",             ps.getPf());
            row.put("esi",            ps.getEsi());
            row.put("professionalTax",ps.getProfessionalTax());
            row.put("tds",            ps.getTds());
            row.put("lop",            ps.getLop());
            row.put("lopDays",        ps.getLopDays());
            row.put("totalDeductions",ps.getTotalDeductions());
            row.put("netSalary",      ps.getNetSalary());
            row.put("workingDays",    ps.getWorkingDays());
            // What the payslip PDF prints: the cycle's calendar days (from the joining date, to the last working day) minus LOP.
            // workingDays is a Mon-Fri count on current payslips, so Paid Days must not be worked out from it.
            row.put("cycleDays",      com.ofps.common.PayslipDays.cycleDays(ps));
            row.put("paidDays",       com.ofps.common.PayslipDays.paidDays(ps, emp));
            row.put("status",         ps.getStatus());
            row.put("payDate",        ps.getPayDate());
            row.put("taxRegime",      ps.getTaxRegime());
            result.add(row);
        }
        return ResponseEntity.ok(result);
    }
}
