package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.payroll.ApprovalStatusDTO;
import com.ofps.security.AuthorizationService;
import com.ofps.service.PayrollApprovalService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Payroll Approvals shows each Reporting Manager their own approval only (owner rule 2026-12-08): another manager's people, and what
 * was decided on them, are not theirs to see. Admin and HR follow the whole run.
 */
class WizardApprovalControllerScopeTest {

    private static final UUID RUN = UUID.randomUUID();

    private WizardApprovalController controller;
    private PayrollApprovalService approvals;
    private AuthorizationService authz;

    @BeforeEach
    void setUp() {
        approvals = mock(PayrollApprovalService.class);
        authz = mock(AuthorizationService.class);
        controller = new WizardApprovalController();
        ReflectionTestUtils.setField(controller, "approvalService", approvals);
        ReflectionTestUtils.setField(controller, "authorizationService", authz);
        when(approvals.getApprovalStatus(RUN)).thenAnswer(i -> status());
    }

    private static ApprovalStatusDTO status() {
        List<ApprovalStatusDTO.DepartmentApproval> rows = new ArrayList<>();
        rows.add(row("manager@oryfolks.com", "APPROVED"));
        rows.add(row("manager2@oryfolks.com", "PENDING"));
        rows.add(row(PayrollApprovalService.NO_MANAGER, "REJECTED"));   // Arjun: his Reporting Manager (Rahul) is an HR Executive, no manager
        rows.add(row("manager3@oryfolks.com", "PENDING"));
        ApprovalStatusDTO dto = new ApprovalStatusDTO();
        dto.setRunId(RUN);
        dto.setOverallStatus("MANAGER_REVIEW");
        dto.setApprovals(rows);
        dto.setPendingCount(2);
        return dto;
    }

    private static ApprovalStatusDTO.DepartmentApproval row(String key, String status) {
        ApprovalStatusDTO.DepartmentApproval a = new ApprovalStatusDTO.DepartmentApproval();
        a.setDepartmentName(key);
        a.setStatus(status);
        a.setTeam(true);
        a.setApproverEmail(PayrollApprovalService.NO_MANAGER.equals(key) ? null : key);
        return a;
    }

    private Authentication as(String username, String email, String... roles) {
        Authentication auth = new UsernamePasswordAuthenticationToken(username, "n/a", List.of());
        when(authz.resolvePrincipalEmail(auth)).thenReturn(email);
        boolean admin = List.of(roles).contains("ADMIN");
        boolean hr = List.of(roles).contains("HR");
        when(authz.hasAnyRole(auth, "ADMIN")).thenReturn(admin);
        when(authz.hasAnyRole(auth, "ADMIN", "HR")).thenReturn(admin || hr);
        when(authz.primaryRole(auth)).thenReturn(roles[0]);
        return auth;
    }

    private List<ApprovalStatusDTO.DepartmentApproval> seenBy(Authentication auth) {
        ResponseEntity<ApiResponse<ApprovalStatusDTO>> res = controller.getApprovalStatus(RUN, auth);
        return res.getBody().getData().getApprovals();
    }

    @Test
    @DisplayName("manager2 sees only his own approval, marked as his to decide, with his own pending count")
    void managerSeesOwnRowOnly() {
        Authentication m2 = as("manager2", "manager2@oryfolks.com", "MANAGER");

        ResponseEntity<ApiResponse<ApprovalStatusDTO>> res = controller.getApprovalStatus(RUN, m2);

        assertThat(res.getBody().getData().getApprovals()).singleElement().satisfies(a -> {
            assertThat(a.getDepartmentName()).isEqualTo("manager2@oryfolks.com");
            assertThat(a.isMine()).isTrue();
        });
        assertThat(res.getBody().getData().getPendingCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("manager@ does not see manager2's approval (manager2 reports to him), nor a third manager's, nor the one with no manager")
    void managerSeesOnlyHis() {
        assertThat(seenBy(as("manager", "manager@oryfolks.com", "MANAGER")))
                .extracting(ApprovalStatusDTO.DepartmentApproval::getDepartmentName).containsExactly("manager@oryfolks.com");
    }

    @Test
    @DisplayName("the Admin sees the whole run and has nothing to decide in it (owner, 2026-12-14)")
    void adminSeesAllDecidesOwn() {
        List<ApprovalStatusDTO.DepartmentApproval> rows = seenBy(as("admin", "admin@oryfolks.com", "ADMIN"));

        assertThat(rows).hasSize(4);
        assertThat(rows).filteredOn(a -> PayrollApprovalService.NO_MANAGER.equals(a.getDepartmentName())).noneMatch(ApprovalStatusDTO.DepartmentApproval::isMine);
    }

    @Test
    @DisplayName("Rahul, an HR Executive who does not handle payroll, sees no approval at all, Arjun's included")
    void rahulSeesNothing() {
        assertThat(seenBy(as("r.rahul", "r.rahul@oryfolks.com", "EMPLOYEE"))).isEmpty();
    }

    @Test
    @DisplayName("HR sees the whole run and decides none of it")
    void hrSeesAllDecidesNone() {
        List<ApprovalStatusDTO.DepartmentApproval> rows = seenBy(as("hr", "hr@oryfolks.com", "HR"));

        assertThat(rows).hasSize(4).noneMatch(ApprovalStatusDTO.DepartmentApproval::isMine);
    }

    @Test
    @DisplayName("approving someone else's people answers 403 with the reason")
    void forbiddenIs403() {
        Authentication m2 = as("manager2", "manager2@oryfolks.com", "MANAGER");
        when(approvals.approveByManager(eq(RUN), eq("manager@oryfolks.com"), eq("manager2"), eq("MANAGER"), any()))
                .thenThrow(new AccessDeniedException("Only their Reporting Manager (manager@oryfolks.com) reviews and approves the pay"));

        ResponseEntity<ApiResponse<ApprovalStatusDTO>> res =
                controller.approve(RUN, Map.of("teamKey", "manager@oryfolks.com"), m2);

        assertThat(res.getStatusCode().value()).isEqualTo(403);
        assertThat(res.getBody().getMessage()).contains("Only their Reporting Manager");
    }

    @Test
    @DisplayName("an older screen that still sends departmentName is read the same as teamKey")
    void departmentNameStillAccepted() {
        Authentication m2 = as("manager2", "manager2@oryfolks.com", "MANAGER");
        when(approvals.approveByManager(eq(RUN), eq("manager2@oryfolks.com"), anyString(), anyString(), any())).thenReturn(status());

        ResponseEntity<ApiResponse<ApprovalStatusDTO>> res =
                controller.approve(RUN, Map.of("departmentName", "manager2@oryfolks.com"), m2);

        assertThat(res.getStatusCode().value()).isEqualTo(200);
    }
}
