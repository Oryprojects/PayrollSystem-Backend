package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HR hears about a request that needs a decision, the person who made it hears how it went, and nobody else hears anything.
 */
class CompensationNotifierTest {

    private CompensationNotifier notifier;
    private NotificationService notifications;
    private UserRepository users;
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        notifications = mock(NotificationService.class);
        users = mock(UserRepository.class);
        when(notifications.hrAlertRecipient()).thenReturn("hr@oryfolks.com");
        // the HR team is the Settings address plus every HR login; here the one address, told through the real fan-out
        org.mockito.Mockito.lenient().when(notifications.hrTeamEmails())
                .thenReturn(new java.util.LinkedHashSet<>(java.util.List.of("hr@oryfolks.com")));
        org.mockito.Mockito.lenient().doCallRealMethod().when(notifications)
                .notifyHrTeam(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        notifier = new CompensationNotifier();
        ReflectionTestUtils.setField(notifier, "notifications", notifications);
        ReflectionTestUtils.setField(notifier, "users", users);
        transactionManager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        ReflectionTestUtils.setField(notifier, "transactionManager", transactionManager);
    }

    private CompensationRequest raise() {
        CompensationRequest r = new CompensationRequest();
        r.setId(41L);
        r.setKind(Kind.INCREMENT);
        r.setEmployeeId("EMP-P");
        r.setEmployeeName("Priya");
        r.setOldAnnualCtc(new BigDecimal("720000"));
        r.setNewAnnualCtc(new BigDecimal("900000"));
        r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        r.setReason("Annual review");
        r.setCreatedBy("manager1");
        return r;
    }

    private CompensationRequest bonus() {
        CompensationRequest r = new CompensationRequest();
        r.setId(52L);
        r.setKind(Kind.PERFORMANCE_ALLOWANCE);
        r.setEmployeeId("EMP-P");
        r.setEmployeeName("Priya");
        r.setAmount(new BigDecimal("40000"));
        r.setEffectiveFrom(LocalDate.of(2026, 9, 21));
        r.setReason("Top performer");
        r.setCreatedBy("manager1");
        return r;
    }

    private void managerHasEmail(String email) {
        User u = new User();
        u.setUsername("manager1");
        u.setEmail(email);
        when(users.findByUsername("manager1")).thenReturn(Optional.of(u));
    }

    @Test
    @DisplayName("a raise that needs a decision is announced to the HR address, with who asked, the figures and the reason")
    void raiseNeedsDecision() {
        notifier.needsDecision(raise());

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(eq("hr@oryfolks.com"), eq(Category.APPROVAL_REQUESTS), title.capture(),
                message.capture(), eq("info"), eq("41"));
        assertThat(title.getValue()).isEqualTo("Compensation request needs approval — raise for Priya");
        assertThat(message.getValue()).contains("manager1 asked for a raise for Priya (EMP-P)")
                .contains("₹7,20,000 to ₹9,00,000 a year").contains("NOV 2026 pay").contains("Reason: Annual review");
    }

    @Test
    @DisplayName("a payment over the limit is announced the same way, named for what it is")
    void paymentNeedsDecision() {
        notifier.needsDecision(bonus());

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(eq("hr@oryfolks.com"), eq(Category.APPROVAL_REQUESTS), title.capture(),
                message.capture(), eq("info"), eq("52"));
        assertThat(title.getValue()).isEqualTo("Compensation request needs approval — performance allowance for Priya");
        assertThat(message.getValue()).contains("a performance allowance of ₹40,000 for Priya (EMP-P) in OCT 2026 pay");
    }

    @Test
    @DisplayName("every title starts the way the bell dropdown looks for, so a click opens the right screen")
    void titlesCarryTheNavigationMarker() {
        managerHasEmail("manager1@oryfolks.com");
        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);

        notifier.needsDecision(raise());
        notifier.decided(raise(), true);
        notifier.decided(raise(), false);

        verify(notifications, org.mockito.Mockito.times(3)).notifyByEmail(anyString(), any(), title.capture(), anyString(), anyString(), anyString());
        assertThat(title.getAllValues()).allSatisfy(t -> assertThat(t).startsWith("Compensation request"));
    }

    @Test
    @DisplayName("an approval goes to the person who asked, as good news, with HR's note")
    void approved() {
        managerHasEmail("manager1@oryfolks.com");
        CompensationRequest r = raise();
        r.setReviewNote("Matches the appraisal");

        notifier.decided(r, true);

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(eq("manager1@oryfolks.com"), eq(Category.APPROVAL_REQUESTS), title.capture(),
                message.capture(), eq("success"), eq("41"));
        assertThat(title.getValue()).isEqualTo("Compensation request approved — raise for Priya");
        assertThat(message.getValue()).startsWith("Approved: a raise for Priya").contains("Note: Matches the appraisal");
    }

    @Test
    @DisplayName("a rejection goes to the person who asked, as a warning, with the reason")
    void rejected() {
        managerHasEmail("manager1@oryfolks.com");
        CompensationRequest r = bonus();
        r.setReviewNote("Outside the bonus policy");

        notifier.decided(r, false);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(eq("manager1@oryfolks.com"), eq(Category.APPROVAL_REQUESTS),
                eq("Compensation request rejected — performance allowance for Priya"), message.capture(), eq("warning"), eq("52"));
        assertThat(message.getValue()).startsWith("Rejected: ").contains("Reason: Outside the bonus policy");
    }

    @Test
    @DisplayName("an approval with no note says no more than it knows")
    void approvedWithoutANote() {
        managerHasEmail("manager1@oryfolks.com");

        notifier.decided(raise(), true);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(anyString(), any(), anyString(), message.capture(), anyString(), anyString());
        assertThat(message.getValue()).doesNotContain("Note:");
    }

    @Test
    @DisplayName("a proposer with no account or no email is skipped quietly")
    void noOneToTell() {
        when(users.findByUsername("manager1")).thenReturn(Optional.empty());
        notifier.decided(raise(), true);

        managerHasEmail("  ");
        notifier.decided(raise(), true);

        verify(notifications, never()).notifyByEmail(anyString(), any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a notification that fails never fails the request")
    void aFailureIsSwallowed() {
        managerHasEmail("manager1@oryfolks.com");
        doThrow(new RuntimeException("db gone")).when(notifications)
                .notifyByEmail(anyString(), any(), anyString(), anyString(), anyString(), anyString());

        notifier.needsDecision(raise());          // would fail the test by propagating
        notifier.decided(raise(), true);
        notifier.decided(raise(), false);
    }

    @Test
    @DisplayName("the listener routes each notice to the right message")
    void theListenerRoutesNotices() {
        managerHasEmail("manager1@oryfolks.com");
        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);

        notifier.on(new CompensationNotice(CompensationNotice.Type.NEEDS_DECISION, raise()));
        notifier.on(new CompensationNotice(CompensationNotice.Type.APPROVED, raise()));
        notifier.on(new CompensationNotice(CompensationNotice.Type.REJECTED, raise()));

        verify(notifications, org.mockito.Mockito.times(3)).notifyByEmail(anyString(), any(), title.capture(), anyString(), anyString(), anyString());
        assertThat(title.getAllValues()).containsExactly(
                "Compensation request needs approval — raise for Priya",
                "Compensation request approved — raise for Priya",
                "Compensation request rejected — raise for Priya");
    }

    @Test
    @DisplayName("the listener works in a transaction of its own, because the one that caused the notice has already committed")
    void theListenerOpensItsOwnTransaction() {
        ArgumentCaptor<org.springframework.transaction.TransactionDefinition> def =
                ArgumentCaptor.forClass(org.springframework.transaction.TransactionDefinition.class);

        notifier.on(new CompensationNotice(CompensationNotice.Type.NEEDS_DECISION, raise()));

        verify(transactionManager).getTransaction(def.capture());
        assertThat(def.getValue().getPropagationBehavior())
                .isEqualTo(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    @DisplayName("the listener never throws, even when the commit of its own transaction fails: the decision it is about is already saved")
    void theListenerNeverThrows() {
        when(transactionManager.getTransaction(any())).thenThrow(new RuntimeException("no connection"));
        notifier.on(new CompensationNotice(CompensationNotice.Type.APPROVED, raise()));      // would fail the test by propagating

        org.mockito.Mockito.reset(transactionManager);
        org.mockito.Mockito.doThrow(new org.springframework.transaction.UnexpectedRollbackException("rollback-only"))
                .when(transactionManager).commit(any());
        notifier.on(new CompensationNotice(CompensationNotice.Type.REJECTED, raise()));
    }

    @Test
    @DisplayName("a long reason is cut to fit a 255-character column; a short text is left alone")
    void longTextIsCut() {
        CompensationRequest r = raise();
        r.setReason("x".repeat(500));

        notifier.needsDecision(r);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(anyString(), any(), anyString(), message.capture(), anyString(), anyString());
        assertThat(message.getValue()).hasSizeLessThanOrEqualTo(255).endsWith("…");
        assertThat(CompensationNotifier.fit("short")).isEqualTo("short");
        assertThat(CompensationNotifier.fit("y".repeat(250))).hasSize(250);
        assertThat(CompensationNotifier.fit("y".repeat(251))).hasSizeLessThanOrEqualTo(250).endsWith("…");
    }

    @Test
    @DisplayName("a payment HR approved and the person who asked took back goes to HR, as a warning, saying who and that it will not be paid")
    void withdrawn() {
        notifier.withdrawn(bonus(), "manager1");

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(eq("hr@oryfolks.com"), eq(Category.APPROVAL_REQUESTS), title.capture(),
                message.capture(), eq("warning"), eq("52"));
        assertThat(title.getValue()).isEqualTo("Compensation request withdrawn after approval — performance allowance for Priya");
        assertThat(message.getValue()).startsWith("manager1 withdrew a performance allowance of ₹40,000 for Priya (EMP-P) in OCT 2026 pay.")
                .contains("HR had approved it, so it will not be paid.").endsWith("Asked for because: Top performer");
    }

    @Test
    @DisplayName("the notice the service publishes for a withdrawal reaches withdrawn() with the name of whoever withdrew it")
    void aWithdrawnNoticeIsRoutedToWithdrawn() {
        notifier.on(new CompensationNotice(CompensationNotice.Type.WITHDRAWN, bonus(), "manager2"));

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(eq("hr@oryfolks.com"), any(), title.capture(), message.capture(), anyString(), anyString());
        assertThat(title.getValue()).startsWith("Compensation request withdrawn after approval");      // "Compensation request" opens HR's queue
        assertThat(message.getValue()).startsWith("manager2 withdrew");
        verify(users, never()).findByUsername(anyString());                                            // not the proposer: HR is the one told
    }

    @Test
    @DisplayName("a failure to tell HR about a withdrawal never surfaces to the person withdrawing")
    void withdrawnSwallowsProblems() {
        doThrow(new IllegalStateException("db down")).when(notifications)
                .notifyByEmail(anyString(), any(), anyString(), anyString(), anyString(), anyString());

        notifier.withdrawn(bonus(), "manager1");                      // no exception
    }
}
