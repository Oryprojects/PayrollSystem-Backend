package com.ofps.service;

import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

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
 * The Reporting Manager who approved their reports' pay hears that the approval was reopened because a figure in it changed, and
 * nobody else does.
 */
class PayrollSignOffNotifierTest {

    private static final UUID RUN_ID = UUID.randomUUID();
    private static final String WHAT = "After the sign-off, Priya's net pay went from ₹57,000 to ₹59,000: a bonus of ₹2,000 was added.";

    private PayrollSignOffNotifier notifier;
    private NotificationService notifications;
    private UserRepository users;

    @BeforeEach
    void setUp() {
        notifications = mock(NotificationService.class);
        users = mock(UserRepository.class);
        notifier = new PayrollSignOffNotifier();
        ReflectionTestUtils.setField(notifier, "notifications", notifications);
        ReflectionTestUtils.setField(notifier, "users", users);
        ReflectionTestUtils.setField(notifier, "transactionManager", mock(org.springframework.transaction.PlatformTransactionManager.class));
    }

    private void signerHasEmail(String email) {
        User u = new User();
        u.setUsername("manager.raj");
        u.setEmail(email);
        when(users.findByUsername("manager.raj")).thenReturn(Optional.of(u));
    }

    private DepartmentReopenedEvent event() {
        return new DepartmentReopenedEvent(RUN_ID, "OCT 2026", "Reports of Raj", "manager.raj", WHAT);
    }

    @Test
    @DisplayName("the signer gets a warning that names the period and whose pay it is, says what moved, and asks them to approve again")
    void signerIsTold() {
        signerHasEmail("raj@oryfolks.com");

        notifier.on(event());

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(eq("raj@oryfolks.com"), eq(Category.PAYROLL_PROCESSED), title.capture(), message.capture(),
                eq("warning"), eq(RUN_ID.toString()));
        assertThat(title.getValue()).isEqualTo("Payroll approval reopened — OCT 2026");
        assertThat(message.getValue()).isEqualTo(WHAT + " Your approval (Reports of Raj) is back to Pending: please check it and approve again.");
    }

    @Test
    @DisplayName("the title says 'approval', which is what the manager's bell reads to open Payroll Approvals")
    void theBellOpensPayrollApprovals() {
        signerHasEmail("raj@oryfolks.com");

        notifier.on(event());

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(anyString(), any(), title.capture(), anyString(), anyString(), anyString());
        assertThat(title.getValue().toLowerCase()).contains("approval");
    }

    @Test
    @DisplayName("a long sentence is cut to fit the 255-character columns")
    void longTextIsCut() {
        signerHasEmail("raj@oryfolks.com");

        notifier.on(new DepartmentReopenedEvent(RUN_ID, "OCT 2026", "Reports of Raj", "manager.raj", "x".repeat(400)));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyByEmail(anyString(), any(), anyString(), message.capture(), anyString(), anyString());
        assertThat(message.getValue()).hasSizeLessThanOrEqualTo(255).endsWith("…");
    }

    @Test
    @DisplayName("a signer with no email, or no account any more, is simply not told")
    void noEmailNoNotice() {
        signerHasEmail(" ");
        notifier.on(event());

        when(users.findByUsername("manager.raj")).thenReturn(Optional.empty());
        notifier.on(event());

        verify(notifications, never()).notifyByEmail(anyString(), any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a notice that cannot be saved never surfaces as an error to the caller whose change HAS been committed")
    void aFailureIsSwallowed() {
        signerHasEmail("raj@oryfolks.com");
        doThrow(new IllegalStateException("db down")).when(notifications)
                .notifyByEmail(anyString(), any(), anyString(), anyString(), anyString(), anyString());

        notifier.on(event());   // no exception
    }
}
