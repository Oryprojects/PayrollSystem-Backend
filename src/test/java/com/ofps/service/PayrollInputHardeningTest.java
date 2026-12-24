package com.ofps.service;

import com.ofps.controller.AttendanceReviewController;
import com.ofps.dto.EmployeeDTO;
import com.ofps.model.Employee;
import com.ofps.model.PayrollApproval;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollApprovalRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Hardening sweep after CALC-UI-001 (negative LOP accepted): the same defect class —
 * a numeric input that is negative, zero-where-positive-required, or malformed —
 * probed on every other write path found in the audit. Each case pins that the input
 * is rejected with a clear 400 instead of being stored, silently dropped, or a 500.
 */
class PayrollInputHardeningTest {

    // ── Employee compensation figures ─────────────────────────────────────────
    @Nested
    class EmployeeCompensation {

        private EmployeeService svc;

        @BeforeEach
        void setUp() {
            svc = new EmployeeService();
            ReflectionTestUtils.setField(svc, "employeeRepository", mock(EmployeeRepository.class));
        }

        private EmployeeDTO dto(Double annualCtc, Double salary) {
            EmployeeDTO dto = new EmployeeDTO();
            dto.setName("Test Person");
            dto.setEmail("test.person@oryfolks.com");
            dto.setAnnualCtc(annualCtc);
            dto.setSalary(salary);
            return dto;
        }

        @Test
        @DisplayName("negative annual CTC is rejected on create")
        void negativeCtcRejectedOnCreate() {
            assertThatThrownBy(() -> svc.createEmployee(dto(-600000.0, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                        assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(e.getReason()).isEqualTo("Annual CTC cannot be negative.");
                    });
        }

        @Test
        @DisplayName("negative salary is rejected on create")
        void negativeSalaryRejectedOnCreate() {
            assertThatThrownBy(() -> svc.createEmployee(dto(null, -45000.0)))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e ->
                            assertThat(e.getReason()).isEqualTo("Salary cannot be negative."));
        }

        @Test
        @DisplayName("negative annual CTC is rejected on update")
        void negativeCtcRejectedOnUpdate() {
            assertThatThrownBy(() -> svc.updateEmployee(1L, dto(-1.0, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e ->
                            assertThat(e.getReason()).isEqualTo("Annual CTC cannot be negative."));
        }

        @Test
        @DisplayName("negative salary is rejected on saveOrUpdate (bulk-upload path)")
        void negativeSalaryRejectedOnSaveOrUpdate() {
            assertThatThrownBy(() -> svc.saveOrUpdateEmployee(dto(null, -1.0)))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e ->
                            assertThat(e.getReason()).isEqualTo("Salary cannot be negative."));
        }

        @Test
        @DisplayName("whole-rupee CTC rule still enforced after the sign guard")
        void paiseCtcStillRejected() {
            assertThatThrownBy(() -> svc.createEmployee(dto(600000.50, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e ->
                            assertThat(e.getReason()).contains("whole-rupee"));
        }
    }

    // ── Correction endpoint: CTC override sign ────────────────────────────────
    @Nested
    class CorrectionOverride {

        private static final UUID RUN = UUID.randomUUID();
        private static final String EMP = "EMP-2024-001";

        private PayrollComputationService svc;

        @BeforeEach
        void setUp() {
            PayrollRunService runService = mock(PayrollRunService.class);
            PayrollAttendanceRecordRepository attendanceRepo = mock(PayrollAttendanceRecordRepository.class);
            EmployeeRepository employeeRepo = mock(EmployeeRepository.class);
            PayrollApprovalRepository approvalRepository = mock(PayrollApprovalRepository.class);

            PayrollRun run = new PayrollRun();
            run.setId(RUN);
            run.setStatus(PayrollRunStatus.MANAGER_REVIEW);
            when(runService.getActiveRun(RUN)).thenReturn(run);

            PayrollAttendanceRecord att = new PayrollAttendanceRecord();
            att.setRunId(RUN);
            att.setEmployeeId(EMP);
            when(attendanceRepo.findByRunIdAndEmployeeId(RUN, EMP)).thenReturn(Optional.of(att));

            Employee emp = new Employee();
            emp.setEmployeeId(EMP);
            emp.setDepartment("Engineering");
            when(employeeRepo.findByEmployeeId(EMP)).thenReturn(Optional.of(emp));

            emp.setReportingManager("manager@oryfolks.com");
            // the approval this person's pay waits on is their Reporting Manager's, and that manager rejected it
            PayrollApprovalService approvals = mock(PayrollApprovalService.class);
            when(approvals.teamKeyOf(emp)).thenReturn("manager@oryfolks.com");
            when(approvals.teamLabel("manager@oryfolks.com")).thenReturn("Reports of Demo Manager");
            PayrollApproval approval = new PayrollApproval();
            approval.setStatus(PayrollApproval.ApprovalStatus.REJECTED);
            when(approvalRepository.findByRunIdAndDepartmentName(RUN, "manager@oryfolks.com"))
                    .thenReturn(Optional.of(approval));

            svc = new PayrollComputationService();
            ReflectionTestUtils.setField(svc, "runService", runService);
            ReflectionTestUtils.setField(svc, "attendanceRepo", attendanceRepo);
            ReflectionTestUtils.setField(svc, "employeeRepo", employeeRepo);
            ReflectionTestUtils.setField(svc, "approvalRepository", approvalRepository);
            ReflectionTestUtils.setField(svc, "approvalService", approvals);
        }

        @Test
        @DisplayName("a NEGATIVE CTC override is a 400, not silently ignored")
        void negativeOverrideRejected() {
            assertThatThrownBy(() -> svc.correctAndRecompute(
                        RUN, EMP, 1.0, new BigDecimal("-45000"), "CTC", "admin"))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                        assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(e.getReason()).isEqualTo("ctcOverrideMonthly must be a positive amount.");
                    });
        }

        @Test
        @DisplayName("a ZERO CTC override is likewise rejected")
        void zeroOverrideRejected() {
            assertThatThrownBy(() -> svc.correctAndRecompute(
                        RUN, EMP, null, BigDecimal.ZERO, "CTC", "admin"))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e ->
                            assertThat(e.getReason()).isEqualTo("ctcOverrideMonthly must be a positive amount."));
        }
    }

    // ── Bulk-LOP endpoint: malformed bodies must be 400, never 500 ────────────
    @Nested
    class BulkLopParsing {

        private static final UUID RUN = UUID.randomUUID();

        private AttendanceReviewController controller;

        @BeforeEach
        void setUp() {
            controller = new AttendanceReviewController();
            ReflectionTestUtils.setField(controller, "reviewService", mock(AttendanceReviewService.class));
        }

        private int status(Map<String, Object> body) {
            ResponseEntity<?> resp = controller.bulkUpdateLop(RUN, body, null);
            return resp.getStatusCode().value();
        }

        @Test
        @DisplayName("missing lopDays → 400 (was NullPointerException → 500)")
        void missingLopDaysIs400() {
            assertThat(status(new HashMap<>(Map.of("recordIds", List.of(1, 2))))).isEqualTo(400);
        }

        @Test
        @DisplayName("string lopDays like \"abc\" → 400 (was ClassCastException → 500)")
        void stringLopDaysIs400() {
            assertThat(status(Map.of("recordIds", List.of(1), "lopDays", "abc"))).isEqualTo(400);
        }

        @Test
        @DisplayName("numeric string lopDays \"3\" is tolerated → not a 4xx/5xx parse failure")
        void numericStringLopDaysAccepted() {
            assertThat(status(Map.of("recordIds", List.of(1), "lopDays", "3"))).isEqualTo(200);
        }

        @Test
        @DisplayName("missing recordIds → 400")
        void missingRecordIdsIs400() {
            assertThat(status(Map.of("lopDays", 1))).isEqualTo(400);
        }

        @Test
        @DisplayName("non-numeric recordIds → 400")
        void junkRecordIdsIs400() {
            assertThat(status(Map.of("recordIds", List.of("x"), "lopDays", 1))).isEqualTo(400);
        }
    }
}
