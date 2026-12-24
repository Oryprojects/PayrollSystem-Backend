package com.ofps.service;

import com.ofps.dto.payroll.ApprovalStatusDTO;
import com.ofps.model.PayrollApproval;
import com.ofps.model.PayrollRunStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The owner's rule, in their words (2026-12-08): "all the employees whoever the reporting manager they only review the salary
 * calculations, while reviewing they only can edit, delete, modify, update etc and also salary raise proposal like salary increment,
 * bonus, performance allowance, arrears etc also they only responsible to do."
 *
 * <p>And the mistake it corrects: "a manager belongs to which dept those dept employees only he can perform all those things".
 * Departments decide nothing here. manager2 sits in Sales and approves somu and Nitish (Engineering) and Priya (Human Resources)
 * because they report to him; he cannot touch Neelakant, who is in Sales but reports to manager@.
 *
 * <p>The people are those of the live server ({@link ApprovalWorld#liveLike}), where both managers report to admin@. An Admin
 * approves nobody's pay (owner, 2026-12-14): a manager with no manager above them approves their own, and a run with anyone
 * else who has no manager cannot be sent for approval.
 * The proposals half of the rule (who
 * raises an increment, bonus, allowance or arrears) has one exception the owner kept: a manager does not propose for HR staff or for
 * other managers, the Admin does, and HR decides. That is tested with the proposals ({@code CompensationRequestService}), not here.
 */
class PayrollReportingManagerApprovalTest {

    private static final String ADMIN = "admin@oryfolks.com";
    private static final String MANAGER = "manager@oryfolks.com";
    private static final String MANAGER2 = "manager2@oryfolks.com";
    private static final String NO_MANAGER = PayrollApprovalService.NO_MANAGER;

    private static ApprovalWorld submitted() {
        ApprovalWorld w = ApprovalWorld.liveLike(PayrollRunStatus.COMPUTED);
        w.svc.submitForApproval(w.runId, "hr", "HR");
        return w;
    }

    private static ApprovalStatusDTO.DepartmentApproval rowOf(ApprovalWorld w, String key) {
        return w.svc.getApprovalStatus(w.runId).getApprovals().stream()
                .filter(a -> key.equals(a.getDepartmentName())).findFirst().orElseThrow();
    }

    @Nested
    @DisplayName("1. the salary calculation of every employee is reviewed by their own Reporting Manager")
    class OneApprovalPerReportingManager {

        @Test
        @DisplayName("the run waits on one approval per Reporting Manager, never one per department")
        void onePerReportingManager() {
            ApprovalWorld w = submitted();

            assertThat(w.table).extracting(PayrollApproval::getDepartmentName)
                    .containsExactlyInAnyOrder(MANAGER, MANAGER2);
            assertThat(w.table).allMatch(a -> a.getStatus() == PayrollApproval.ApprovalStatus.PENDING);
            assertThat(w.run.getStatus()).isEqualTo(PayrollRunStatus.MANAGER_REVIEW);
        }

        @Test
        @DisplayName("manager2 (Sales) reviews somu and Nitish (Engineering) and Priya (Human Resources): they report to him")
        void manager2ReviewsHisReportsInAnyDepartment() {
            ApprovalWorld w = submitted();

            ApprovalStatusDTO.DepartmentApproval row = rowOf(w, MANAGER2);
            assertThat(row.getEmployeeIds()).containsExactlyInAnyOrder("EMP-DEMO-MGR2", "EMP-2026-002", "EMP-2026-004", "EMP002", "EMP003");
            assertThat(row.getDepartments()).containsExactly("Engineering", "Finance", "Human Resources", "Sales");
            assertThat(row.getApproverName()).isEqualTo("Reports of Demo Manager Two");
        }

        @Test
        @DisplayName("someone whose Reporting Manager is no manager (Arjun naming Rahul, an HR Executive) stops the run being sent, by name")
        void noManagerStopsTheRun() {
            ApprovalWorld w = ApprovalWorld.liveLike(PayrollRunStatus.COMPUTED);
            w.people.get("EMP003").setReportingManager("r.rahul@oryfolks.com");

            assertThatThrownBy(() -> w.svc.submitForApproval(w.runId, "hr", "HR"))
                    .hasMessageContaining("approved by their Reporting Manager")
                    .hasMessageContaining("Arjun Reddy (EMP003)");
            assertThat(w.table).isEmpty();
            assertThat(w.run.getStatus()).isEqualTo(PayrollRunStatus.COMPUTED);
        }

        @Test
        @DisplayName("a manager with no manager above them has their own pay on their own approval, with their team's")
        void managersApproveTheirOwnPay() {
            ApprovalWorld w = submitted();

            assertThat(rowOf(w, MANAGER).getEmployeeIds()).contains("EMP-DEMO-MGR", "EMP-DEMO-ADMIN", "EMP-2024-005")
                    .doesNotContain("EMP-DEMO-MGR2");
            assertThat(rowOf(w, MANAGER2).getEmployeeIds()).contains("EMP-DEMO-MGR2").doesNotContain("EMP-DEMO-MGR");
            assertThat(w.svc.approvesOwnPay("EMP-DEMO-MGR", MANAGER)).isTrue();
            assertThat(w.svc.approvesOwnPay("EMP-DEMO-MGR", MANAGER2)).isFalse();
            assertThat(w.svc.approvesOwnPay("EMP-2024-005", "u.neelakant@oryfolks.com")).isFalse();
        }

        @Test
        @DisplayName("anyone else who reports to the Admin stops the run: the Admin approves nobody's pay")
        void anEmployeeReportingToTheAdminStopsTheRun() {
            ApprovalWorld w = ApprovalWorld.liveLike(PayrollRunStatus.COMPUTED);
            w.people.get("EMP-2024-001").setReportingManager(ADMIN);

            assertThatThrownBy(() -> w.svc.submitForApproval(w.runId, "hr", "HR"))
                    .hasMessageContaining("Siva Kumar Chundru (EMP-2024-001)")
                    .hasMessageNotContaining("Demo Manager");
        }

        @Test
        @DisplayName("a manager who has another manager above them is approved by that manager, not by themselves")
        void aManagerWithAManagerIsNotSelfApproved() {
            ApprovalWorld w = ApprovalWorld.liveLike(PayrollRunStatus.COMPUTED);
            w.people.get("EMP-DEMO-MGR2").setReportingManager(MANAGER);
            w.svc.submitForApproval(w.runId, "hr", "HR");

            assertThat(rowOf(w, MANAGER).getEmployeeIds()).contains("EMP-DEMO-MGR2");
            assertThat(rowOf(w, MANAGER2).getEmployeeIds()).doesNotContain("EMP-DEMO-MGR2");
        }

        @Test
        @DisplayName("each Reporting Manager is told how many of their own people wait on them; nobody else is told")
        void eachIsToldOfTheirOwnPeople() {
            ApprovalWorld w = submitted();

            verify(w.notifications).notifyByEmail(eq(MANAGER2), any(), anyString(),
                    contains("The pay of 5 people (yours included)"), anyString(), eq(w.runId.toString()));
            verify(w.notifications, never()).notifyByEmail(eq(ADMIN), any(), anyString(), anyString(), anyString(), anyString());
            verify(w.notifications, never()).notifyByEmail(eq("r.rahul@oryfolks.com"), any(), anyString(), anyString(), anyString(), anyString());
            verify(w.notifications, never()).notifyByEmail(eq("hr@oryfolks.com"), any(), anyString(), anyString(), anyString(), anyString());
        }
    }

    @Nested
    @DisplayName("2. only the Reporting Manager approves or rejects; a department gives nobody that right")
    class OnlyTheReportingManagerDecides {

        @Test
        @DisplayName("manager2 approves his reports")
        void manager2Approves() {
            ApprovalWorld w = submitted();

            w.svc.approveByManager(w.runId, MANAGER2, "manager2", "MANAGER");

            assertThat(w.approval(MANAGER2).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.APPROVED);
            assertThat(w.approval(MANAGER2).getApprovedBy()).isEqualTo("manager2");
        }

        @Test
        @DisplayName("the mistake: manager2 cannot approve Neelakant's pay because Neelakant is in Sales; he reports to manager@")
        void notByDepartment() {
            ApprovalWorld w = submitted();

            assertThatThrownBy(() -> w.svc.approveByManager(w.runId, MANAGER, "manager2", "MANAGER"))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Only their Reporting Manager");
            assertThatThrownBy(() -> w.svc.rejectByManager(w.runId, MANAGER, "manager2", "MANAGER", "Neelakant's LOP"))
                    .isInstanceOf(AccessDeniedException.class);
            assertThat(w.approval(MANAGER).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.PENDING);
        }

        @Test
        @DisplayName("manager@ cannot approve manager2's reports, though manager2 reports to him")
        void notAnotherManagersReports() {
            ApprovalWorld w = submitted();

            assertThatThrownBy(() -> w.svc.approveByManager(w.runId, MANAGER2, "manager", "MANAGER"))
                    .isInstanceOf(AccessDeniedException.class);
        }

        @Test
        @DisplayName("the Admin approves and rejects nobody's pay: there is no Admin approval and no Admin override")
        void adminDecidesNothing() {
            ApprovalWorld w = submitted();

            for (String key : List.of(MANAGER, MANAGER2)) {
                assertThatThrownBy(() -> w.svc.approveByManager(w.runId, key, "admin", "ADMIN"))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> w.svc.rejectByManager(w.runId, key, "admin", "ADMIN", "no"))
                        .isInstanceOf(AccessDeniedException.class);
                assertThat(w.approval(key).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.PENDING);
            }
        }

        @Test
        @DisplayName("a manager approves their own pay with their team's, and the audit line says so")
        void approvesOwnPayAndSaysSo() {
            ApprovalWorld w = submitted();

            w.svc.approveByManager(w.runId, MANAGER, "manager", "MANAGER");

            assertThat(w.approval(MANAGER).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.APPROVED);
            verify(w.audit).log(eq("manager"), eq("MANAGER_APPROVE"), eq("PAYROLL_APPROVAL"), contains("their own pay included"));
        }

        @Test
        @DisplayName("an employee entered as their own Reporting Manager is never approved by themselves: the run is not sent")
        void selfReportingEmployeeStopsTheRun() {
            ApprovalWorld w = ApprovalWorld.liveLike(PayrollRunStatus.COMPUTED);
            w.people.get("EMP-2024-005").setReportingManager("u.neelakant@oryfolks.com");

            assertThatThrownBy(() -> w.svc.submitForApproval(w.runId, "hr", "HR"))
                    .hasMessageContaining("Neelakant (EMP-2024-005)");
        }

        @Test
        @DisplayName("HR cannot approve anyone's pay: HR decides proposals, the Reporting Manager decides the calculation")
        void hrDoesNotApprove() {
            ApprovalWorld w = submitted();

            assertThatThrownBy(() -> w.svc.approveByManager(w.runId, MANAGER2, "hr", "HR"))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Nested
    @DisplayName("3. the run is paid only when every Reporting Manager has approved; a rejection holds it")
    class TheRunWaitsForEveryone {

        @Test
        @DisplayName("one of two approved: still waiting; the other approves: APPROVED")
        void approvedWhenAllHave() {
            ApprovalWorld w = submitted();

            w.svc.approveByManager(w.runId, MANAGER2, "manager2", "MANAGER");
            assertThat(w.run.getStatus()).isEqualTo(PayrollRunStatus.MANAGER_REVIEW);

            w.svc.approveByManager(w.runId, MANAGER, "manager", "MANAGER");
            assertThat(w.run.getStatus()).isEqualTo(PayrollRunStatus.APPROVED);
        }

        @Test
        @DisplayName("manager2 rejects somu's pay: the run is held, and the other approval stands")
        void aRejectionHolds() {
            ApprovalWorld w = submitted();
            w.svc.approveByManager(w.runId, MANAGER, "manager", "MANAGER");

            w.svc.rejectByManager(w.runId, MANAGER2, "manager2", "MANAGER", "somu's LOP days are wrong");

            assertThat(w.run.getStatus()).isEqualTo(PayrollRunStatus.MANAGER_REVIEW);
            assertThat(w.approval(MANAGER2).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.REJECTED);
            assertThat(w.approval(MANAGER).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.APPROVED);
        }

        @Test
        @DisplayName("after HR fixes it and resets it, only manager2 can approve it again (not manager@, whom manager2 reports to)")
        void afterTheFixOnlyManager2() {
            ApprovalWorld w = submitted();
            w.svc.rejectByManager(w.runId, MANAGER2, "manager2", "MANAGER", "somu's LOP days are wrong");

            w.svc.resetDepartmentToPending(w.runId, MANAGER2, "hr", "HR", "LOP corrected");

            assertThatThrownBy(() -> w.svc.approveByManager(w.runId, MANAGER2, "manager", "MANAGER"))
                    .isInstanceOf(AccessDeniedException.class);
            w.svc.approveByManager(w.runId, MANAGER2, "manager2", "MANAGER");
            assertThat(w.approval(MANAGER2).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.APPROVED);
        }
    }

    @Nested
    @DisplayName("4. a change after the approval goes back to that employee's Reporting Manager only")
    class AChangeGoesBackToThatManager {

        @Test
        @DisplayName("a bonus added to Priya after manager2 approved: manager2's approval is back to Pending, manager@'s stands")
        void onlyPriyasManager() {
            ApprovalWorld w = ApprovalWorld.liveLike(PayrollRunStatus.COMPUTED);
            // a third manager who has not answered yet keeps the run in review
            w.login("manager3", "manager3@oryfolks.com", com.ofps.model.Role.MANAGER);
            w.person("EMP-3", "Third", "third@oryfolks.com", "Sales", "manager3@oryfolks.com");
            w.svc.submitForApproval(w.runId, "hr", "HR");
            w.svc.approveByManager(w.runId, MANAGER2, "manager2", "MANAGER");
            w.svc.approveByManager(w.runId, MANAGER, "manager", "MANAGER");

            boolean reopened = w.svc.reopenIfSignedOff(w.runId, "EMP002", new PayrollApprovalService.FigureChange(
                    "EMP002", "Priya Sharma", new BigDecimal("57000"), new BigDecimal("59000"), "a Bonus of ₹2,000 was added"), "hr");

            assertThat(reopened).isTrue();
            assertThat(w.approval(MANAGER2).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.PENDING);
            assertThat(w.approval(MANAGER).getStatus()).isEqualTo(PayrollApproval.ApprovalStatus.APPROVED);
        }
    }

    @Nested
    @DisplayName("5. each Reporting Manager sees only what waits on them")
    class EachSeesTheirOwn {

        @Test
        @DisplayName("manager2's list holds his one approval of 5 people; the Admin's is empty")
        void waitingOnMe() {
            ApprovalWorld w = submitted();

            List<Map<String, Object>> m2 = w.svc.waitingOn(MANAGER2);
            assertThat(m2).singleElement().satisfies(m -> {
                assertThat(m.get("teamKey")).isEqualTo(MANAGER2);
                assertThat(m.get("people")).isEqualTo(5);
            });
            assertThat(w.svc.waitingOn(ADMIN)).as("an Admin approves nobody's pay").isEmpty();
            assertThat(w.svc.waitingOn("r.rahul@oryfolks.com")).as("Rahul handles no payroll: nothing waits on him").isEmpty();
            assertThat(w.svc.waitingOn("hr@oryfolks.com")).isEmpty();
        }

        @Test
        @DisplayName("who decides what: a manager only their own key, an Admin nothing")
        void decides() {
            assertThat(PayrollApprovalService.decides(MANAGER2, "Manager2@oryfolks.com")).isTrue();
            assertThat(PayrollApprovalService.decides(MANAGER, MANAGER2)).isFalse();
            assertThat(PayrollApprovalService.decides(MANAGER, ADMIN)).isFalse();
            assertThat(PayrollApprovalService.decides(PayrollApprovalService.NO_MANAGER, ADMIN)).isFalse();
            assertThat(PayrollApprovalService.decides(PayrollApprovalService.NO_MANAGER, MANAGER)).isFalse();
            assertThat(PayrollApprovalService.decides("Sales", MANAGER2)).as("a department row decides nothing").isFalse();
        }
    }

    @Nested
    @DisplayName("6. a run already in review with department approvals is restarted per Reporting Manager")
    class OldDepartmentRows {

        @Test
        @DisplayName("department rows are replaced, nobody's earlier department sign-off carries over, and it is written down")
        void restarted() {
            ApprovalWorld w = ApprovalWorld.liveLike(PayrollRunStatus.MANAGER_REVIEW);
            w.departmentRow("Engineering", PayrollApproval.ApprovalStatus.APPROVED);
            w.departmentRow("Sales", PayrollApproval.ApprovalStatus.PENDING);

            w.svc.getApprovalStatus(w.runId);

            assertThat(w.table).extracting(PayrollApproval::getDepartmentName)
                    .containsExactlyInAnyOrder(MANAGER, MANAGER2);
            assertThat(w.table).allMatch(a -> a.getStatus() == PayrollApproval.ApprovalStatus.PENDING);
            verify(w.audit).log(anyString(), eq("APPROVALS_RESTARTED"), eq("PAYROLL_APPROVAL"), anyString());
        }

        @Test
        @DisplayName("a reporting line breaks during review: the pay waits with no one until HR gives a manager, then moves to them")
        void aReportingLineChanged() {
            ApprovalWorld w = submitted();

            w.people.get("EMP003").setReportingManager("r.rahul@oryfolks.com");
            w.svc.getApprovalStatus(w.runId);
            assertThat(rowOf(w, NO_MANAGER).getEmployeeIds()).containsExactly("EMP003");
            assertThat(rowOf(w, NO_MANAGER).getApproverName()).isEqualTo("People with no manager as their Reporting Manager");
            assertThatThrownBy(() -> w.svc.approveByManager(w.runId, NO_MANAGER, "admin", "ADMIN"))
                    .isInstanceOf(AccessDeniedException.class).hasMessageContaining("Edit Employee");

            w.people.get("EMP003").setReportingManager(MANAGER);
            w.svc.getApprovalStatus(w.runId);
            assertThat(w.approval(NO_MANAGER)).isNull();
            assertThat(rowOf(w, MANAGER).getEmployeeIds()).contains("EMP003");
        }
    }
}
