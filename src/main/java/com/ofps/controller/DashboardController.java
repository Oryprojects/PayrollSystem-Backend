package com.ofps.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.access.prepost.PreAuthorize;

import com.ofps.common.Money;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.ProfileUpdateRequestRepository;

import java.time.Month;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


@RestController
@RequestMapping("/api/admin/dashboard")
@PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
public class DashboardController {

    @Autowired
    private PayrollRunRepository payrollRunRepository;

    @Autowired(required = false)
    private com.ofps.repository.EmployeeRepository employeeRepository;

    @Autowired
    private PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;

    @Autowired
    private ProfileUpdateRequestRepository profileUpdateRequestRepository;

    @Autowired(required = false)
    private com.ofps.service.PayrollInitiateService payrollInitiateService;

    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getAdminStats() {
        Map<String, Object> response = new HashMap<>();

        // 3. Payroll Info & Recent Pay Runs
        // Order by the actual PAY PERIOD (year, then month) — the repository query
        // orders by year + createdAt, which leaves months within a year in the wrong
        // order on the dashboard trend chart. `month` is a name string, so sort it
        // chronologically via the Month enum here (newest first).
        List<PayrollRun> allRuns = new ArrayList<>(payrollRunRepository.findAllOrderByYearDesc());
        allRuns.sort(Comparator
                .comparingInt(PayrollRun::getYear)
                .thenComparingInt((PayrollRun r) -> monthNumber(r.getMonth()))
                .reversed());
        // Never surface a run whose attendance cycle hasn't actually finished yet —
        // found 2026-09-01: something outside this app kept creating/advancing a
        // September run (cycle 21 Aug-20 Sep) while today is still only 1 Sep, and
        // every KPI/chart below picked it up the moment it had any synced attendance
        // or reached PAID, showing a period that is still 19 days from completing its
        // own attendance window as if it were a finished result. Filtered here, once,
        // so every downstream figure (monthly payroll, recent runs, attendance
        // summary, per-dept chart) automatically stays on the last COMPLETE cycle
        // regardless of what state a too-early run reaches.
        java.time.LocalDate todayForCycleGuard = java.time.LocalDate.now();
        allRuns = allRuns.stream()
                .filter(r -> r.getCycleEnd() == null || !r.getCycleEnd().isAfter(todayForCycleGuard))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        double monthlyPayroll = 0.0;
        String monthlyPayrollPeriod = null;

        List<Map<String, Object>> recentPayRuns = new ArrayList<>();
        for (PayrollRun r : allRuns) {
            // The headline figure must be an ACTUAL paid result, not a still-computing
            // or awaiting-approval run's provisional total — a run reaches COMPUTED (and
            // gets totalNetPay populated) well before PAID, so picking "the first run
            // with totalNetPay > 0" could surface THIS month's in-progress number instead
            // of last month's real payout. Only PAID is a finished, immutable result.
            if (monthlyPayroll == 0.0 && r.getStatus() == PayrollRunStatus.PAID
                    && r.getTotalNetPay() != null && r.getTotalNetPay().signum() > 0) {
                monthlyPayroll = Money.dbl(r.getTotalNetPay());
                monthlyPayrollPeriod = r.getMonth() + " " + r.getYear();
            }
            if (recentPayRuns.size() < 5) {
                Map<String, Object> pr = new HashMap<>();
                pr.put("month", r.getMonth());
                pr.put("year", r.getYear());
                pr.put("totalNetPay", r.getTotalNetPay());
                pr.put("totalEmployees", r.getTotalEmployees());
                pr.put("status", r.getStatus());
                pr.put("processedAt", r.getProcessedAt());
                recentPayRuns.add(pr);
            }
        }
        response.put("monthlyPayroll", monthlyPayroll);
        response.put("monthlyPayrollPeriod", monthlyPayrollPeriod);
        response.put("recentPayRuns", recentPayRuns);

        if (payrollInitiateService != null) {
            java.time.YearMonth nextYm = payrollInitiateService.suggestedPayMonth(todayForCycleGuard, allRuns);
            if (nextYm != null) {
                Map<String, Object> nextPayPeriod = new LinkedHashMap<>();
                nextPayPeriod.put("month", nextYm.getMonth().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH));
                nextPayPeriod.put("year", nextYm.getYear());
                nextPayPeriod.put("periodLabel", nextYm.getMonth().name().substring(0, 3) + " " + nextYm.getYear());
                response.put("nextPayPeriod", nextPayPeriod);
            }
        }

        // 4. Pending Approvals — must match ApprovalsController.getPendingCount()
        // (Admin's actual queue: profile updates). This used to also count
        // payroll runs in DRAFT status, but DRAFT is the FSM's normal starting state —
        // every run sits there the moment it's created, before HR has even synced
        // attendance, and no admin decision is ever made on it. That inflated this
        // card with a "pending approval" that was never a real approval, and it
        // diverged from the canonical count ApprovalsController already computes.
        long pendingProfileUpdates = com.ofps.service.ProfileChangeRequests.countWaiting(profileUpdateRequestRepository);
        response.put("pendingApprovals", pendingProfileUpdates);

        // 5. Attendance Summary — sourced from the MOST RECENT payroll run's synced
        // attendance (PayrollAttendanceRecord), not the legacy attendance_records
        // table. That table is only a transient staging area written by the HRMS/stub
        // sync path and never touched at all by the Excel-fallback path (see
        // PayrollAttendanceSyncService.syncFromXlUpload) — a run last synced via Excel
        // (the common case) left "today"/"this week" here permanently empty or stale,
        // which is exactly why this widget never reflected what payroll actually ran
        // on. PayrollAttendanceRecord is populated by BOTH sync paths and IS the
        // attendance that fed the last payroll run's numbers.
        // QA bug found 2026-08-21 (UAT, Final Phase): "most recent run with ANY records"
        // had no lock-status filter at all — the same anti-pattern already fixed for the
        // Employee and Manager attendance views, reintroduced here. HR can (and routinely
        // does) start syncing a new period's attendance the moment it opens, well before
        // ATTENDANCE_LOCKED — so on day one of a brand-new period, this card showed that
        // in-progress sync's numbers as if they were a finished result, with the period
        // label matching (correctly) but nothing distinguishing "confirmed" from "still
        // syncing." Prefer a LOCKED-or-later run; only fall back to an unlocked one (and
        // say so) when nothing confirmed exists yet.
        PayrollRun lastSyncedRun = null;
        List<PayrollAttendanceRecord> lastRunAttendance = List.of();
        boolean attendanceProvisional = false;
        int lastSyncedIdx = -1;
        for (int i = 0; i < allRuns.size(); i++) {
            PayrollRun r = allRuns.get(i);
            if (r.getStatus() == null || r.getStatus().ordinal() < PayrollRunStatus.ATTENDANCE_LOCKED.ordinal()) continue;
            List<PayrollAttendanceRecord> recs = withoutRemoved(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(r.getId()));
            if (!recs.isEmpty()) {
                lastSyncedRun = r;
                lastRunAttendance = recs;
                lastSyncedIdx = i;
                break;
            }
        }
        if (lastSyncedRun == null) {
            for (int i = 0; i < allRuns.size(); i++) {
                PayrollRun r = allRuns.get(i);
                List<PayrollAttendanceRecord> recs = withoutRemoved(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(r.getId()));
                if (!recs.isEmpty()) {
                    lastSyncedRun = r;
                    lastRunAttendance = recs;
                    attendanceProvisional = true;
                    lastSyncedIdx = i;
                    break;
                }
            }
        }

        // presentDays/lopDays are fractional (a half-day LOP splits exactly 0.5/0.5) —
        // these two MUST be double. Found 2026-09-11: they were declared `long`, and
        // Java's compound assignment (`long += double`) silently truncates the RESULT
        // back to long after every single addition, not just once at the end — so each
        // half-day contribution was discarded as it was added, not merely rounded off
        // the final sum. With 3 employees carrying a 0.5 LOP/0.5 present split that
        // month, the card showed "191 of 210 present · 6 LOP" (91%) instead of the real
        // "192.5 of 210 present · 7.5 LOP" (92%) — three separate 0.5s silently dropped
        // from each side. totalWorkingDays stays long (an Integer on the entity). totalPaidLeave
        // MUST be double too (found 2026-10-28, QA): absentDays is a Double - a paid half-day (HP)
        // adds 0.5 - and as a long each 1.5 was cut to 1 as it was added, so this card said
        // "1 absent (paid leave)" while the three figures on it only sum to 260 with 1.5.
        double totalPresent = 0, totalLop = 0, totalPaidLeave = 0;
        long totalWorkingDays = 0;
        for (PayrollAttendanceRecord rec : lastRunAttendance) {
            totalPresent += rec.getPresentDays() != null ? rec.getPresentDays() : 0;
            totalLop += rec.getLopDays() != null ? rec.getLopDays() : 0;
            totalWorkingDays += rec.getTotalWorkingDays() != null ? rec.getTotalWorkingDays() : 0;
            // "Absent" (status A) = allocated PAID LEAVE per company policy, never LOP.
            // Was never summed here, so present+lop silently fell short of total working
            // days by this amount with nothing in the API response explaining the gap —
            // found 2026-09-01 when the numbers didn't reconcile by hand (130+14 != 161).
            totalPaidLeave += rec.getAbsentDays() != null ? rec.getAbsentDays() : 0;
        }

        // Month-over-month trend: the next-older LOCKED-or-later run with synced
        // attendance, scanned from just past lastSyncedRun in the same year/month-desc
        // list. Only computed against a confirmed current period — comparing a
        // still-provisional in-progress sync to history would be misleading, so this
        // stays null while attendanceProvisional is true.
        // gapMonths: how many calendar months were skipped to find that comparison
        // point (0 if it's the literal previous month). Found run with no gap warning
        // 2026-08-26: this used to silently compare e.g. September to July whenever
        // August had no synced attendance, with nothing telling the viewer a month was
        // skipped — "+4.9pts vs July 2026" read exactly like a normal adjacent-month
        // trend. The frontend now surfaces gapMonths so it can say so.
        Double previousAttendanceRate = null;
        String previousAttendancePeriod = null;
        int previousPeriodGapMonths = 0;
        if (lastSyncedRun != null && !attendanceProvisional) {
            int curAbsoluteMonth = lastSyncedRun.getYear() * 12 + monthNumber(lastSyncedRun.getMonth());
            for (int i = lastSyncedIdx + 1; i < allRuns.size(); i++) {
                PayrollRun r = allRuns.get(i);
                if (r.getStatus() == null || r.getStatus().ordinal() < PayrollRunStatus.ATTENDANCE_LOCKED.ordinal()) continue;
                List<PayrollAttendanceRecord> recs = withoutRemoved(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(r.getId()));
                if (recs.isEmpty()) continue;
                double prevPresent = 0; // must be double — see totalPresent's comment above
                long prevWorkingDays = 0;
                for (PayrollAttendanceRecord rec : recs) {
                    prevPresent += rec.getPresentDays() != null ? rec.getPresentDays() : 0;
                    prevWorkingDays += rec.getTotalWorkingDays() != null ? rec.getTotalWorkingDays() : 0;
                }
                if (prevWorkingDays > 0) {
                    previousAttendanceRate = prevPresent * 100.0 / prevWorkingDays;
                    previousAttendancePeriod = r.getMonth() + " " + r.getYear();
                    int prevAbsoluteMonth = r.getYear() * 12 + monthNumber(r.getMonth());
                    previousPeriodGapMonths = Math.max(0, curAbsoluteMonth - prevAbsoluteMonth - 1);
                }
                break;
            }
        }

        Map<String, Object> attendanceSummary = new HashMap<>();
        attendanceSummary.put("present", totalPresent);
        attendanceSummary.put("absent", totalLop); // LOP = the pay-impacting non-attendance
        attendanceSummary.put("paidLeave", totalPaidLeave); // status "A" — never pay-impacting
        attendanceSummary.put("late", 0);
        attendanceSummary.put("total", totalWorkingDays);
        attendanceSummary.put("employeeCount", lastRunAttendance.size());
        attendanceSummary.put("period", lastSyncedRun != null
                ? lastSyncedRun.getMonth() + " " + lastSyncedRun.getYear() : null);
        attendanceSummary.put("provisional", attendanceProvisional);
        attendanceSummary.put("previousRate", previousAttendanceRate);
        attendanceSummary.put("previousPeriod", previousAttendancePeriod);
        attendanceSummary.put("previousPeriodGapMonths", previousPeriodGapMonths);

        // Per-department Present vs LOP for that same run, driving the bar chart.
        // A day-by-day breakdown can't be reconstructed here — PayrollAttendanceRecord
        // stores one aggregated row per employee per run (presentDays/lopDays over the
        // whole cycle), not per-day statuses, so "weekly" isn't a real axis for this
        // data; department is.
        // double[], not long[] — agg[0]/agg[1] (present/LOP) are fractional; see
        // totalPresent's comment above for the truncation bug this avoids.
        Map<String, double[]> byDept = new LinkedHashMap<>(); // [present, lop, employeeCount, workingDays, paidLeave]
        for (PayrollAttendanceRecord rec : lastRunAttendance) {
            // BuG-004: only a null department was "Other"; an empty one became a bar with no name under it, and
            // "Engineering " beside "Engineering" became two bars. Every bar carries a name and its employee count.
            String dept = rec.getDepartment() != null && !rec.getDepartment().isBlank() ? rec.getDepartment().trim() : "Other";
            double[] agg = byDept.computeIfAbsent(dept, k -> new double[5]);
            agg[0] += rec.getPresentDays() != null ? rec.getPresentDays() : 0;
            agg[1] += rec.getLopDays() != null ? rec.getLopDays() : 0;
            agg[2] += 1;
            agg[3] += rec.getTotalWorkingDays() != null ? rec.getTotalWorkingDays() : 0;
            // Same gap as the headline attendanceSummary card (fixed 2026-09-01): paid
            // leave (status A) is part of workingDays but wasn't broken out per-department
            // either, so a dept's Present+Absent(LOP) bars silently fell short of its own
            // workingDays with no third category shown to explain why.
            agg[4] += rec.getAbsentDays() != null ? rec.getAbsentDays() : 0;
        }
        // Raw day-counts alone made departments with more headcount (e.g. Engineering,
        // 4 employees) look like they had wildly more "attendance" than a 1-person
        // department, even at identical attendance quality — the chart compared totals,
        // not rates. attendanceRate normalizes by that department's own working-days
        // so departments are actually comparable regardless of headcount.
        // employeeCount rides along so the frontend can still show the sample size a
        // rate alone hides — a 1-person dept at 100% isn't the same statistical weight
        // as a 4-person dept at 100%, even though the bar height would say otherwise.
        //
        // workingDays MUST come from rec.getTotalWorkingDays() (same field the headline
        // attendanceSummary.total above sums), not present+lop — found 2026-09-01: using
        // present+lop silently drops any leaveDays/halfDays/wfhDays that are neither
        // "present" nor LOP, so departments with different amounts of approved (non-LOP)
        // leave showed different "working-days" totals for the identical cycle (e.g. HR
        // 20 vs Finance 23, both should read the same cycle length), the per-dept rate
        // was inflated against that shrunken denominator, and Σ(Present)+Σ(LOP) across
        // departments no longer reconciled with the headline total above.
        List<Map<String, Object>> attendanceByDept = new ArrayList<>();
        for (Map.Entry<String, double[]> e : byDept.entrySet()) {
            Map<String, Object> d = new HashMap<>();
            double deptPresent = e.getValue()[0];
            double deptLop = e.getValue()[1];
            long deptEmployeeCount = (long) e.getValue()[2];
            long deptWorkingDays = (long) e.getValue()[3];
            double deptPaidLeave = e.getValue()[4];   // fractional paid half-days: never cast to long
            double deptRate = deptWorkingDays > 0 ? (deptPresent * 100.0 / deptWorkingDays) : 0.0;
            d.put("name", e.getKey());
            d.put("employeeCount", deptEmployeeCount);
            d.put("Present", deptPresent);
            d.put("Absent", deptLop);
            d.put("PaidLeave", deptPaidLeave);
            d.put("workingDays", deptWorkingDays);
            d.put("attendanceRate", Math.round(deptRate * 10) / 10.0);
            attendanceByDept.add(d);
        }
        response.put("attendance", attendanceByDept); // for the bar chart (per department, not per weekday)
        response.put("attendanceSummary", attendanceSummary);

        // 6. Total Employees / Department Headcount — deliberately the SAME period as the
        // attendance card above (lastRunAttendance/byDept), not today's live roster. Found
        // 2026-09-11: "Total Workforce" and the Headcount-by-Dept donut used the current
        // active roster while every other tile on this card (Monthly Payroll, Attendance,
        // the per-dept bar chart) is scoped to the last payroll run — so a new joiner
        // (Manisha Bathala, EMP-2026-001, an Engineering intern who started AFTER July's
        // cycle closed) inflated Engineering's headcount to 6 here while the bar chart
        // correctly still showed July's 5, with nothing on the card explaining why they
        // disagreed. byDept's employeeCount (agg[2]) is exactly "how many employees this
        // run's attendance actually covered" — the same number the bar chart's per-dept
        // "N employees" label already uses — so reusing it keeps the whole card
        // internally consistent for whichever period it's actually showing.
        // Same period as attendanceSummary.period below — no separate field needed;
        // the frontend already has that value for the Attendance card's own label.
        response.put("totalEmployees", (long) lastRunAttendance.size());
        response.put("totalDepartments", byDept.size());

        List<Map<String, Object>> departmentWiseHeadcount = new ArrayList<>();
        String[] colors = { "#4f46e5", "#10b981", "#f59e0b", "#ef4444", "#8b5cf6", "#ec4899", "#14b8a6", "#3b82f6" };
        int idx = 0;
        for (Map.Entry<String, double[]> entry : byDept.entrySet()) {
            Map<String, Object> d = new HashMap<>();
            d.put("department", entry.getKey());
            d.put("count", (long) entry.getValue()[2]);
            d.put("color", colors[idx % colors.length]);
            departmentWiseHeadcount.add(d);
            idx++;
        }
        response.put("departmentWiseHeadcount", departmentWiseHeadcount);

        return ResponseEntity.ok(response);
    }

    /** Month name ("January") → 1..12 for chronological sorting; 0 if unparseable. */
    private int monthNumber(String monthName) {
        if (monthName == null || monthName.isBlank()) return 0;
        try {
            return Month.valueOf(monthName.trim().toUpperCase()).getValue();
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
