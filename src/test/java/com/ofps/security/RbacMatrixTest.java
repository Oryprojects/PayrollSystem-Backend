package com.ofps.security;

import com.ofps.config.DataSeeder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * RBAC matrix — locks in the Phase 0 authorization model (URL rules + method-level
 * {@code @PreAuthorize}) across representative endpoints for every role tier.
 *
 * No Docker: a lightweight H2 context (profile {@code test}) boots the REAL
 * SecurityConfig, JwtAuthenticationFilter and AuthorizationService. Data is
 * irrelevant — every assertion is about 401/403 (blocked) vs not (allowed-through),
 * which is decided before any row is read. {@link DataSeeder} is mocked out so the
 * context start is deterministic and free of seed side effects.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RbacMatrixTest {

    @Autowired
    private MockMvc mvc;

    /** Keep context startup deterministic — no seeded users/payslips. */
    @MockBean
    private DataSeeder dataSeeder;

    private enum Who { ANON, EMPLOYEE, MANAGER, HR, ADMIN }

    private RequestPostProcessor as(Who who) {
        if (who == Who.ANON) return req -> req;
        return user(who.name().toLowerCase())
                .authorities(new SimpleGrantedAuthority("ROLE_" + who.name()));
    }

    /**
     * Perform GET as the given principal and return the HTTP status. If the request
     * throws AFTER passing security (e.g. a downstream DB error on an allowed endpoint),
     * return 599 — a sentinel meaning "security allowed it through, then it errored".
     * Security denials (401/403) are returned as responses, never thrown.
     */
    private int status(Who who, String path) throws Exception {
        try {
            MvcResult res = mvc.perform(get(path).with(as(who))).andReturn();
            return res.getResponse().getStatus();
        } catch (Exception passedSecurityThenFailed) {
            return 599;
        }
    }

    private void assertAllowed(Who who, String path) throws Exception {
        int s = status(who, path);
        assertThat(s)
                .as("%s GET %s should be ALLOWED through security (got %d)", who, path, s)
                .isNotIn(401, 403);
    }

    private void assertBlocked(Who who, String path) throws Exception {
        int s = status(who, path);
        assertThat(s)
                .as("%s GET %s should be BLOCKED (got %d)", who, path, s)
                .isIn(401, 403);
    }

    /**
     * Same idea as {@link #status}, but for a multipart POST. A real (even tiny) file
     * part is required: Spring MVC resolves @RequestParam MultipartFile arguments BEFORE
     * the @PreAuthorize-checked proxy invocation runs, so a request with no file at all
     * would 400 on argument binding for every role, never reaching the security check —
     * that would make a blocked and an allowed request indistinguishable.
     */
    private int multipartStatus(Who who, String path) throws Exception {
        try {
            org.springframework.mock.web.MockMultipartFile file = new org.springframework.mock.web.MockMultipartFile(
                    "file", "t.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    new byte[]{1, 2, 3});
            MvcResult res = mvc.perform(multipart(path).file(file).with(as(who))).andReturn();
            return res.getResponse().getStatus();
        } catch (Exception passedSecurityThenFailed) {
            return 599;
        }
    }

    private void assertMultipartBlocked(Who who, String path) throws Exception {
        int s = multipartStatus(who, path);
        assertThat(s)
                .as("%s POST %s should be BLOCKED (got %d)", who, path, s)
                .isIn(401, 403);
    }

    /** Same idea as {@link #status}, but for a JSON PUT with an empty-but-valid body
     *  (EmployeeDTO has no @NotBlank/@NotNull fields, so `{}` passes @Valid binding and
     *  reaches the @PreAuthorize check rather than 400-ing on argument resolution). */
    private int putStatus(Who who, String path) throws Exception {
        try {
            MvcResult res = mvc.perform(put(path).with(as(who))
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andReturn();
            return res.getResponse().getStatus();
        } catch (Exception passedSecurityThenFailed) {
            return 599;
        }
    }

    private void assertPutBlocked(Who who, String path) throws Exception {
        int s = putStatus(who, path);
        assertThat(s)
                .as("%s PUT %s should be BLOCKED (got %d)", who, path, s)
                .isIn(401, 403);
    }

    private void assertPutAllowed(Who who, String path) throws Exception {
        int s = putStatus(who, path);
        assertThat(s)
                .as("%s PUT %s should be ALLOWED through security (got %d)", who, path, s)
                .isNotIn(401, 403);
    }

    /** A JSON POST with an empty-but-valid body: it reaches the @PreAuthorize check, and a role that passes it gets a 400 or a 404. */
    private int postStatus(Who who, String path) throws Exception {
        try {
            MvcResult res = mvc.perform(post(path).with(as(who))
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andReturn();
            return res.getResponse().getStatus();
        } catch (Exception passedSecurityThenFailed) {
            return 599;
        }
    }

    private void assertPostBlocked(Who who, String path) throws Exception {
        int s = postStatus(who, path);
        assertThat(s)
                .as("%s POST %s should be BLOCKED (got %d)", who, path, s)
                .isIn(401, 403);
    }

    private void assertPostAllowed(Who who, String path) throws Exception {
        int s = postStatus(who, path);
        assertThat(s)
                .as("%s POST %s should be ALLOWED through security (got %d)", who, path, s)
                .isNotIn(401, 403);
    }

    private void assertMultipartAllowed(Who who, String path) throws Exception {
        int s = multipartStatus(who, path);
        assertThat(s)
                .as("%s POST %s should be ALLOWED through security (got %d)", who, path, s)
                .isNotIn(401, 403);
    }

    @Test
    @DisplayName("moving a whole run's status is not manager work: a manager signs off through approvals/approve, own people only")
    void runStatusPatch_isClosedToManagers() throws Exception {
        String path = "/api/v1/payroll/runs/00000000-0000-0000-0000-000000000000/status";
        assertThat(patchRunStatus(Who.ANON, path)).isIn(401, 403);
        assertThat(patchRunStatus(Who.EMPLOYEE, path)).isEqualTo(403);
        assertThat(patchRunStatus(Who.MANAGER, path)).isEqualTo(403);
        assertThat(patchRunStatus(Who.HR, path)).isNotIn(401, 403);
        assertThat(patchRunStatus(Who.ADMIN, path)).isNotIn(401, 403);
    }

    private int patchRunStatus(Who who, String path) throws Exception {
        try {
            return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(path).with(as(who))
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"targetStatus\":\"APPROVED\"}"))
                    .andReturn().getResponse().getStatus();
        } catch (Exception passedSecurityThenFailed) {
            return 599;
        }
    }

    // ── permitAll ───────────────────────────────────────────────────────────────
    @Test
    @DisplayName("permitAll: /api/auth/ping open to everyone incl. anonymous")
    void ping_isPublic() throws Exception {
        for (Who w : Who.values()) assertAllowed(w, "/api/auth/ping");
    }

    // ── authenticated (any logged-in user) ──────────────────────────────────────
    @Test
    @DisplayName("authenticated: /api/employee/payslips — any role in, anonymous out")
    void essPayslips_authenticatedOnly() throws Exception {
        assertBlocked(Who.ANON, "/api/employee/payslips");
        assertAllowed(Who.EMPLOYEE, "/api/employee/payslips");
        assertAllowed(Who.MANAGER, "/api/employee/payslips");
        assertAllowed(Who.HR, "/api/employee/payslips");
        assertAllowed(Who.ADMIN, "/api/employee/payslips");
    }

    // ── ADMIN-only ───────────────────────────────────────────────────────────────
    // /api/admin/approvals/count moved here from the HR+ADMIN group: profile-update
    // and loan approvals (and their badge count) were deliberately restricted to
    // Admin only in commit 83819a0 — the approval queues HR could previously see
    // are no longer theirs to act on, so the count is Admin-only too.
    @Test
    @DisplayName("ADMIN-only: dashboard stats, loans, approvals count")
    void adminOnly() throws Exception {
        for (String path : new String[]{
                "/api/admin/dashboard/stats",
                "/api/admin/loans",
                "/api/admin/approvals/count"}) {
            assertBlocked(Who.ANON, path);
            assertBlocked(Who.EMPLOYEE, path);
            assertBlocked(Who.MANAGER, path);
            assertBlocked(Who.HR, path);
            assertAllowed(Who.ADMIN, path);
        }
    }

    // ── HR + ADMIN ───────────────────────────────────────────────────────────────
    @Test
    @DisplayName("HR+ADMIN: hr dashboard, admin reports (admin-subtree un-shadowed)")
    void hrAndAdmin() throws Exception {
        for (String path : new String[]{
                "/api/hr/dashboard/stats",
                "/api/admin/reports/employees"}) {
            assertBlocked(Who.ANON, path);
            assertBlocked(Who.EMPLOYEE, path);
            assertBlocked(Who.MANAGER, path);
            assertAllowed(Who.HR, path);
            assertAllowed(Who.ADMIN, path);
        }
    }

    // ── Employees directory (added 2026-08-21 — was previously untested here) ─────
    @Test
    @DisplayName("HR+ADMIN: /api/employees, /api/employees/deleted — MANAGER and EMPLOYEE blocked")
    void employeesDirectory_hrAndAdmin() throws Exception {
        for (String path : new String[]{"/api/employees", "/api/employees/deleted"}) {
            assertBlocked(Who.ANON, path);
            assertBlocked(Who.EMPLOYEE, path);
            assertBlocked(Who.MANAGER, path);
            assertAllowed(Who.HR, path);
            assertAllowed(Who.ADMIN, path);
        }
    }

    @Test
    @DisplayName("ADMIN only: /api/employees/template now lists the managers' e-mails, so it is no longer public")
    void employeeTemplate_adminOnly() throws Exception {
        String path = "/api/employees/template";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.MANAGER, path);
        assertBlocked(Who.HR, path);
        assertAllowed(Who.ADMIN, path);
    }

    // ── Bulk employee upload — ADMIN only. Reversed 2026-09 (HR/Manager/Employee
    // panel security audit): HR previously got HR+ADMIN access here (found
    // 2026-08-21, see git history), but HR was later scoped down to read-only on the
    // employee roster project-wide — HR can review employees but never create,
    // import, edit or delete them; only ADMIN does. BulkUploadController's
    // class-level @PreAuthorize now reads ADMIN-only accordingly.
    @Test
    @DisplayName("the Reporting Manager dropdown list: HR and Admin only")
    void reportingManagerChoices_hrAndAdminOnly() throws Exception {
        String path = "/api/employees/reporting-managers";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.MANAGER, path);
        assertAllowed(Who.HR, path);
        assertAllowed(Who.ADMIN, path);
    }

    @Test
    @DisplayName("ADMIN only: POST /api/employees/bulk — HR, MANAGER and EMPLOYEE blocked")
    void employeeBulkUpload_adminOnly() throws Exception {
        String path = "/api/employees/bulk";
        assertMultipartBlocked(Who.ANON, path);
        assertMultipartBlocked(Who.EMPLOYEE, path);
        assertMultipartBlocked(Who.MANAGER, path);
        assertMultipartBlocked(Who.HR, path);
        assertMultipartAllowed(Who.ADMIN, path);
    }

    // ── PUT /api/employees/{id} — ADMIN only, plus a MANAGER self-only path
    // (AuthorizationService.isSelfById; unit-tested separately in
    // AuthorizationServiceIsSelfByIdTest since it needs a real Employee row to
    // exercise the self-match, which this no-seed-data H2 context deliberately
    // doesn't have). HR was removed from this endpoint's @PreAuthorize in the 2026-09
    // HR/Manager/Employee panel security audit — HR is read-only on the employee
    // roster now, so it must be blocked here like EMPLOYEE/ANON, not allowed like
    // ADMIN. A MANAGER with no matching Employee row here is correctly blocked too
    // (isSelfById has nothing to match) — that's the "not self" case working as
    // designed, not a gap in this test.
    @Test
    @DisplayName("PUT /api/employees/{id}: ADMIN unconditionally allowed, HR now blocked (read-only roster)")
    void updateEmployee_adminOnlyNowThatHrIsReadOnly() throws Exception {
        String path = "/api/employees/1";
        assertPutBlocked(Who.ANON, path);
        assertPutBlocked(Who.EMPLOYEE, path);
        assertPutBlocked(Who.HR, path);
        assertPutAllowed(Who.ADMIN, path);
    }

    // ── ADMIN only: reset another person's two-factor sign-in (account recovery) ────
    @Test
    @DisplayName("ADMIN only: POST /api/admin/security/two-factor/reset — HR, Manager, Employee and anonymous are blocked")
    void adminSecurityTwoFactorReset_adminOnly() throws Exception {
        String path = "/api/admin/security/two-factor/reset";
        for (Who w : new Who[] { Who.ANON, Who.EMPLOYEE, Who.MANAGER, Who.HR }) {
            assertThat(postStatus(w, path)).as("%s POST %s should be BLOCKED", w, path).isIn(401, 403);
        }
        // ADMIN passes security (the empty body is then refused with 400 by the controller itself).
        assertThat(postStatus(Who.ADMIN, path)).as("ADMIN POST %s should reach the controller", path)
                .isNotIn(401, 403);
    }

    // ── HR only: staff-side support ticket queue (single-owner queue) ─────────────
    @Test
    @DisplayName("HR only: /api/hr/support-tickets — ADMIN, MANAGER and EMPLOYEE blocked")
    void staffSupportTicketQueue_hrOnly() throws Exception {
        String path = "/api/hr/support-tickets";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.MANAGER, path);
        assertBlocked(Who.ADMIN, path);
        assertAllowed(Who.HR, path);
    }

    // ── Admin only: admin-side support ticket queue (single-owner queue) ───────────
    @Test
    @DisplayName("Admin only: /api/admin/support-tickets — HR, MANAGER and EMPLOYEE blocked")
    void adminSupportTicketQueue_adminOnly() throws Exception {
        String path = "/api/admin/support-tickets";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.MANAGER, path);
        assertBlocked(Who.HR, path);
        assertAllowed(Who.ADMIN, path);
    }

    // ── HR only: investment proof verification queue (single-owner queue) ─────────
    @Test
    @DisplayName("HR only: /api/hr/investment-proofs — ADMIN, MANAGER and EMPLOYEE blocked")
    void hrInvestmentProofQueue_hrOnly() throws Exception {
        String path = "/api/hr/investment-proofs";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.MANAGER, path);
        assertBlocked(Who.ADMIN, path);
        assertAllowed(Who.HR, path);
    }

    // ── HR only: employee document verification queue (single-owner queue) ────────
    @Test
    @DisplayName("HR only: /api/hr/employee-documents — ADMIN, MANAGER and EMPLOYEE blocked")
    void hrEmployeeDocumentQueue_hrOnly() throws Exception {
        String path = "/api/hr/employee-documents";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.MANAGER, path);
        assertBlocked(Who.ADMIN, path);
        assertAllowed(Who.HR, path);
    }

    // ── authenticated: employee document self-service (any role in, anon out) ─────
    @Test
    @DisplayName("authenticated: /api/employee/documents — any role in, anonymous out")
    void employeeDocumentsSelfService_authenticatedOnly() throws Exception {
        String path = "/api/employee/documents";
        assertBlocked(Who.ANON, path);
        assertAllowed(Who.EMPLOYEE, path);
        assertAllowed(Who.MANAGER, path);
        assertAllowed(Who.HR, path);
        assertAllowed(Who.ADMIN, path);
    }

    // ── authenticated: new employee self-service endpoints (any role in, anon out) ─
    @Test
    @DisplayName("authenticated: investment proofs, salary revisions, pay updates, notification "
            + "prefs, employee support tickets — any role in, anonymous out")
    void newEmployeeSelfServiceEndpoints_authenticatedOnly() throws Exception {
        for (String path : new String[]{
                "/api/employee/investment-proofs",
                "/api/employee/salary-revisions",
                "/api/employee/pay-updates",
                "/api/employee/notification-preferences",
                "/api/employee/support-tickets"}) {
            assertBlocked(Who.ANON, path);
            assertAllowed(Who.EMPLOYEE, path);
            assertAllowed(Who.MANAGER, path);
            assertAllowed(Who.HR, path);
            assertAllowed(Who.ADMIN, path);
        }
    }

    // ── MANAGER + ADMIN ──────────────────────────────────────────────────────────
    @Test
    @DisplayName("MANAGER+ADMIN: /api/manager/team (HR excluded)")
    void managerAndAdmin() throws Exception {
        String path = "/api/manager/team";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.HR, path);
        assertAllowed(Who.MANAGER, path);
        assertAllowed(Who.ADMIN, path);
    }

    // ── Compensation: managers propose, HR/Admin decide ──────────────────────────
    @Test
    @DisplayName("MANAGER+ADMIN: the manager side of Compensation (team, pay months, requests) — HR and EMPLOYEE blocked")
    void managerCompensation_managerAndAdminOnly() throws Exception {
        for (String path : new String[]{
                "/api/manager/compensation/team",
                "/api/manager/compensation/pay-months",
                "/api/manager/compensation/structure",
                "/api/manager/compensation/run-check?runId=" + java.util.UUID.randomUUID(),
                "/api/manager/compensation/requests"}) {
            assertBlocked(Who.ANON, path);
            assertBlocked(Who.EMPLOYEE, path);
            assertBlocked(Who.HR, path);
            assertAllowed(Who.MANAGER, path);
            assertAllowed(Who.ADMIN, path);
        }
    }

    @Test
    @DisplayName("skipped months for a payment: not for HR or EMPLOYEE (a manager gets a 403 of their own for someone off their team)")
    void skippedMonths_notForHrOrEmployee() throws Exception {
        String path = "/api/manager/compensation/skipped-months?employeeId=EMP-1";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.HR, path);
    }

    @Test
    @DisplayName("MANAGER+ADMIN: proposing a raise or a payment, and withdrawing a request — HR and EMPLOYEE blocked")
    void managerCompensationWrites_managerAndAdminOnly() throws Exception {
        for (String path : new String[]{
                "/api/manager/compensation/increments",
                "/api/manager/compensation/adjustments",
                "/api/manager/compensation/requests/1/cancel"}) {
            assertPostBlocked(Who.ANON, path);
            assertPostBlocked(Who.EMPLOYEE, path);
            assertPostBlocked(Who.HR, path);
            assertPostAllowed(Who.MANAGER, path);
            assertPostAllowed(Who.ADMIN, path);
        }
    }

    @Test
    @DisplayName("HR only: deciding a compensation request — ADMIN, MANAGER and EMPLOYEE blocked (those who propose never approve)")
    void hrCompensationDecisions_hrOnly() throws Exception {
        for (String path : new String[]{
                "/api/hr/compensation-requests/1/approve",
                "/api/hr/compensation-requests/1/reject"}) {
            assertPostBlocked(Who.ANON, path);
            assertPostBlocked(Who.EMPLOYEE, path);
            assertPostBlocked(Who.MANAGER, path);
            assertPostBlocked(Who.ADMIN, path);
            assertPostAllowed(Who.HR, path);
        }
    }

    @Test
    @DisplayName("HR only: the Compensation review queue — ADMIN, MANAGER and EMPLOYEE blocked (a proposer cannot read the queue they feed)")
    void hrCompensationQueue_hrOnly() throws Exception {
        for (String path : new String[]{"/api/hr/compensation-requests", "/api/hr/compensation-requests/pending-count"}) {
            assertBlocked(Who.ANON, path);
            assertBlocked(Who.EMPLOYEE, path);
            assertBlocked(Who.MANAGER, path);
            assertBlocked(Who.ADMIN, path);
            assertAllowed(Who.HR, path);
        }
    }

    @Test
    @DisplayName("Compensation pay structure: HR and ADMIN read it, only ADMIN saves it — MANAGER and EMPLOYEE blocked")
    void compensationStructure_hrReadsAdminSaves() throws Exception {
        String path = "/api/settings/compensation-structure";
        assertBlocked(Who.ANON, path);
        assertBlocked(Who.EMPLOYEE, path);
        assertBlocked(Who.MANAGER, path);
        assertAllowed(Who.HR, path);
        assertAllowed(Who.ADMIN, path);

        assertPutBlocked(Who.ANON, path);
        assertPutBlocked(Who.EMPLOYEE, path);
        assertPutBlocked(Who.MANAGER, path);
        assertPutBlocked(Who.HR, path);       // HR sees the structure it works under; changing it is the Admin's call
        assertPutAllowed(Who.ADMIN, path);
    }

    // ── deprecated stub is fully sealed ──────────────────────────────────────────
    @Test
    @DisplayName("denyAll: deprecated PayrollController stub is blocked for everyone")
    void payrollStub_sealed() throws Exception {
        for (Who w : Who.values()) assertBlocked(w, "/api/payroll/records/1");
    }
}
