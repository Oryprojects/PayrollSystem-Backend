package com.ofps.service;

import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.ofps.model.User;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.UserRepository;

/**
 * HR's attendance-review decisions, read back as a trail.
 *
 * <p>These used to be reconstructed from FSM transitions out of ATTENDANCE_REVIEW in
 * {@code payroll_audit_log}, where {@code performed_by} holds the actor's ROLE rather
 * than their name and the reason was only recoverable by reading a free-text note. They
 * now come from {@code approval_history}, so the tests below pin the two things that
 * reading a role off an audit row could never give: the NAMED approver, and the reason
 * as a field rather than a substring.
 */
class AttendanceReviewHistoryTest {

    private static final UUID RUN = UUID.randomUUID();

    private AttendanceReviewService svc;
    private PayrollRunRepository runRepo;
    private PayrollAttendanceRecordRepository attendanceRepo;
    private ApprovalLedgerFixture ledger;
    private PayrollRunService runService;
    private PayrollRun run;

    @BeforeEach
    void setUp() {
        runRepo        = mock(PayrollRunRepository.class);
        attendanceRepo = mock(PayrollAttendanceRecordRepository.class);
        ledger         = new ApprovalLedgerFixture();

        runService = mock(PayrollRunService.class);
        run = new PayrollRun();
        run.setId(RUN);
        run.setPeriodLabel("JUL 2026");
        run.setStatus(PayrollRunStatus.ATTENDANCE_REVIEW);
        when(runService.getActiveRun(RUN)).thenReturn(run);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(run);
        when(runService.transitionStatus(any(), any(), any(), any(), any())).thenReturn(run);

        // One clean record so approveAndLock's validation sweep passes.
        PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
        rec.setEmployeeId("EMP-1");
        rec.setPresentDays(20.0);
        rec.setLopDays(0.0);
        rec.setTotalWorkingDays(22);
        when(attendanceRepo.findByRunId(RUN)).thenReturn(List.of(rec));

        PayrollRun labelled = new PayrollRun();
        labelled.setPeriodLabel("JUL 2026");
        when(runRepo.findById(RUN)).thenReturn(Optional.of(labelled));

        svc = new AttendanceReviewService();
        ReflectionTestUtils.setField(svc, "payrollRunService", runService);
        ReflectionTestUtils.setField(svc, "attendanceRepo", attendanceRepo);
        ReflectionTestUtils.setField(svc, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(svc, "approvalHistoryService", ledger.service());
    }

    @Test
    @DisplayName("approve & lock is recorded as an Approved decision against the NAMED approver")
    void approveShowsAsApprovedWithNamedActor() {
        svc.approveAndLock(RUN, "hr.priya", "HR");

        Map<String, Object> row = svc.getReviewDecisionHistory(null, 100).get(0);

        assertThat(row.get("decision")).isEqualTo("Approved");
        assertThat(row.get("period")).isEqualTo("JUL 2026");
        assertThat(row.get("decidedBy"))
                .as("the person, not the role — the FSM row only ever held \"HR\"")
                .isEqualTo("hr.priya");
    }

    @Test
    @DisplayName("an optional note on approve & lock is kept")
    void approveKeepsOptionalRemarks() {
        svc.approveAndLock(RUN, "hr.priya", "HR", "Reconciled against the HRMS export");

        assertThat(svc.getReviewDecisionHistory(null, 100).get(0).get("reason"))
                .isEqualTo("Reconciled against the HRMS export");
    }

    @Test
    @DisplayName("reject is recorded as Rejected with the reason as a field, not buried in a note")
    void rejectShowsAsRejectedWithReason() {
        svc.rejectReview(RUN, "LOP looks wrong for Sales", "hr.priya", "HR");

        Map<String, Object> row = svc.getReviewDecisionHistory(null, 100).get(0);

        assertThat(row.get("decision")).isEqualTo("Rejected");
        assertThat(row.get("reason")).isEqualTo("LOP looks wrong for Sales");
        assertThat(row.get("decidedBy")).isEqualTo("hr.priya");
    }

    @Test
    @DisplayName("a blank rejection reason is refused, and records nothing")
    void blankRejectionIsRefused() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                svc.rejectReview(RUN, "   ", "hr.priya", "HR"))
            .hasMessageContaining("non-blank reason");

        assertThat(ledger.rows()).isEmpty();
    }

    @Test
    @DisplayName("decisions come back newest first")
    void newestFirst() {
        svc.rejectReview(RUN, "first pass was wrong", "hr.priya", "HR");
        svc.approveAndLock(RUN, "hr.priya", "HR");

        assertThat(svc.getReviewDecisionHistory(null, 100))
                .extracting(m -> m.get("decision"))
                .containsExactly("Approved", "Rejected");
    }

    @Test
    @DisplayName("?mine narrows to the caller's own decisions")
    void filtersByActor() {
        svc.rejectReview(RUN, "not right", "hr.priya", "HR");
        svc.approveAndLock(RUN, "hr.other", "HR");

        assertThat(svc.getReviewDecisionHistory("hr.priya", 100))
                .singleElement()
                .satisfies(m -> assertThat(m.get("decision")).isEqualTo("Rejected"));
    }

    @Test
    @DisplayName("a decision whose run was since deleted still shows, labelled 'deleted run'")
    void survivesDeletedRun() {
        when(runRepo.findById(RUN)).thenReturn(Optional.empty());

        svc.approveAndLock(RUN, "hr.priya", "HR");

        assertThat(svc.getReviewDecisionHistory(null, 100).get(0).get("period"))
                .isEqualTo("deleted run");
    }

    @Test
    @DisplayName("limit caps the returned rows")
    void limitCapsRows() {
        svc.rejectReview(RUN, "a", "hr.priya", "HR");
        svc.rejectReview(RUN, "b", "hr.priya", "HR");
        svc.approveAndLock(RUN, "hr.priya", "HR");

        assertThat(svc.getReviewDecisionHistory(null, 2)).hasSize(2);
        assertThat(svc.getReviewDecisionHistory(null, 0)).hasSize(3);   // 0 → default cap
    }

    // ── Found 2026-12-07: HR's reject (reason "iehsub") was already on record, yet the page showed ATTENDANCE_REVIEW with the
    //    dialog open and the raw "Cannot reject review from status: DRAFT". A decision for a run that has since been decided
    //    must be refused in plain words and record nothing; and two decisions arriving together must be taken one at a time.

    @Test
    @DisplayName("rejecting a review that was already sent back is refused in plain words, names the period and the status, and records nothing")
    void rejectingAnAlreadyDecidedReviewIsRefusedAndRecordsNothing() {
        run.setStatus(PayrollRunStatus.DRAFT);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> svc.rejectReview(RUN, "iehsub", "hr", "HR"))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).as("a conflict, so the page can tell it from a bad request").isEqualTo(409);
                    assertThat(e.getReason()).contains("JUL 2026", "DRAFT", "no longer waiting for attendance review", "sent back", "Refresh");
                    assertThat(e.getReason()).as("not the old developer wording").doesNotContain("Cannot reject review from status");
                });

        assertThat(ledger.rows()).as("a refused decision leaves no row in the approval history").isEmpty();
        verify(runService, org.mockito.Mockito.never()).transitionStatus(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("approving a review that was already locked or sent back is refused the same way, and records nothing")
    void approvingAnAlreadyDecidedReviewIsRefusedAndRecordsNothing() {
        for (PayrollRunStatus now : List.of(PayrollRunStatus.ATTENDANCE_LOCKED, PayrollRunStatus.DRAFT)) {
            run.setStatus(now);

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> svc.approveAndLock(RUN, "hr", "HR"))
                    .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class, e -> {
                        assertThat(e.getStatusCode().value()).isEqualTo(409);
                        assertThat(e.getReason()).contains("JUL 2026", now.name(), "approved and locked");
                    });
        }
        assertThat(ledger.rows()).isEmpty();
    }

    @Test
    @DisplayName("the decisions read the run under a row lock, so two arriving together cannot both pass the status check")
    void decisionsTakeTheRowLock() {
        svc.rejectReview(RUN, "not right", "hr", "HR");
        svc.approveAndLock(RUN, "hr", "HR");

        verify(runService, org.mockito.Mockito.times(2)).getActiveRunForUpdate(RUN);
        verify(runService, org.mockito.Mockito.never()).getActiveRun(RUN);
    }

    @Test
    @DisplayName("submitForReview transitions run to ATTENDANCE_REVIEW and notifies HR")
    void submitForReview_notifiesHr() {
        NotificationService notificationService = mock(NotificationService.class);
        UserRepository userRepository = mock(UserRepository.class);
        CompanySettingsRepository companySettingsRepository = mock(CompanySettingsRepository.class);
        EmailService emailService = mock(EmailService.class);

        PayrollRunService runService = mock(PayrollRunService.class);
        PayrollRun draftRun = new PayrollRun();
        draftRun.setId(RUN);
        draftRun.setStatus(PayrollRunStatus.DRAFT);
        draftRun.setPeriodLabel("JUL 2026");
        when(runService.getActiveRun(RUN)).thenReturn(draftRun);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(draftRun);

        PayrollRun reviewRun = new PayrollRun();
        reviewRun.setId(RUN);
        reviewRun.setStatus(PayrollRunStatus.ATTENDANCE_REVIEW);
        reviewRun.setPeriodLabel("JUL 2026");
        when(runService.transitionStatus(eq(RUN), eq(PayrollRunStatus.ATTENDANCE_REVIEW), any(), eq("ADMIN"), anyString()))
                .thenReturn(reviewRun);

        User hrUser = new User();
        hrUser.setEmail("hr@oryfolks.com");
        hrUser.setRole(com.ofps.model.Role.HR);
        when(userRepository.findByRole(com.ofps.model.Role.HR)).thenReturn(List.of(hrUser));
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());

        ReflectionTestUtils.setField(svc, "payrollRunService", runService);
        ReflectionTestUtils.setField(svc, "notificationService", notificationService);
        ReflectionTestUtils.setField(svc, "userRepository", userRepository);
        ReflectionTestUtils.setField(svc, "companySettingsRepository", companySettingsRepository);
        ReflectionTestUtils.setField(svc, "emailService", emailService);

        PayrollRun result = svc.submitForReview(RUN, "admin", "ADMIN");

        assertThat(result.getStatus()).isEqualTo(PayrollRunStatus.ATTENDANCE_REVIEW);
        verify(notificationService).notifyByEmail(
                eq("hr@oryfolks.com"),
                eq(com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS),
                eq("Attendance Review Required"),
                anyString(),
                eq("warning"),
                eq(RUN.toString()));
    }
}
