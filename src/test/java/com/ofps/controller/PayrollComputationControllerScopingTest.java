package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.payroll.DepartmentPayrollSummaryDTO;
import com.ofps.dto.payroll.PayrollRegisterRowDTO;
import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.PayrollComputationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Found 2026-08-23 during the cross-portal audit: getPayrollRegister and
 * getDepartmentSummary returned every department's numbers to ANY authenticated
 * MANAGER — a company-wide salary-data leak, not just "the manager's own department for
 * review" as the endpoint's own comment claimed. A MANAGER now gets exactly the people
 * who report to them, whatever their department (owner rule, 2026-11-30: whoever is
 * assigned to a manager is that manager's to review); ADMIN/HR remain unrestricted.
 */
class PayrollComputationControllerScopingTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollComputationController ctrl;
    private PayrollComputationService computationService;
    private AuthorizationService authz;
    private com.ofps.service.PayrollApprovalService approvalService;

    @BeforeEach
    void setUp() {
        computationService = mock(PayrollComputationService.class);
        authz = mock(AuthorizationService.class);

        ctrl = new PayrollComputationController();
        ReflectionTestUtils.setField(ctrl, "computationService", computationService);
        ReflectionTestUtils.setField(ctrl, "authz", authz);
        approvalService = mock(com.ofps.service.PayrollApprovalService.class);
        ReflectionTestUtils.setField(ctrl, "approvalService", approvalService);
    }

    private Authentication managerAuth() {
        return new UsernamePasswordAuthenticationToken("manager1", "pw", List.of());
    }

    private Authentication adminAuth() {
        return new UsernamePasswordAuthenticationToken("admin1", "pw", List.of());
    }

    private PayrollRegisterRowDTO row(String dept) {
        PayrollRegisterRowDTO r = new PayrollRegisterRowDTO();
        r.setDepartment(dept);
        return r;
    }

    private PayrollRegisterRowDTO row(String employeeId, String dept) {
        PayrollRegisterRowDTO r = row(dept);
        r.setEmployeeId(employeeId);
        return r;
    }

    private static Employee employee(String employeeId, boolean inDraftBox) {
        Employee e = new Employee();
        e.setEmployeeId(employeeId);
        e.setIsDeleted(inDraftBox);
        return e;
    }

    /**
     * Wires the REAL authorization rules for manager@oryfolks.com, whose own record is in Engineering, with
     * {@code reports} as the people who report to them. Returns that manager's authentication.
     */
    private Authentication realManagerWithReports(Employee... reports) {
        Employee own = employee("EMP-MGR", false);
        own.setDepartment("Engineering");
        return realManager(own, reports);
    }

    /** As {@link #realManagerWithReports}; {@code own} is the manager's own record, null for a sign-in that has none. */
    private Authentication realManager(Employee own, Employee... reports) {
        UserRepository users = mock(UserRepository.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        User login = new User();
        login.setUsername("manager@oryfolks.com");
        login.setEmail("manager@oryfolks.com");
        when(users.findByUsernameIgnoreCase("manager@oryfolks.com")).thenReturn(Optional.of(login));
        if (own != null) {
            when(employees.findByEmailIgnoreCase("manager@oryfolks.com")).thenReturn(Optional.of(own));
        }
        when(employees.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(reports));

        ReflectionTestUtils.setField(ctrl, "authz", new AuthorizationService(users, employees,
                mock(PayslipRepository.class), mock(AttendanceRecordRepository.class)));
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employees);
        return new UsernamePasswordAuthenticationToken("manager@oryfolks.com", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_MANAGER")));
    }

    @Test
    void payrollRegister_managerSeesExactlyTheirReports_whateverTheDepartment() {
        Authentication manager = realManagerWithReports(employee("EMP-1", false), employee("EMP-2", false));
        // EMP-3 is in the manager's own department but reports to someone else
        when(computationService.getPayrollRegister(RUN_ID)).thenReturn(List.of(
                row("EMP-1", "Engineering"), row("EMP-2", "Sales"), row("EMP-3", "Engineering")));

        ResponseEntity<ApiResponse<List<PayrollRegisterRowDTO>>> resp = ctrl.getPayrollRegister(RUN_ID, manager);

        assertThat(resp.getBody().getData()).extracting(PayrollRegisterRowDTO::getEmployeeId)
                .containsExactly("EMP-1", "EMP-2");
    }

    @Test
    void payrollRegister_managerWhoApprovesTheirOwnPaySeesTheirOwnLineToo() {
        Authentication manager = realManagerWithReports(employee("EMP-1", false));
        when(approvalService.approvesOwnPay("EMP-MGR", "manager@oryfolks.com")).thenReturn(true);
        when(computationService.getPayrollRegister(RUN_ID)).thenReturn(List.of(
                row("EMP-1", "Engineering"), row("EMP-MGR", "Engineering"), row("EMP-3", "Engineering")));

        ResponseEntity<ApiResponse<List<PayrollRegisterRowDTO>>> resp = ctrl.getPayrollRegister(RUN_ID, manager);

        assertThat(resp.getBody().getData()).extracting(PayrollRegisterRowDTO::getEmployeeId)
                .containsExactly("EMP-1", "EMP-MGR");
    }

    @Test
    void payrollRegister_managerSignInWithNoEmployeeRecordSeesTheirReports() {
        // manager@ is often a sign-in only: no record, so no department. A department filter left the approval page
        // saying "Nobody to show." while asking that manager to approve everyone's pay.
        Authentication manager = realManager(null, employee("EMP-1", false), employee("EMP-2", false));
        when(computationService.getPayrollRegister(RUN_ID)).thenReturn(List.of(
                row("EMP-1", "Engineering"), row("EMP-2", "Sales"), row("EMP-3", "Engineering")));

        ResponseEntity<ApiResponse<List<PayrollRegisterRowDTO>>> resp = ctrl.getPayrollRegister(RUN_ID, manager);

        assertThat(resp.getBody().getData()).extracting(PayrollRegisterRowDTO::getEmployeeId)
                .containsExactly("EMP-1", "EMP-2");
    }

    @Test
    void payrollRegister_adminSeesEveryDepartment() {
        when(computationService.getPayrollRegister(RUN_ID))
                .thenReturn(List.of(row("Engineering"), row("Sales")));
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);

        ResponseEntity<ApiResponse<List<PayrollRegisterRowDTO>>> resp =
                ctrl.getPayrollRegister(RUN_ID, adminAuth());

        assertThat(resp.getBody().getData()).hasSize(2);
    }

    private DepartmentPayrollSummaryDTO summary(String dept) {
        DepartmentPayrollSummaryDTO d = new DepartmentPayrollSummaryDTO();
        d.setDepartment(dept);
        return d;
    }

    @Test
    void departmentSummary_managerSummaryIsLimitedToDirectReports() {
        Authentication manager = realManagerWithReports(employee("EMP-1", false), employee("EMP-9", true));
        when(computationService.getDepartmentSummary(eq(RUN_ID), eq(java.util.Set.of("EMP-1"))))
                .thenReturn(List.of(summary("Engineering")));

        ResponseEntity<ApiResponse<List<DepartmentPayrollSummaryDTO>>> resp =
                ctrl.getDepartmentSummary(RUN_ID, manager);

        assertThat(resp.getBody().getData()).extracting(DepartmentPayrollSummaryDTO::getDepartment)
                .containsExactly("Engineering");
    }

    @Test
    void departmentSummary_adminAndHrSeeEveryone() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);
        when(computationService.getDepartmentSummary(eq(RUN_ID), isNull()))
                .thenReturn(List.of(summary("Engineering"), summary("Finance")));

        assertThat(ctrl.getDepartmentSummary(RUN_ID, adminAuth()).getBody().getData()).hasSize(2);
    }
}
