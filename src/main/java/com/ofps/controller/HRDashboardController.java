package com.ofps.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.access.prepost.PreAuthorize;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/hr/dashboard")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class HRDashboardController {

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private PayrollRunRepository payrollRunRepository;

    @Autowired
    private PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;

    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getHRDashboardStats() {
        Map<String, Object> response = new HashMap<>();

        // Total Active Employees (excluding deleted)
        List<Employee> activeEmployees = employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc();
        long totalEmployees = activeEmployees.size();
        response.put("totalEmployees", totalEmployees);

        // Probation — count AND the actual list, soonest end date first, so HR has
        // something to act on rather than just a number (their job is the confirm/
        // extend decision, not just knowing a count exists).
        // Derived from activeEmployees (already isDeleted-filtered above), not a fresh
        // findByStatus("Probation") query — that query has no isDeleted filter, so a
        // soft-deleted employee who was on Probation at the time they were deleted
        // used to still inflate this count and appear on the widget. Found 2026-08-21.
        List<Employee> onProbation = activeEmployees.stream()
                .filter(e -> "Probation".equals(e.getStatus()))
                .toList();
        response.put("probationCount", onProbation.size());
        List<Map<String, Object>> upcomingProbation = onProbation.stream()
                .filter(e -> e.getProbationEndDate() != null)
                .sorted(Comparator.comparing(Employee::getProbationEndDate))
                .limit(5)
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("employeeId", e.getEmployeeId());
                    m.put("name", e.getName());
                    m.put("department", e.getDepartment());
                    m.put("probationEndDate", e.getProbationEndDate());
                    return m;
                }).toList();
        response.put("upcomingProbation", upcomingProbation);

        // Recent joiners (last 30 days) — onboarding is HR's job; surface who's new.
        LocalDate joinedSince = LocalDate.now().minusDays(30);
        List<Map<String, Object>> recentJoiners = activeEmployees.stream()
                .filter(e -> e.getJoinDate() != null && !e.getJoinDate().isBefore(joinedSince))
                .sorted(Comparator.comparing(Employee::getJoinDate).reversed())
                .limit(5)
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("employeeId", e.getEmployeeId());
                    m.put("name", e.getName());
                    m.put("department", e.getDepartment());
                    m.put("joinDate", e.getJoinDate());
                    return m;
                }).toList();
        response.put("recentJoiners", recentJoiners);

        // Payroll runs — fetched once, reused below for the attendance source, the
        // attendance-review queue, and the latest-run status tile.
        // Never surface a run whose attendance cycle hasn't actually finished yet —
        // same fix as the admin dashboard (found 2026-09-01): something outside this
        // app kept creating/advancing a September run while today is still only
        // 1 Sep, well before that cycle's own 20 Sep close. Filtered once here so
        // every KPI/tile below stays on the last COMPLETE cycle regardless of what
        // state a too-early run reaches.
        java.time.LocalDate todayForCycleGuard = java.time.LocalDate.now();
        // findAllOrderByYearDesc only orders by year — ties within a year fall back to
        // whatever order the DB happens to return, which isn't guaranteed to be month-
        // descending. The "latest PAID run" pick below depends on strict chronological
        // order (same fix as Admin's DashboardController), so sort explicitly here too.
        List<PayrollRun> allRuns = payrollRunRepository.findAllOrderByYearDesc().stream()
                .sorted(Comparator
                        .comparingInt(PayrollRun::getYear)
                        .thenComparingInt((PayrollRun r) -> monthNumber(r.getMonth()))
                        .reversed())
                .filter(r -> r.getCycleEnd() == null || !r.getCycleEnd().isAfter(todayForCycleGuard))
                .toList();

        // Attendance review queue — runs sitting in DRAFT or ATTENDANCE_REVIEW are
        // HR's to move forward (sync/review attendance before locking); this is a
        // distinct action item from the manager/admin dashboards, which don't
        // surface pre-lock runs at all.
        List<PayrollRun> needsAttendanceReview = new ArrayList<>();
        needsAttendanceReview.addAll(payrollRunRepository.findByStatus(PayrollRunStatus.DRAFT));
        needsAttendanceReview.addAll(payrollRunRepository.findByStatus(PayrollRunStatus.ATTENDANCE_REVIEW));
        List<Map<String, Object>> attendanceReviewQueue = needsAttendanceReview.stream()
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", r.getId());
                    m.put("periodLabel", r.getPeriodLabel());
                    m.put("status", r.getStatus());
                    return m;
                }).toList();
        response.put("attendanceReviewQueue", attendanceReviewQueue);

        // Attendance — sourced from the MOST RECENT payroll run's synced attendance
        // (PayrollAttendanceRecord), not the legacy attendance_records "today" table.
        // That table is only a transient staging area written by the HRMS/stub sync
        // path and never touched at all by the Excel-fallback path (see
        // PayrollAttendanceSyncService.syncFromXlUpload) — a run last synced via Excel
        // (the common case) left "today" here permanently empty or stale, which is why
        // this widget never matched what payroll actually ran on.
        PayrollRun lastSyncedRun = null;
        List<PayrollAttendanceRecord> lastRunAttendance = List.of();
        for (PayrollRun r : allRuns) {
            List<PayrollAttendanceRecord> recs = withoutRemoved(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(r.getId()));
            if (!recs.isEmpty()) {
                lastSyncedRun = r;
                lastRunAttendance = recs;
                break;
            }
        }
        // present / LOP / paid leave MUST be double (found 2026-10-28, QA - the same bug the admin and manager
        // dashboards had): they are Doubles on the record and carry half days, and `long += double` cuts the result
        // back to long after EVERY addition, so each half day was dropped as it was added. With 19.5 / 18.5 present
        // and 0.5 LOP / 1.5 paid leave in the team this card read 253 / 3 / 1 instead of 255 / 3.5 / 1.5, and the
        // attendance rate was worked out from the cut figure.
        double presentToday = 0, lopToday = 0, paidLeaveToday = 0;
        long totalWorkingDays = 0;
        for (PayrollAttendanceRecord rec : lastRunAttendance) {
            presentToday += rec.getPresentDays() != null ? rec.getPresentDays() : 0;
            lopToday += rec.getLopDays() != null ? rec.getLopDays() : 0;
            totalWorkingDays += rec.getTotalWorkingDays() != null ? rec.getTotalWorkingDays() : 0;
            // "Absent" (status A) = allocated PAID LEAVE per company policy, never LOP.
            // Same gap as the admin dashboard had (fixed 2026-09-01): present+lop alone
            // silently fell short of totalWorkingDays with nothing explaining the gap.
            paidLeaveToday += rec.getAbsentDays() != null ? rec.getAbsentDays() : 0;
        }

        response.put("presentToday", presentToday);
        response.put("absentToday", lopToday); // LOP — the pay-impacting non-attendance
        response.put("paidLeaveToday", paidLeaveToday);
        response.put("lateToday", 0);
        response.put("attendancePeriod", lastSyncedRun != null
                ? lastSyncedRun.getMonth() + " " + lastSyncedRun.getYear() : null);

        double attendanceRate = totalWorkingDays > 0
                ? (presentToday / (double) totalWorkingDays) * 100.0 : 0.0;
        response.put("attendanceRate", attendanceRate);

        // Pending Approvals — this tile links to /hr/approvals, which only ever lists
        // runs in ATTENDANCE_REVIEW (Admin has submitted them; HR can act now). It must
        // NOT reuse attendanceReviewQueue.size() (DRAFT + ATTENDANCE_REVIEW combined,
        // for the separate "Needs your review" tile below) — a DRAFT run isn't
        // reviewable yet, so counting it here showed a non-zero badge that led to
        // "All caught up!" on click-through (found 2026-09-08).
        long pendingAttendance = needsAttendanceReview.stream()
                .filter(r -> r.getStatus() == PayrollRunStatus.ATTENDANCE_REVIEW)
                .count();
        response.put("pendingApprovals", pendingAttendance);
        response.put("pendingAttendance", pendingAttendance);

        // Department Headcount — derived from activeEmployees (already isDeleted-filtered
        // above), not employeeRepository.countByDepartment(), which has no isDeleted
        // filter at all. That raw query used to let a soft-deleted employee inflate their
        // department's count here while the correctly-filtered totalEmployees figure right
        // next to it on the same dashboard excluded them — the two numbers could disagree
        // on this exact page. Same bug class already fixed independently in Admin's
        // DashboardController; this is the HR dashboard's own copy of it. Found 2026-08-21.
        Map<String, Long> deptCounts = new LinkedHashMap<>();
        for (Employee e : activeEmployees) {
            String dept = e.getDepartment() != null ? e.getDepartment() : "Other";
            deptCounts.merge(dept, 1L, Long::sum);
        }
        List<Map<String, Object>> departmentHeadcount = new ArrayList<>();
        String[] colors = { "#2563eb", "#059669", "#d97706", "#7c3aed", "#e11d48", "#0891b2", "#4f46e5", "#65a30d" };
        int idx = 0;
        for (Map.Entry<String, Long> entry : deptCounts.entrySet()) {
            Map<String, Object> d = new HashMap<>();
            d.put("department", entry.getKey());
            d.put("count", entry.getValue());
            d.put("color", colors[idx % colors.length]);
            departmentHeadcount.add(d);
            idx++;
        }
        response.put("departmentHeadcount", departmentHeadcount);

        // Last PAID payroll run (allRuns already fetched above) — mirrors Admin's
        // DashboardController: only a genuinely PAID run is a finished, immutable
        // result. This used to be allRuns.get(0), the most recent run regardless of
        // status, so the hero showed the CURRENT in-progress cycle's draft/₹0 total
        // (e.g. a brand-new DRAFT run) the moment a new cycle opened, instead of the
        // last real payout — inconsistent with what Admin's dashboard showcases.
        Map<String, Object> monthlyPayrollStatus = new HashMap<>();
        PayrollRun lastPaidRun = allRuns.stream()
                .filter(r -> r.getStatus() == PayrollRunStatus.PAID)
                .findFirst()
                .orElse(null);
        if (lastPaidRun != null) {
            monthlyPayrollStatus.put("month", lastPaidRun.getMonth());
            monthlyPayrollStatus.put("year", lastPaidRun.getYear());
            monthlyPayrollStatus.put("status", lastPaidRun.getStatus());
            monthlyPayrollStatus.put("totalNetPay", lastPaidRun.getTotalNetPay());
        } else {
            monthlyPayrollStatus.put("month", "N/A");
            monthlyPayrollStatus.put("year", "");
            monthlyPayrollStatus.put("status", "No Paid Run Yet");
            monthlyPayrollStatus.put("totalNetPay", 0.0);
        }
        response.put("monthlyPayrollStatus", monthlyPayrollStatus);

        return ResponseEntity.ok(response);
    }

    /** Month name ("January") → 1..12 for chronological sorting; 0 if unparseable. */
    private int monthNumber(String monthName) {
        if (monthName == null || monthName.isBlank()) return 0;
        try {
            return java.time.Month.valueOf(monthName.trim().toUpperCase()).getValue();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Drops attendance rows of Draft-box employees so headcount and attendance cards cover the live workforce only. */
    private List<PayrollAttendanceRecord> withoutRemoved(List<PayrollAttendanceRecord> recs) {
        if (employeeRepository == null || recs.isEmpty()) return recs;
        java.util.Set<String> removed = com.ofps.common.ActiveRoster.removedEmployeeCodes(employeeRepository);
        if (removed.isEmpty()) return recs;
        return recs.stream().filter(r -> r.getEmployeeId() == null || !removed.contains(r.getEmployeeId())).toList();
    }
}
