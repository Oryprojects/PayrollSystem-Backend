package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.ProfileUpdateRequest;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.ProfileUpdateRequestRepository;
import com.ofps.service.AuditLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA regression DASH-004 + approval-history scoping. Pure unit tests (no Spring):
 * /history plus /count must stay scoped to the decisions ADMIN actually makes —
 * profile updates. Department payroll sign-offs belong to the manager and are served
 * by the payroll approvals endpoint. The Loan/Advance feature (and its LOAN history
 * domain) was removed entirely on 2026-09-02 — see CLAUDE.md §17 — so this file no
 * longer exercises loan approve/reject; it used to, and DASH-004 itself was a loans-
 * list NPE, but that endpoint is gone along with the feature.
 */
class ApprovalsHistoryTest {

    private ApprovalsController ctrl;
    private ProfileUpdateRequestRepository profileRepo;
    private EmployeeRepository empRepo;
    private com.ofps.service.ApprovalLedgerFixture ledger;

    @BeforeEach
    void setUp() {
        profileRepo  = mock(ProfileUpdateRequestRepository.class);
        empRepo      = mock(EmployeeRepository.class);

        ledger = new com.ofps.service.ApprovalLedgerFixture();

        ctrl = new ApprovalsController();
        ReflectionTestUtils.setField(ctrl, "profileRepo", profileRepo);
        ReflectionTestUtils.setField(ctrl, "employeeRepo", empRepo);
        ReflectionTestUtils.setField(ctrl, "auditLogService", mock(AuditLogService.class));
        ReflectionTestUtils.setField(ctrl, "notificationService",
                mock(com.ofps.service.NotificationService.class));
        ReflectionTestUtils.setField(ctrl, "approvalHistoryService", ledger.service());
        // A mocked void method is a no-op by default (never throws) — correctly simulates
        // "the requested value passed validation" for these history/scoping-focused tests,
        // which aren't exercising validateSelfServiceFieldUpdate's own logic.
        ReflectionTestUtils.setField(ctrl, "employeeService", mock(com.ofps.service.EmployeeService.class));
        ReflectionTestUtils.setField(ctrl, "changeRequests", new com.ofps.service.ProfileChangeRequests(
                profileRepo, mock(com.ofps.service.EmployeeService.class)));

        when(empRepo.findByEmployeeId(anyString())).thenReturn(Optional.empty());
    }

    /** Decide a profile update through the controller so the ledger row is written the real way. */
    private void decideProfile(ProfileUpdateRequest p, String action, String reason) {
        when(profileRepo.findById(p.getId())).thenReturn(Optional.of(p));
        if ("approve".equals(action)) {
            ctrl.approveProfileUpdate(p.getId(), reason == null ? null : Map.of("reason", reason), () -> "admin");
        } else {
            ctrl.rejectProfileUpdate(p.getId(), Map.of("reason", reason), () -> "admin");
        }
    }

    private ProfileUpdateRequest profileRequest(Long id, String employeeId, String name) {
        ProfileUpdateRequest p = new ProfileUpdateRequest();
        p.setId(id);
        p.setEmployeeId(employeeId);
        p.setEmployeeName(name);
        p.setFieldName("phone");
        p.setStatus("Pending");
        return p;
    }

    /** applyFieldChange (called from approveProfileUpdate, 2026-08-21 fix) now requires
     *  the target Employee to actually exist — approving a request for an unknown
     *  employee correctly fails instead of silently marking "Approved" anyway. Tests
     *  that decide a profile update through the real controller need a real employee
     *  behind that id, overriding the blanket Optional.empty() stub from setUp(). */
    private void stubRealEmployee(String employeeId) {
        Employee e = new Employee();
        e.setId(1L);
        e.setEmployeeId(employeeId);
        e.setName(employeeId);
        when(empRepo.findByEmployeeId(employeeId)).thenReturn(Optional.of(e));
    }

    @Test
    @DisplayName("history: admin feed carries only admin's own remit (profile updates), newest first")
    void history_isScopedToAdminsOwnDecisions() {
        stubRealEmployee("EMP-1");
        decideProfile(profileRequest(1L, "EMP-1", "Asha"), "approve", null);

        stubRealEmployee("EMP-3");
        decideProfile(profileRequest(3L, "EMP-3", "Ravi"), "reject", "Invalid document");

        // A request nobody decided leaves no ledger row at all.
        profileRequest(2L, "EMP-2", "Never decided");

        List<Map<String, Object>> h = ctrl.getApprovalHistory(100, false, () -> "admin").getBody();

        assertThat(h).hasSize(2);
        // Newest first: EMP-3's rejection was decided after EMP-1's approval.
        assertThat(h.get(0).get("type")).isEqualTo("PROFILE_UPDATE");
        assertThat(h.get(0).get("decision")).isEqualTo("Rejected");
        assertThat(h.get(0).get("reason")).isEqualTo("Invalid document");
        assertThat(h.get(1).get("type")).isEqualTo("PROFILE_UPDATE");
        assertThat(h.get(1).get("decidedBy")).isEqualTo("admin");
    }

    @Test
    @DisplayName("history: only admin's own decision types can appear — never PAYROLL_RUN or LOAN")
    void history_onlyEverContainsAdminsOwnTypes() {
        stubRealEmployee("EMP-1");
        decideProfile(profileRequest(1L, "EMP-1", "Asha"), "approve", null);

        // Department sign-offs are the manager's decision and are served by
        // GET /api/v1/payroll/approvals/history. Guard the invariant, not the wiring:
        // the feed asks the ledger for exactly one domain and must never widen — in
        // particular it must never resurrect LOAN, retired from the domain enum.
        List<Map<String, Object>> h = ctrl.getApprovalHistory(100, false, () -> "admin").getBody();

        assertThat(h).isNotEmpty();
        assertThat(h).allMatch(m -> "PROFILE_UPDATE".equals(m.get("type")));
        assertThat(h).noneMatch(m -> "PAYROLL_DEPARTMENT".equals(m.get("type")));
        assertThat(h).noneMatch(m -> "LOAN".equals(m.get("type")));
    }

    @Test
    @DisplayName("count: admin's pending total covers only profile updates")
    void count_excludesPayrollRunsAndLoans() {
        when(profileRepo.countByStatus("Pending")).thenReturn(2L);

        Map<String, Long> counts = ctrl.getPendingCount().getBody();

        assertThat(counts).doesNotContainKey("payrollRuns");
        assertThat(counts).doesNotContainKey("loans");
        assertThat(counts.get("total")).isEqualTo(2L);
    }
}
