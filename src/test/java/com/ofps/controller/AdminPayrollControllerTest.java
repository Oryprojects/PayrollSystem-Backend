package com.ofps.controller;

import com.ofps.model.AttendancePeriod;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bugs found 2026-08-21 while testing HR's "Payroll" page (/hr/payroll →
 * PayRunDetails.jsx, which calls this controller's run-status/payslip-status endpoints):
 *
 * 1. The employee filter used on /process, /salary-comparison and /payslip-status
 *    (`!"Inactive".equalsIgnoreCase(status)`) never excluded anyone — "Inactive" is not a
 *    real Employee.status value — and never checked isDeleted either. Same bug class as
 *    QA bugs RUN-005/RUN-009 already fixed in StubAttendanceProvider; this controller
 *    never got the same fix. Terminated/Absconded/Deceased and soft-deleted employees
 *    showed up as permanent PENDING rows on the HR Payroll page forever after they left.
 * 2. /process's re-processing guard only checked the literal strings "PAID" and
 *    "COMPUTED", silently letting a direct call through for MANAGER_REVIEW, APPROVED, or
 *    PAYMENT_INITIATED — the three FSM states in between — and regressing the run's status
 *    back to COMPUTED with no audit trail. This legacy endpoint has no live frontend
 *    caller, but nothing at the HTTP layer stopped a direct call from exploiting this.
 */
class AdminPayrollControllerTest {

    private AdminPayrollController ctrl;
    private EmployeeRepository employeeRepository;
    private PayrollRunRepository payrollRunRepository;
    private AttendancePeriodRepository attendancePeriodRepository;
    private com.ofps.repository.PayslipRepository payslipRepository;
    private com.ofps.repository.PayrollRecordRepository recordRepository;

    private Employee emp(String id, String status, boolean deleted) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(id);
        e.setStatus(status);
        e.setIsDeleted(deleted);
        return e;
    }

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        payrollRunRepository = mock(PayrollRunRepository.class);
        attendancePeriodRepository = mock(AttendancePeriodRepository.class);

        ctrl = new AdminPayrollController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", payrollRunRepository);
        ReflectionTestUtils.setField(ctrl, "attendancePeriodRepository", attendancePeriodRepository);
        payslipRepository = mock(com.ofps.repository.PayslipRepository.class);
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepository);
        recordRepository = mock(com.ofps.repository.PayrollRecordRepository.class);
        ReflectionTestUtils.setField(ctrl, "payrollRecordRepository", recordRepository);

        com.ofps.service.PayPeriodCalculator payPeriodCalculator = mock(com.ofps.service.PayPeriodCalculator.class);
        when(payPeriodCalculator.getSalaryDay(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(java.time.LocalDate.of(2026, 8, 31));
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", payPeriodCalculator);
    }

    @Test
    void getPayslipStatus_excludesTerminatedAndSoftDeletedEmployees() {
        when(employeeRepository.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false),
                emp("EMP-2", "Terminated", false),      // real status, but no longer employed
                emp("EMP-3", "Active", true)));          // soft-deleted
        when(payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(anyString(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.empty());
        when(payslipRepository.findByMonthAndYear(anyString(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of());

        @SuppressWarnings("unchecked")
        ResponseEntity<Map<String, Object>> resp =
                (ResponseEntity<Map<String, Object>>) ctrl.getPayslipStatus("August", 2026);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> slips = (List<Map<String, Object>>) resp.getBody().get("employees");
        List<String> includedIds = slips.stream().map(s -> (String) s.get("employeeId")).toList();

        assertThat(includedIds).contains("EMP-1");
        assertThat(includedIds).doesNotContain("EMP-2", "EMP-3");
    }

    /** Pay Run Details for a paid August listed September joiners as PENDING (seen 2026-12-13). */
    @Test
    void getPayslipStatus_listsOnlyThatMonthsPeople() {
        Employee paid = emp("EMP-1", "Active", false);
        Employee leftSince = emp("EMP-2", "Terminated", false);       // paid in August, gone today
        Employee joinedSince = emp("EMP-3", "Active", false);
        joinedSince.setJoinDate(java.time.LocalDate.of(2026, 9, 1));
        Employee notInRun = emp("EMP-4", "Active", false);            // long-standing, but not on August's run
        notInRun.setJoinDate(java.time.LocalDate.of(2022, 1, 1));
        when(employeeRepository.findAll()).thenReturn(List.of(paid, leftSince, joinedSince, notInRun));

        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setStatus(PayrollRunStatus.PAID);
        when(payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc("August", 2026)).thenReturn(Optional.of(run));
        when(payslipRepository.findByMonthAndYear("August", 2026)).thenReturn(List.of());
        when(recordRepository.findByRunId(run.getId())).thenReturn(List.of(record("EMP-1"), record("EMP-2")));

        assertThat(listedIds("August", 2026)).containsExactly("EMP-1", "EMP-2");

        // still open (not signed off): someone employed in the cycle with no record yet is pending, a later joiner is not
        run.setStatus(PayrollRunStatus.COMPUTED);
        assertThat(listedIds("August", 2026)).containsExactly("EMP-1", "EMP-2", "EMP-4");
    }

    private com.ofps.model.PayrollRecord record(String employeeId) {
        com.ofps.model.PayrollRecord r = new com.ofps.model.PayrollRecord();
        r.setEmployeeId(employeeId);
        return r;
    }

    @SuppressWarnings("unchecked")
    private List<String> listedIds(String month, int year) {
        Map<String, Object> body = (Map<String, Object>) ctrl.getPayslipStatus(month, year).getBody();
        return ((List<Map<String, Object>>) body.get("employees")).stream().map(s -> (String) s.get("employeeId")).toList();
    }

    @Test
    void processPayroll_refusesToRegressAnApprovedRunBackToComputed() {
        AttendancePeriod approvedPeriod = new AttendancePeriod();
        approvedPeriod.setPayMonth("August");
        approvedPeriod.setPayYear(2026);
        approvedPeriod.setStatus("APPROVED");
        when(attendancePeriodRepository.findByPayMonthAndPayYear("August", 2026))
                .thenReturn(Optional.of(approvedPeriod));

        PayrollRun approvedRun = new PayrollRun();
        approvedRun.setId(UUID.randomUUID());
        approvedRun.setStatus(PayrollRunStatus.APPROVED); // already past manager sign-off
        approvedRun.setProcessedBy("hr.priya");
        when(payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc("August", 2026))
                .thenReturn(Optional.of(approvedRun));

        ResponseEntity<?> resp = ctrl.processPayroll(
                Map.of("month", "August", "year", 2026), (Principal) () -> "hr.priya");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        assertThat(body.get("status")).isEqualTo("APPROVED");
        assertThat(approvedRun.getStatus()).isEqualTo(PayrollRunStatus.APPROVED); // never mutated
    }

    @Test
    void processPayroll_stillAllowsProcessingADraftMonth() {
        AttendancePeriod approvedPeriod = new AttendancePeriod();
        approvedPeriod.setPayMonth("September");
        approvedPeriod.setPayYear(2026);
        approvedPeriod.setStatus("APPROVED");
        when(attendancePeriodRepository.findByPayMonthAndPayYear("September", 2026))
                .thenReturn(Optional.of(approvedPeriod));
        // No existing run at all for this month — must NOT be blocked by the guard.
        when(payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc("September", 2026))
                .thenReturn(Optional.empty());
        when(employeeRepository.findAll()).thenReturn(List.of());

        ResponseEntity<?> resp = ctrl.processPayroll(
                Map.of("month", "September", "year", 2026), (Principal) () -> "hr.priya");

        // Falls through past the guard to "No active employees found to process" (400,
        // different reason) rather than the "already processed" guard message — proves
        // the guard itself didn't fire for a month with no existing run.
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        assertThat(body.get("error")).isEqualTo("No active employees found to process.");
    }
}
