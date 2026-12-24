package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The "Employee Data Sync Check" reconciles the employee master against the run's
 * ACTUALLY-SYNCED attendance rows (what compute consumes) — never a live provider
 * re-fetch. It must:
 *   - flag an active employee with no synced row as MISSING (blocks proceed),
 *   - flag a synced row for a non-active employee as UNKNOWN_IN_MASTER (blocks proceed),
 *   - report "not synced yet" when the run has no attendance at all.
 * Pure unit test — no Spring context.
 */
class EmployeeReconciliationTest {

    private static final UUID RUN = UUID.randomUUID();

    private EmployeeReconciliationController ctrl;
    private EmployeeRepository empRepo;
    private PayrollRunRepository runRepo;
    private PayrollAttendanceRecordRepository attRepo;

    @BeforeEach
    void setUp() {
        empRepo  = mock(EmployeeRepository.class);
        runRepo  = mock(PayrollRunRepository.class);
        attRepo  = mock(PayrollAttendanceRecordRepository.class);

        ctrl = new EmployeeReconciliationController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(ctrl, "payrollAttendanceRepo", attRepo);

        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setCycleStart(LocalDate.of(2026, 5, 21));
        run.setCycleEnd(LocalDate.of(2026, 6, 20));
        when(runRepo.findById(RUN)).thenReturn(Optional.of(run));
    }

    private Employee active(String id, String name) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setDepartment("Engineering");
        e.setStatus("Active");
        e.setIsDeleted(false);
        return e;
    }

    private Employee probation(String id, String name) {
        Employee e = active(id, name);
        e.setStatus("Probation");
        return e;
    }

    private PayrollAttendanceRecord storedAtt(String id, String name, String source) {
        PayrollAttendanceRecord r = new PayrollAttendanceRecord();
        r.setRunId(RUN);
        r.setEmployeeId(id);
        r.setEmployeeName(name);
        r.setDepartment("Engineering");
        r.setSyncSource(source);
        return r;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> reconcile() {
        ResponseEntity<?> resp = ctrl.reconcile(RUN);
        return (Map<String, Object>) resp.getBody();
    }

    @Test
    @DisplayName("every active employee has a synced row → in sync, canProceed")
    @SuppressWarnings("unchecked")
    void cleanRun_isInSync() {
        when(empRepo.findAll())
                .thenReturn(List.of(active("EMP-1", "Asha"), active("EMP-2", "Ravi")));
        when(attRepo.findByRunIdAndDeletedFalse(RUN)).thenReturn(List.of(
                storedAtt("EMP-1", "Asha", "EXCEL_UPLOAD"),
                storedAtt("EMP-2", "Ravi", "EXCEL_UPLOAD")));

        Map<String, Object> body = reconcile();
        Map<String, Object> summary = (Map<String, Object>) body.get("summary");

        assertThat(summary.get("matched")).isEqualTo(2);
        assertThat(summary.get("missing")).isEqualTo(0);
        assertThat(summary.get("unknownInMaster")).isEqualTo(0);
        assertThat(body.get("canProceed")).isEqualTo(true);
    }

    @Test
    @DisplayName("active employee with NO synced row → MISSING, blocks proceed (the 9-vs-10 bug)")
    @SuppressWarnings("unchecked")
    void activeEmployeeWithoutSyncedRow_isMissing_blocksProceed() {
        // Master has 2 active employees; only EMP-1 was synced (EMP-2 added later).
        when(empRepo.findAll())
                .thenReturn(List.of(active("EMP-1", "Asha"), active("EMP-2", "Ravi")));
        when(attRepo.findByRunIdAndDeletedFalse(RUN)).thenReturn(List.of(
                storedAtt("EMP-1", "Asha", "HRMS")));

        Map<String, Object> body = reconcile();
        Map<String, Object> summary = (Map<String, Object>) body.get("summary");
        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");

        assertThat(summary.get("matched")).isEqualTo(1);
        assertThat(summary.get("missing")).isEqualTo(1);
        assertThat(summary.get("syncedCount")).isEqualTo(1);
        assertThat(summary.get("masterCount")).isEqualTo(2);
        assertThat(body.get("canProceed")).isEqualTo(false); // must NOT say "In sync"
        assertThat(rows).anySatisfy(r -> {
            assertThat(r.get("employeeId")).isEqualTo("EMP-2");
            assertThat(r.get("status")).isEqualTo("MISSING_IN_ATTENDANCE");
        });
    }

    @Test
    @DisplayName("RUN-005: stored row for a DELETED employee → UNKNOWN_IN_MASTER, blocks proceed")
    @SuppressWarnings("unchecked")
    void staleStoredRowForDeletedEmployee_blocksProceed() {
        when(empRepo.findAll())
                .thenReturn(List.of(active("EMP-1", "Asha"), active("EMP-2", "Ravi")));
        // EMP-GONE was deleted after an earlier sync but its row still lingers.
        when(attRepo.findByRunIdAndDeletedFalse(RUN)).thenReturn(List.of(
                storedAtt("EMP-1", "Asha", "EXCEL_UPLOAD"),
                storedAtt("EMP-2", "Ravi", "EXCEL_UPLOAD"),
                storedAtt("EMP-GONE", "sai krishna", "HRMS")));

        Map<String, Object> body = reconcile();
        Map<String, Object> summary = (Map<String, Object>) body.get("summary");
        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");

        assertThat(summary.get("unknownInMaster")).isEqualTo(1);
        assertThat(body.get("canProceed")).isEqualTo(false);
        assertThat(rows).anySatisfy(r -> {
            assertThat(r.get("employeeId")).isEqualTo("EMP-GONE");
            assertThat(r.get("status")).isEqualTo("UNKNOWN_IN_MASTER");
        });
    }

    @Test
    @DisplayName("RUN-009: a Probation employee with no synced row is MISSING too, not invisible to the guard")
    @SuppressWarnings("unchecked")
    void probationEmployeeWithoutSyncedRow_isMissing() {
        // Master has one Active + one Probation employee; only the Active one was synced.
        when(empRepo.findAll())
                .thenReturn(List.of(active("EMP-1", "Asha"), probation("EMP-2", "Priya")));
        when(attRepo.findByRunIdAndDeletedFalse(RUN)).thenReturn(List.of(
                storedAtt("EMP-1", "Asha", "EXCEL_UPLOAD")));

        Map<String, Object> body = reconcile();
        Map<String, Object> summary = (Map<String, Object>) body.get("summary");
        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("rows");

        assertThat(summary.get("missing")).isEqualTo(1);
        assertThat(summary.get("masterCount")).isEqualTo(2);
        assertThat(body.get("canProceed")).isEqualTo(false);
        assertThat(rows).anySatisfy(r -> {
            assertThat(r.get("employeeId")).isEqualTo("EMP-2");
            assertThat(r.get("status")).isEqualTo("MISSING_IN_ATTENDANCE");
        });
    }

    @Test
    @DisplayName("run with no synced attendance → available=false (empty state, not a zero panel)")
    void noAttendanceYet_reportsNotSynced() {
        when(attRepo.findByRunIdAndDeletedFalse(RUN)).thenReturn(List.of());

        Map<String, Object> body = reconcile();

        assertThat(body.get("available")).isEqualTo(false);
        assertThat(body.get("synced")).isEqualTo(false);
    }
}
