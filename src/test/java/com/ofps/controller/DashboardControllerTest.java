package com.ofps.controller;

import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.ProfileUpdateRequestRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Admin dashboard headcount. History: found 2026-08-21, "Total Workforce" counted soft-deleted
 * employees (it was read from employeeRepository.count()). Superseded 2026-09-11 by a product
 * decision: Total Employees and the Headcount-by-Dept donut now use the SAME period as the rest
 * of the card, i.e. the employees the last payroll run's attendance actually covered, not
 * today's live roster. That also settles the soft-delete case: DashboardController no longer
 * holds an EmployeeRepository, so a live-roster count cannot creep back in unnoticed.
 */
class DashboardControllerTest {

    private DashboardController ctrl;

    private PayrollAttendanceRecord rec(String employeeId, String dept) {
        PayrollAttendanceRecord r = new PayrollAttendanceRecord();
        r.setEmployeeId(employeeId);
        r.setDepartment(dept);
        r.setPresentDays(20.0);
        r.setLopDays(0.0);
        return r;
    }

    /** Wires a controller whose latest LOCKED run's attendance is {@code lastRunRecords}. */
    private void wire(List<PayrollAttendanceRecord> lastRunRecords) {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setMonth("July");
        run.setYear(2026);
        run.setStatus(PayrollRunStatus.ATTENDANCE_LOCKED);

        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        when(runRepo.findAllOrderByYearDesc()).thenReturn(List.of(run));

        PayrollAttendanceRecordRepository attRepo = mock(PayrollAttendanceRecordRepository.class);
        when(attRepo.findByRunIdAndDeletedFalse(run.getId())).thenReturn(lastRunRecords);

        ProfileUpdateRequestRepository profileRepo = mock(ProfileUpdateRequestRepository.class);
        when(profileRepo.countByStatus(any())).thenReturn(0L);

        ctrl = new DashboardController();
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(ctrl, "payrollAttendanceRecordRepository", attRepo);
        ReflectionTestUtils.setField(ctrl, "profileUpdateRequestRepository", profileRepo);
    }

    @Test
    @SuppressWarnings("unchecked")
    void totalEmployeesAndHeadcount_comeFromTheLastRunsAttendance() {
        wire(List.of(rec("EMP-1", "Engineering"), rec("EMP-2", "Engineering"), rec("EMP-3", "Sales")));

        ResponseEntity<Map<String, Object>> resp = ctrl.getAdminStats();
        Map<String, Object> body = resp.getBody();

        assertThat(body.get("totalEmployees")).isEqualTo(3L);
        assertThat(body.get("totalDepartments")).isEqualTo(2);

        List<Map<String, Object>> byDept = (List<Map<String, Object>>) body.get("departmentWiseHeadcount");
        Map<String, Object> engineering = byDept.stream()
                .filter(d -> "Engineering".equals(d.get("department"))).findFirst().orElseThrow();
        assertThat(engineering.get("count")).isEqualTo(2L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyDepartmentBarHasANameAndItsEmployeeCount() {
        // BuG-004: a record with an empty department used to become a bar with no name under it, and
        // "Engineering " beside "Engineering" became two bars, each with a smaller employee count.
        wire(List.of(rec("EMP-1", "Engineering"), rec("EMP-2", " Engineering "), rec("EMP-3", ""),
                rec("EMP-4", "   "), rec("EMP-5", null), rec("EMP-6", "Sales")));

        Map<String, Object> body = ctrl.getAdminStats().getBody();
        List<Map<String, Object>> bars = (List<Map<String, Object>>) body.get("attendance");

        assertThat(bars).extracting(b -> (String) b.get("name")).containsExactlyInAnyOrder("Engineering", "Other", "Sales");
        assertThat(bars).allSatisfy(b -> assertThat((String) b.get("name")).isNotBlank());
        assertThat(bars.stream().filter(b -> "Engineering".equals(b.get("name"))).findFirst().orElseThrow()
                .get("employeeCount")).isEqualTo(2L);
        assertThat(bars.stream().filter(b -> "Other".equals(b.get("name"))).findFirst().orElseThrow()
                .get("employeeCount")).isEqualTo(3L);
        // the headcount donut and the department total are built from the same grouping
        assertThat(body.get("totalDepartments")).isEqualTo(3);
        List<Map<String, Object>> headcount = (List<Map<String, Object>>) body.get("departmentWiseHeadcount");
        assertThat(headcount).extracting(d -> (String) d.get("department")).containsExactlyInAnyOrder("Engineering", "Other", "Sales");
    }

    @Test
    void statsCannotReadTheUnfilteredEmployeeRepository() {
        // The headcount still comes from the run's attendance records. DashboardController holds an
        // EmployeeRepository only to drop Draft-box employees from those records (BuG-005 follow-up,
        // 2026-10-29); it must never fall back to the unfiltered count()/countByDepartment() that the
        // 2026-08-21 bug was about.
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        when(empRepo.findAll()).thenReturn(List.of());
        wire(List.of(rec("EMP-1", "Engineering")));
        ReflectionTestUtils.setField(ctrl, "employeeRepository", empRepo);

        ctrl.getAdminStats();

        org.mockito.Mockito.verify(empRepo, org.mockito.Mockito.never()).count();
        org.mockito.Mockito.verify(empRepo, org.mockito.Mockito.never()).countByDepartment();
    }
}
