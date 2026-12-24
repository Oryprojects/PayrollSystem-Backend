package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.ProfileUpdateRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bug found 2026-08-21 (UAT, Final Phase): the "Attendance" KPI card's "most recent
 * run with ANY synced records" had no lock-status filter — the same anti-pattern already
 * fixed on the Employee and Manager attendance views. HR can start syncing a brand-new
 * period's attendance well before ATTENDANCE_LOCKED, so on day one of a new period this
 * card showed that in-progress sync's numbers exactly like a confirmed result. Now prefers
 * a LOCKED-or-later run and flags a fallback to an unlocked one as "provisional".
 */
class DashboardControllerAttendanceTest {

    private DashboardController ctrl;
    private PayrollRunRepository runRepo;
    private PayrollAttendanceRecordRepository attRepo;

    @BeforeEach
    void setUp() {
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        runRepo = mock(PayrollRunRepository.class);
        attRepo = mock(PayrollAttendanceRecordRepository.class);
        ProfileUpdateRequestRepository profileRepo = mock(ProfileUpdateRequestRepository.class);

        when(empRepo.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc()).thenReturn(List.of());
        when(profileRepo.countByStatus("Pending")).thenReturn(0L);

        ctrl = new DashboardController();
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(ctrl, "payrollAttendanceRecordRepository", attRepo);
        ReflectionTestUtils.setField(ctrl, "profileUpdateRequestRepository", profileRepo);
    }

    private PayrollRun run(String month, int year, PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(UUID.randomUUID());
        r.setMonth(month);
        r.setYear(year);
        r.setStatus(status);
        return r;
    }

    private PayrollAttendanceRecord rec(double present, double lop) {
        PayrollAttendanceRecord r = new PayrollAttendanceRecord();
        r.setPresentDays(present);
        r.setLopDays(lop);
        return r;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> attendanceSummary() {
        ResponseEntity<Map<String, Object>> resp = ctrl.getAdminStats();
        return (Map<String, Object>) resp.getBody().get("attendanceSummary");
    }

    @Test
    @DisplayName("A newer DRAFT run's in-progress sync is not preferred over an older LOCKED run's confirmed data")
    void prefersLockedRunOverNewerUnlockedRun() {
        PayrollRun draftSept = run("September", 2026, PayrollRunStatus.DRAFT);
        PayrollRun lockedAug = run("August", 2026, PayrollRunStatus.ATTENDANCE_LOCKED);
        when(runRepo.findAllOrderByYearDesc()).thenReturn(List.of(draftSept, lockedAug));
        when(attRepo.findByRunIdAndDeletedFalse(draftSept.getId())).thenReturn(List.of(rec(21, 0)));
        when(attRepo.findByRunIdAndDeletedFalse(lockedAug.getId())).thenReturn(List.of(rec(22, 1)));

        Map<String, Object> summary = attendanceSummary();

        assertThat(summary.get("period")).isEqualTo("August 2026");
        assertThat(summary.get("provisional")).isEqualTo(false);
        // present is fractional (half-day LOP splits 0.5/0.5), so it is a Double
        assertThat(summary.get("present")).isEqualTo(22.0);
    }

    private PayrollAttendanceRecord rec(double present, double paidLeave, double lop, String dept) {
        PayrollAttendanceRecord r = rec(present, lop);
        r.setAbsentDays(paidLeave);
        r.setTotalWorkingDays(20);
        r.setDepartment(dept);
        return r;
    }

    @Test
    @DisplayName("QA 28-Oct-2026: half-day paid leave is not cut to a whole day (card said '1 absent' for 1.5)")
    void halfDayPaidLeaveIsNotTruncated() {
        PayrollRun locked = run("October", 2026, PayrollRunStatus.ATTENDANCE_LOCKED);
        when(runRepo.findAllOrderByYearDesc()).thenReturn(List.of(locked));
        // the same pattern as the manager-dashboard bug: 18.5 present with 1.5 paid leave, 19.5 present with 0.5 LOP, ...
        when(attRepo.findByRunIdAndDeletedFalse(locked.getId())).thenReturn(List.of(
                rec(18.5, 1.5, 0, "Engineering"), rec(19.5, 0, 0.5, "Engineering"), rec(19, 0, 1, "Sales"), rec(20, 0, 0, "Sales")));

        ResponseEntity<Map<String, Object>> resp = ctrl.getAdminStats();
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) resp.getBody().get("attendanceSummary");

        assertThat(summary.get("present")).isEqualTo(77.0);
        assertThat(summary.get("paidLeave")).isEqualTo(1.5);   // was 1
        assertThat(summary.get("absent")).isEqualTo(1.5);      // LOP 0.5 + 1
        assertThat(summary.get("total")).isEqualTo(80L);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byDept = (List<Map<String, Object>>) resp.getBody().get("attendance");
        Map<String, Object> engineering = byDept.stream().filter(d -> "Engineering".equals(d.get("name"))).findFirst().orElseThrow();
        assertThat(engineering.get("PaidLeave")).isEqualTo(1.5);   // the department bar had the same cut
        assertThat(engineering.get("Present")).isEqualTo(38.0);
    }

    @Test
    @DisplayName("When nothing is confirmed yet, falls back to the unlocked run but marks it provisional")
    void fallsBackToUnlockedRunAndMarksProvisional() {
        PayrollRun draftSept = run("September", 2026, PayrollRunStatus.DRAFT);
        when(runRepo.findAllOrderByYearDesc()).thenReturn(List.of(draftSept));
        when(attRepo.findByRunIdAndDeletedFalse(draftSept.getId())).thenReturn(List.of(rec(21, 0)));

        Map<String, Object> summary = attendanceSummary();

        assertThat(summary.get("period")).isEqualTo("September 2026");
        assertThat(summary.get("provisional")).isEqualTo(true);
        assertThat(summary.get("present")).isEqualTo(21.0);
    }

    @Test
    @DisplayName("No run has any synced records at all: empty summary, not an error")
    void noRunsWithRecords_emptySummary() {
        when(runRepo.findAllOrderByYearDesc()).thenReturn(List.of());

        Map<String, Object> summary = attendanceSummary();

        assertThat(summary.get("period")).isNull();
        assertThat(summary.get("provisional")).isEqualTo(false);
    }

    @Test
    @DisplayName("Draft-box employees are not counted in Total Workforce, department headcount or the attendance totals")
    void removedEmployeesAreLeftOutOfTheCard() {
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        Employee live = new Employee(); live.setEmployeeId("EMP-1"); live.setIsDeleted(false);
        Employee removed = new Employee(); removed.setEmployeeId("EMP-2"); removed.setIsDeleted(true);
        when(empRepo.findAll()).thenReturn(List.of(live, removed));
        ReflectionTestUtils.setField(ctrl, "employeeRepository", empRepo);

        PayrollRun locked = run("September", 2026, PayrollRunStatus.ATTENDANCE_LOCKED);
        when(runRepo.findAllOrderByYearDesc()).thenReturn(List.of(locked));
        PayrollAttendanceRecord a = rec(18, 0, 2, "Engineering"); a.setEmployeeId("EMP-1");
        PayrollAttendanceRecord b = rec(20, 0, 0, "Engineering"); b.setEmployeeId("EMP-2");
        when(attRepo.findByRunIdAndDeletedFalse(locked.getId())).thenReturn(List.of(a, b));

        ResponseEntity<Map<String, Object>> resp = ctrl.getAdminStats();

        assertThat(resp.getBody().get("totalEmployees")).isEqualTo(1L);
        Map<String, Object> summary = (Map<String, Object>) resp.getBody().get("attendanceSummary");
        assertThat(summary.get("present")).isEqualTo(18.0);
        assertThat(summary.get("employeeCount")).isEqualTo(1);
    }
}
