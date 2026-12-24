package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Start-of-workflow reconciliation: compares the employee-master table against the
 * run's ACTUALLY-SYNCED attendance rows (the exact data compute consumes), so the
 * admin sees — BEFORE compute — whether every active employee is covered.
 *
 * <p>This deliberately does NOT re-fetch the provider. Re-fetching was a false check:
 * the stub provider always returns every active employee, so an employee added AFTER
 * a sync (with no persisted attendance row) still reconciled as "in sync". Comparing
 * against the persisted rows is the only honest signal.
 *
 * Per-row status:
 *   SYNCED                — active employee has a synced attendance row; name + dept match
 *   MISMATCH              — has a row, but name and/or department drifted from the master
 *   MISSING_IN_ATTENDANCE — active master employee with NO synced attendance row
 *   UNKNOWN_IN_MASTER     — a synced attendance row references a non-active employee
 */
@RestController
@RequestMapping("/api/v1/payroll/runs")
@CrossOrigin(origins = {
        "http://localhost:5173", "http://localhost:5174",
        "http://127.0.0.1:5173", "http://127.0.0.1:5174"
})
public class EmployeeReconciliationController {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private PayrollRunRepository payrollRunRepository;
    @Autowired private PayrollAttendanceRecordRepository payrollAttendanceRepo;

    @GetMapping("/{runId}/employee-reconciliation")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<?> reconcile(@PathVariable UUID runId) {
        PayrollRun run = payrollRunRepository.findById(runId).orElse(null);
        if (run == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Payroll run not found: " + runId));
        }

        // The run's STORED attendance rows are what compute consumes — reconcile the
        // master against THOSE, not a fresh provider fetch (see class javadoc).
        List<PayrollAttendanceRecord> stored = payrollAttendanceRepo.findByRunIdAndDeletedFalse(runId);

        // Nothing synced yet → tell the UI to show its empty state, never an
        // all-zero "in sync" panel for a run that hasn't been synced.
        if (stored.isEmpty()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("available", false);
            body.put("synced", false);
            body.put("message", "No attendance has been synced for this run yet. "
                    + "Connect HRMS and click Sync, or upload an Excel file.");
            body.put("rows", List.of());
            return ResponseEntity.ok(body);
        }

        Map<String, PayrollAttendanceRecord> syncedById = new LinkedHashMap<>();
        for (PayrollAttendanceRecord a : stored) {
            if (a.getEmployeeId() != null) syncedById.putIfAbsent(a.getEmployeeId().trim(), a);
        }

        // Employee master — must be com.ofps.common.ActiveRoster, the cycle-date-aware
        // definition every sync/compute call site uses (see its class javadoc). This
        // endpoint used to build its own "status IN CURRENTLY_EMPLOYED and not deleted"
        // list instead, which only recognizes who's employed TODAY. The actual sync
        // (PayrollAttendanceSyncService) uses ActiveRoster and correctly includes
        // someone who was soft-deleted mid-cycle (they worked part of it before
        // leaving) — so a person like that got synced fine but then showed up here as
        // UNKNOWN_IN_MASTER, a false anomaly that also tripped canProceed=false below
        // and blocked the wizard on an otherwise-valid cycle.
        List<Employee> master = com.ofps.common.ActiveRoster.list(
                employeeRepository, run.getCycleStart(), run.getCycleEnd());

        List<Map<String, Object>> rows = new ArrayList<>();
        int matched = 0, mismatched = 0, missing = 0, unknownInMaster = 0;
        Set<String> masterIds = new HashSet<>();

        for (Employee e : master) {
            String id = e.getEmployeeId();
            masterIds.add(id);
            PayrollAttendanceRecord a = syncedById.get(id);
            List<String> issues = new ArrayList<>();
            String status;
            if (a == null) {
                status = "MISSING_IN_ATTENDANCE";
                issues.add("Active employee has no row in the synced attendance for this cycle");
                missing++;
            } else {
                boolean nameOk = a.getEmployeeName() == null || a.getEmployeeName().isBlank()
                        || eq(e.getName(), a.getEmployeeName());
                boolean deptOk = a.getDepartment() == null || a.getDepartment().isBlank()
                        || eq(e.getDepartment(), a.getDepartment());
                if (!nameOk) issues.add("Name differs (master='" + nz(e.getName()) + "', synced='" + nz(a.getEmployeeName()) + "')");
                if (!deptOk) issues.add("Department differs (master='" + nz(e.getDepartment()) + "', synced='" + nz(a.getDepartment()) + "')");
                if (nameOk && deptOk) { status = "SYNCED"; matched++; }
                else { status = "MISMATCH"; mismatched++; }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId", id);
            row.put("masterName", e.getName());
            row.put("syncedName", a != null ? a.getEmployeeName() : null);
            row.put("masterDept", e.getDepartment());
            row.put("syncedDept", a != null ? a.getDepartment() : null);
            row.put("status", status);
            row.put("issues", issues);
            rows.add(row);
        }

        // Synced attendance rows whose employee is not in the active master.
        Set<String> reportedUnknown = new HashSet<>();
        for (PayrollAttendanceRecord a : stored) {
            String id = a.getEmployeeId();
            if (id == null || masterIds.contains(id) || !reportedUnknown.add(id)) continue;
            unknownInMaster++;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId", id);
            row.put("masterName", null);
            row.put("syncedName", a.getEmployeeName());
            row.put("masterDept", null);
            row.put("syncedDept", a.getDepartment());
            row.put("status", "UNKNOWN_IN_MASTER");
            row.put("issues", List.of("Synced attendance (source "
                    + (a.getSyncSource() != null ? a.getSyncSource() : "unknown")
                    + ") references an employee with no active master record"));
            rows.add(row);
        }

        // Provenance for honest UI framing: when + how this attendance was synced.
        String syncSource = stored.get(0).getSyncSource();
        LocalDateTime syncedAt = stored.stream().map(PayrollAttendanceRecord::getSyncedAt)
                .filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", rows.size());
        summary.put("matched", matched);
        summary.put("mismatched", mismatched);
        summary.put("missing", missing);
        summary.put("unknownInMaster", unknownInMaster);
        summary.put("syncedCount", stored.size());
        summary.put("masterCount", master.size());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("available", true);
        body.put("synced", true);
        body.put("cycle", Map.of(
                "from", String.valueOf(run.getCycleStart()),
                "to", String.valueOf(run.getCycleEnd())));
        body.put("syncSource", syncSource);
        body.put("syncedAt", syncedAt != null ? syncedAt.toString() : null);
        body.put("summary", summary);
        body.put("rows", rows);
        // Ready only when every active employee is covered and there are no orphans.
        body.put("canProceed", missing == 0 && unknownInMaster == 0);
        return ResponseEntity.ok(body);
    }

    private static boolean eq(String a, String b) {
        return Objects.equals(
                a == null ? "" : a.trim().toLowerCase(),
                b == null ? "" : b.trim().toLowerCase());
    }
    private static String nz(String s) { return s == null ? "" : s; }
}
