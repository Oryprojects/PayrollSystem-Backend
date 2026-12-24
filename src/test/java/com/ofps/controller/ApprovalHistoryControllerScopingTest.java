package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.ApprovalHistory;
import com.ofps.security.AuthorizationService;
import com.ofps.service.ApprovalHistoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Found 2026-08-23 during the cross-portal audit: this feed had no ownership filter at
 * all — any authenticated MANAGER could request ?domains=PROFILE_UPDATE or
 * INVESTMENT_PROOF or EMPLOYEE_DOCUMENT (or omit domains for everything) and read
 * company-wide profile-change requests, tax-proof decisions, and KYC document verdicts
 * for every employee — none of which are a manager's payroll department review data.
 * Fixed by restricting MANAGER callers to the PAYROLL_DEPARTMENT domain only; ADMIN/HR remain unrestricted.
 * Narrowed again 2026-12-02: even that domain is only the manager's own sign-offs, because a manager answers for
 * their own reports and another manager's decisions are not theirs to read.
 */
class ApprovalHistoryControllerScopingTest {

    private ApprovalHistoryController ctrl;
    private ApprovalHistoryService approvalHistoryService;
    private AuthorizationService authz;

    @BeforeEach
    void setUp() {
        approvalHistoryService = mock(ApprovalHistoryService.class);
        authz = mock(AuthorizationService.class);

        ctrl = new ApprovalHistoryController();
        ReflectionTestUtils.setField(ctrl, "approvalHistoryService", approvalHistoryService);
        ReflectionTestUtils.setField(ctrl, "authz", authz);
    }

    private Authentication managerAuth() {
        return new UsernamePasswordAuthenticationToken("manager1", "pw", List.of());
    }

    private Authentication adminAuth() {
        return new UsernamePasswordAuthenticationToken("admin1", "pw", List.of());
    }

    @SuppressWarnings("unchecked")
    @Test
    void feed_managerRequestingOnlyDisallowedDomains_getsAnEmptyDomainSetNotSomeoneElsesData() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(approvalHistoryService.feed(any(), any(), anyInt())).thenReturn(List.of());

        ctrl.feed(List.of("INVESTMENT_PROOF", "PROFILE_UPDATE"), false, 100, managerAuth());

        org.mockito.ArgumentCaptor<Collection<ApprovalHistory.Domain>> captor =
                org.mockito.ArgumentCaptor.forClass(Collection.class);
        verify(approvalHistoryService).feed(captor.capture(), any(), eq(100));
        assertThat(captor.getValue()).isEmpty();
    }

    @SuppressWarnings("unchecked")
    @Test
    void feed_managerOmittingDomains_isNarrowedToPayrollDepartmentOnly() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(approvalHistoryService.feed(any(), any(), anyInt())).thenReturn(List.of());

        ctrl.feed(null, false, 100, managerAuth());

        org.mockito.ArgumentCaptor<Collection<ApprovalHistory.Domain>> captor =
                org.mockito.ArgumentCaptor.forClass(Collection.class);
        verify(approvalHistoryService).feed(captor.capture(), any(), eq(100));
        assertThat(captor.getValue()).containsExactly(ApprovalHistory.Domain.PAYROLL_DEPARTMENT);
    }

    @SuppressWarnings("unchecked")
    @Test
    void feed_managerRequestingPayrollDepartmentDomain_isAllowedThrough() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(approvalHistoryService.feed(any(), any(), anyInt())).thenReturn(List.of());

        ctrl.feed(List.of("PAYROLL_DEPARTMENT"), false, 100, managerAuth());

        org.mockito.ArgumentCaptor<Collection<ApprovalHistory.Domain>> captor =
                org.mockito.ArgumentCaptor.forClass(Collection.class);
        verify(approvalHistoryService).feed(captor.capture(), any(), eq(100));
        assertThat(captor.getValue()).containsExactly(ApprovalHistory.Domain.PAYROLL_DEPARTMENT);
    }

    @SuppressWarnings("unchecked")
    @Test
    void feed_adminRequestingEverything_isNotNarrowed() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);
        when(approvalHistoryService.feed(any(), any(), anyInt())).thenReturn(List.of());

        ctrl.feed(null, false, 100, adminAuth());

        org.mockito.ArgumentCaptor<Collection<ApprovalHistory.Domain>> captor =
                org.mockito.ArgumentCaptor.forClass(Collection.class);
        verify(approvalHistoryService).feed(captor.capture(), any(), eq(100));
        assertThat(captor.getValue()).containsExactlyInAnyOrder(ApprovalHistory.Domain.values());
    }

    @Test
    void trail_managerRequestingNonPayrollDomain_isForbidden() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);

        ResponseEntity<ApiResponse<List<Map<String, Object>>>> resp =
                ctrl.trail("INVESTMENT_PROOF", "42", managerAuth());

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void trail_managerRequestingPayrollDepartmentDomain_isAllowed() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(approvalHistoryService.trailFor(ApprovalHistory.Domain.PAYROLL_DEPARTMENT, "42"))
                .thenReturn(List.of());

        ResponseEntity<ApiResponse<List<Map<String, Object>>>> resp =
                ctrl.trail("PAYROLL_DEPARTMENT", "42", managerAuth());

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
    }

    @Test
    void trail_adminRequestingNonPayrollDomain_isAllowed() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);
        when(approvalHistoryService.trailFor(ApprovalHistory.Domain.INVESTMENT_PROOF, "42")).thenReturn(List.of());

        ResponseEntity<ApiResponse<List<Map<String, Object>>>> resp =
                ctrl.trail("INVESTMENT_PROOF", "42", adminAuth());

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
    }

    // ── 2026-12-02: a manager reads only their own sign-offs, whatever they ask for ──────────────────────────────

    @SuppressWarnings("unchecked")
    @Test
    void feed_manager_isAlwaysNarrowedToTheirOwnDecisions_evenWhenMineIsFalse() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(approvalHistoryService.feed(any(), any(), anyInt())).thenReturn(List.of());

        ctrl.feed(null, false, 100, managerAuth());

        verify(approvalHistoryService).feed(any(), eq("manager1"), eq(100));
    }

    @Test
    void feed_admin_seesEveryDecisionUnlessTheyAskForTheirOwn() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);
        when(approvalHistoryService.feed(any(), any(), anyInt())).thenReturn(List.of());

        ctrl.feed(null, false, 100, adminAuth());
        verify(approvalHistoryService).feed(any(), isNull(), eq(100));

        ctrl.feed(null, true, 100, adminAuth());
        verify(approvalHistoryService).feed(any(), eq("admin1"), eq(100));
    }

    @Test
    void trail_manager_getsOnlyTheRowsTheyDecided_notAnotherManagersSignOffs() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(false);
        when(approvalHistoryService.trailFor(ApprovalHistory.Domain.PAYROLL_DEPARTMENT, "run-1")).thenReturn(List.of(
                Map.<String, Object>of("decidedBy", "manager1", "department", "Engineering"),
                Map.<String, Object>of("decidedBy", "manager2", "department", "Sales"),
                Map.<String, Object>of("decidedBy", "Manager1", "department", "Finance")));

        ResponseEntity<ApiResponse<List<Map<String, Object>>>> resp = ctrl.trail("PAYROLL_DEPARTMENT", "run-1", managerAuth());

        assertThat(resp.getBody().getData()).extracting(row -> row.get("department")).containsExactly("Engineering", "Finance");
    }

    @Test
    void trail_hr_getsEveryRow() {
        when(authz.hasAnyRole(any(), eq("ADMIN"), eq("HR"))).thenReturn(true);
        when(approvalHistoryService.trailFor(ApprovalHistory.Domain.PAYROLL_DEPARTMENT, "run-1")).thenReturn(List.of(
                Map.<String, Object>of("decidedBy", "manager1"), Map.<String, Object>of("decidedBy", "manager2")));

        ResponseEntity<ApiResponse<List<Map<String, Object>>>> resp = ctrl.trail("PAYROLL_DEPARTMENT", "run-1", adminAuth());

        assertThat(resp.getBody().getData()).hasSize(2);
    }
}
