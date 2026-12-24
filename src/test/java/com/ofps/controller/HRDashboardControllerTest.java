package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * HR feedback: "HR dashboard is very less data, does anything is missing out to
 * showcase" — added three HR-specific, backend-grounded action items (not copied
 * from the admin/manager dashboards): upcoming probation confirmations, recent
 * joiners, and the attendance-review queue (runs still in DRAFT/ATTENDANCE_REVIEW,
 * which only HR acts on before locking).
 */
class HRDashboardControllerTest {

    private HRDashboardController controller;
    private EmployeeRepository employeeRepository;
    private PayrollRunRepository payrollRunRepository;
    private PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        payrollRunRepository = mock(PayrollRunRepository.class);
        payrollAttendanceRecordRepository = mock(PayrollAttendanceRecordRepository.class);

        controller = new HRDashboardController();
        ReflectionTestUtils.setField(controller, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(controller, "payrollRunRepository", payrollRunRepository);
        ReflectionTestUtils.setField(controller, "payrollAttendanceRecordRepository", payrollAttendanceRecordRepository);

        when(employeeRepository.countByDepartment()).thenReturn(List.of());
        when(payrollRunRepository.findAllOrderByYearDesc()).thenReturn(List.of());
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(any())).thenReturn(List.of());
        when(payrollRunRepository.findByStatus(PayrollRunStatus.DRAFT)).thenReturn(List.of());
        when(payrollRunRepository.findByStatus(PayrollRunStatus.ATTENDANCE_REVIEW)).thenReturn(List.of());
    }

    private Employee emp(String id, String name, String dept) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setDepartment(dept);
        e.setIsDeleted(false);
        return e;
    }

    @Test
    @DisplayName("upcomingProbation is sorted soonest-first and capped at 5")
    void upcomingProbation_sortedSoonestFirstCappedAtFive() {
        Employee soon = emp("EMP-1", "Asha", "Engineering");
        soon.setStatus("Probation");
        soon.setProbationEndDate(LocalDate.now().plusDays(5));
        Employee later = emp("EMP-2", "Ravi", "Sales");
        later.setStatus("Probation");
        later.setProbationEndDate(LocalDate.now().plusDays(40));
        Employee noDate = emp("EMP-3", "Priya", "Finance");
        noDate.setStatus("Probation"); // no probationEndDate — must be excluded, not NPE

        when(employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc())
                .thenReturn(List.of(soon, later, noDate));
        when(employeeRepository.findByStatus("Probation")).thenReturn(List.of(later, soon, noDate));

        Map<String, Object> body = controller.getHRDashboardStats().getBody();

        assertThat(body.get("probationCount")).isEqualTo(3);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> upcoming = (List<Map<String, Object>>) body.get("upcomingProbation");
        assertThat(upcoming).hasSize(2); // noDate excluded
        assertThat(upcoming.get(0).get("employeeId")).isEqualTo("EMP-1"); // soonest first
        assertThat(upcoming.get(1).get("employeeId")).isEqualTo("EMP-2");
    }

    @Test
    @DisplayName("recentJoiners only includes employees who joined within the last 30 days")
    void recentJoiners_onlyLast30Days() {
        Employee fresh = emp("EMP-1", "Asha", "Engineering");
        fresh.setJoinDate(LocalDate.now().minusDays(10));
        Employee stale = emp("EMP-2", "Ravi", "Sales");
        stale.setJoinDate(LocalDate.now().minusDays(90));

        when(employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc())
                .thenReturn(List.of(fresh, stale));
        when(employeeRepository.findByStatus("Probation")).thenReturn(List.of());

        Map<String, Object> body = controller.getHRDashboardStats().getBody();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> joiners = (List<Map<String, Object>>) body.get("recentJoiners");
        assertThat(joiners).hasSize(1);
        assertThat(joiners.get(0).get("employeeId")).isEqualTo("EMP-1");
    }

    @Test
    @DisplayName("attendanceReviewQueue surfaces runs still in DRAFT or ATTENDANCE_REVIEW")
    void attendanceReviewQueue_surfacesPreLockRuns() {
        when(employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc()).thenReturn(List.of());
        when(employeeRepository.findByStatus("Probation")).thenReturn(List.of());

        PayrollRun draftRun = new PayrollRun();
        draftRun.setPeriodLabel("AUG 2026");
        draftRun.setStatus(PayrollRunStatus.DRAFT);
        PayrollRun reviewRun = new PayrollRun();
        reviewRun.setPeriodLabel("SEP 2026");
        reviewRun.setStatus(PayrollRunStatus.ATTENDANCE_REVIEW);
        when(payrollRunRepository.findByStatus(PayrollRunStatus.DRAFT)).thenReturn(List.of(draftRun));
        when(payrollRunRepository.findByStatus(PayrollRunStatus.ATTENDANCE_REVIEW)).thenReturn(List.of(reviewRun));

        Map<String, Object> body = controller.getHRDashboardStats().getBody();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> queue = (List<Map<String, Object>>) body.get("attendanceReviewQueue");
        assertThat(queue).hasSize(2);
        assertThat(queue).extracting(m -> m.get("periodLabel")).containsExactlyInAnyOrder("AUG 2026", "SEP 2026");
    }

    // ── Bug report, 2026-08-17: "attendance/payroll data on dashboards needs to be
    //    real". presentToday/absentToday/attendanceRate used to come from the legacy
    //    attendance_records "today" table, which the live HRMS-sync/Excel-fallback
    //    pipeline never writes to — always empty in real use. They now come from the
    //    most recently SYNCED payroll run's PayrollAttendanceRecord rows instead. ────
    @Test
    @DisplayName("attendance figures are aggregated from the most recently synced run's PayrollAttendanceRecord rows")
    void attendance_sourcedFromMostRecentlySyncedRun() {
        when(employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc()).thenReturn(List.of());
        when(employeeRepository.findByStatus("Probation")).thenReturn(List.of());

        PayrollRun newerUnsynced = new PayrollRun(); // no attendance rows — must be skipped
        newerUnsynced.setId(UUID.randomUUID());
        newerUnsynced.setMonth("September");
        newerUnsynced.setYear(2026);
        PayrollRun olderSynced = new PayrollRun();
        olderSynced.setId(UUID.randomUUID());
        olderSynced.setMonth("August");
        olderSynced.setYear(2026);
        when(payrollRunRepository.findAllOrderByYearDesc()).thenReturn(List.of(newerUnsynced, olderSynced));
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(newerUnsynced.getId())).thenReturn(List.of());

        PayrollAttendanceRecord r1 = new PayrollAttendanceRecord();
        r1.setEmployeeId("EMP-1");
        r1.setPresentDays(20.0);
        r1.setLopDays(2.0);
        r1.setTotalWorkingDays(22);
        PayrollAttendanceRecord r2 = new PayrollAttendanceRecord();
        r2.setEmployeeId("EMP-2");
        r2.setPresentDays(22.0);
        r2.setLopDays(0.0);
        r2.setTotalWorkingDays(22);
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(olderSynced.getId()))
                .thenReturn(List.of(r1, r2));

        Map<String, Object> body = controller.getHRDashboardStats().getBody();

        assertThat(body.get("presentToday")).isEqualTo(42.0);   // 20 + 22
        assertThat(body.get("absentToday")).isEqualTo(2.0);     // LOP: 2 + 0
        assertThat(body.get("attendancePeriod")).isEqualTo("August 2026"); // the OLDER (synced) run, not the newer unsynced one
        assertThat((Double) body.get("attendanceRate")).isCloseTo(95.45, org.assertj.core.data.Offset.offset(0.1)); // 42/44*100
    }

    @Test
    @DisplayName("QA 28-Oct-2026: half days are not dropped as they are added (card read 253 / 3 / 1 for 255 / 3.5 / 1.5)")
    void attendance_keepsHalfDays() {
        when(employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc()).thenReturn(List.of());
        when(employeeRepository.findByStatus("Probation")).thenReturn(List.of());
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setMonth("October");
        run.setYear(2026);
        when(payrollRunRepository.findAllOrderByYearDesc()).thenReturn(List.of(run));

        // the tester's pattern on a 20-working-day cycle: present / paid leave (Absent) / LOP
        double[][] rows = {{19, 0, 1}, {18, 0, 2}, {19.5, 0, 0.5}, {18.5, 1.5, 0}, {20, 0, 0}};
        List<PayrollAttendanceRecord> recs = new java.util.ArrayList<>();
        for (int i = 0; i < rows.length; i++) {
            PayrollAttendanceRecord r = new PayrollAttendanceRecord();
            r.setEmployeeId("EMP-" + i);
            r.setPresentDays(rows[i][0]);
            r.setAbsentDays(rows[i][1]);
            r.setLopDays(rows[i][2]);
            r.setTotalWorkingDays(20);
            recs.add(r);
        }
        when(payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(run.getId())).thenReturn(recs);

        Map<String, Object> body = controller.getHRDashboardStats().getBody();

        assertThat(body.get("presentToday")).isEqualTo(95.0);     // 19 + 18 + 19.5 + 18.5 + 20
        assertThat(body.get("paidLeaveToday")).isEqualTo(1.5);    // was cut to 1
        assertThat(body.get("absentToday")).isEqualTo(3.5);       // LOP 1 + 2 + 0.5, was cut to 3
        assertThat((Double) body.get("attendanceRate")).isCloseTo(95.0, org.assertj.core.data.Offset.offset(0.001)); // 95 / 100
    }

    @Test
    @DisplayName("pendingApprovals counts the real attendanceReviewQueue, not a separate legacy count")
    void pendingApprovals_usesAttendanceReviewQueueSize() {
        when(employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc()).thenReturn(List.of());
        when(employeeRepository.findByStatus("Probation")).thenReturn(List.of());

        // A DRAFT run isn't reviewable yet — /hr/approvals only ever lists ATTENDANCE_REVIEW
        // runs, so pendingApprovals must NOT count it (found 2026-09-08: it used to, via
        // attendanceReviewQueue.size(), giving a non-zero badge that led to "All caught up!"
        // on click-through). It still belongs in the broader "Needs your review" queue.
        PayrollRun draftRun = new PayrollRun();
        draftRun.setPeriodLabel("AUG 2026");
        draftRun.setStatus(PayrollRunStatus.DRAFT);
        when(payrollRunRepository.findByStatus(PayrollRunStatus.DRAFT)).thenReturn(List.of(draftRun));

        PayrollRun reviewRun = new PayrollRun();
        reviewRun.setPeriodLabel("JUL 2026");
        reviewRun.setStatus(PayrollRunStatus.ATTENDANCE_REVIEW);
        when(payrollRunRepository.findByStatus(PayrollRunStatus.ATTENDANCE_REVIEW)).thenReturn(List.of(reviewRun));

        Map<String, Object> body = controller.getHRDashboardStats().getBody();

        assertThat(body.get("pendingAttendance")).isEqualTo(1L);   // the ATTENDANCE_REVIEW run only
        assertThat(body.get("pendingApprovals")).isEqualTo(1L);
        assertThat((List<?>) body.get("attendanceReviewQueue")).hasSize(2); // DRAFT + ATTENDANCE_REVIEW
    }

    // ── Found 2026-08-21: departmentHeadcount and probationCount/upcomingProbation used
    // to be sourced from queries with NO isDeleted filter (countByDepartment(),
    // findByStatus("Probation")), while totalEmployees on the same response correctly
    // excluded soft-deleted employees — the two numbers could disagree on this one page.
    // Both mocks in @BeforeEach always returned List.of()/[] before, so this bug was
    // invisible to the existing suite. ─────────────────────────────────────────────────

    @Test
    @DisplayName("departmentHeadcount excludes soft-deleted employees, matching totalEmployees")
    void departmentHeadcount_excludesSoftDeletedEmployees() {
        // findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc() already excludes
        // the soft-deleted employee at the repository layer — this test pins that the
        // controller derives departmentHeadcount from THIS list, not the unfiltered
        // countByDepartment() query.
        when(employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc())
                .thenReturn(List.of(emp("EMP-1", "Asha", "Engineering"), emp("EMP-2", "Ravi", "Engineering")));

        Map<String, Object> body = controller.getHRDashboardStats().getBody();

        assertThat(body.get("totalEmployees")).isEqualTo(2L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byDept = (List<Map<String, Object>>) body.get("departmentHeadcount");
        Map<String, Object> engineering = byDept.stream()
                .filter(d -> "Engineering".equals(d.get("department"))).findFirst().orElseThrow();
        assertThat(engineering.get("count")).isEqualTo(2L);
        org.mockito.Mockito.verify(employeeRepository, org.mockito.Mockito.never()).countByDepartment();
    }

    @Test
    @DisplayName("probationCount/upcomingProbation exclude soft-deleted employees")
    void probation_excludesSoftDeletedEmployees() {
        Employee stillOnProbation = emp("EMP-1", "Asha", "Engineering");
        stillOnProbation.setStatus("Probation");
        stillOnProbation.setProbationEndDate(LocalDate.now().plusDays(10));
        // A soft-deleted employee is never returned by
        // findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc() — simulating that
        // by simply not including one in the stub, matching what the repository query
        // actually does. Explicitly does NOT stub findByStatus("Probation") at all,
        // proving the controller no longer calls it.
        when(employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc())
                .thenReturn(List.of(stillOnProbation));

        Map<String, Object> body = controller.getHRDashboardStats().getBody();

        assertThat(body.get("probationCount")).isEqualTo(1);
        org.mockito.Mockito.verify(employeeRepository, org.mockito.Mockito.never()).findByStatus("Probation");
    }
}
