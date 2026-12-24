package com.ofps.service;

import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A change to the company's compensation pay structure is never silent: HR and the other Admins are told, with who, what and why. Not
 * the person who made it, and not through a channel that a company switch can turn off. (Admin's change takes effect at once, with no
 * HR confirmation, so this notice is the safeguard: HR sees every change the moment it is made.)
 */
class CompensationNotifierStructureTest {

    private CompensationNotifier notifier;
    private NotificationService notifications;
    private UserRepository users;
    private PlatformTransactionManager transactionManager;

    private static final String SUMMARY = "Spot award: ₹1,000 to ₹10,000, 4 a year -> ₹1,000 to ₹12,000, 6 a year";
    private static final CompensationStructureChange CHANGE = new CompensationStructureChange("admin", SUMMARY, "Board decision, 3 Nov");

    @BeforeEach
    void setUp() {
        notifications = mock(NotificationService.class);
        users = mock(UserRepository.class);
        when(notifications.hrAlertRecipient()).thenReturn("hr@oryfolks.com");
        when(notifications.adminAlertRecipient()).thenReturn("owner@oryfolks.com");
        teamFollowsAlertAddresses();
        notifier = new CompensationNotifier();
        ReflectionTestUtils.setField(notifier, "notifications", notifications);
        ReflectionTestUtils.setField(notifier, "users", users);
        transactionManager = mock(PlatformTransactionManager.class);
        ReflectionTestUtils.setField(notifier, "transactionManager", transactionManager);
    }

    /** The team is the Settings address (no other HR or Admin login here), as NotificationService.roleEmails builds it. */
    private void teamFollowsAlertAddresses() {
        org.mockito.Mockito.lenient().when(notifications.hrTeamEmails()).thenAnswer(i -> team(notifications.hrAlertRecipient()));
        org.mockito.Mockito.lenient().when(notifications.adminEmails()).thenAnswer(i -> team(notifications.adminAlertRecipient()));
    }

    private static java.util.Set<String> team(String address) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (address != null && !address.isBlank()) out.add(address.trim().toLowerCase());
        return out;
    }

    private void actorHasEmail(String username, String email) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        when(users.findByUsername(username)).thenReturn(Optional.of(u));
    }

    @Test
    @DisplayName("HR and the Admin alert address are both told, as a warning, with who, what and why, in the catch-all category no switch can silence")
    void hrAndAdminAreTold() {
        notifier.structureChanged(CHANGE);

        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications, times(2)).notifyByEmail(to.capture(), eq(Category.GENERAL), title.capture(), message.capture(),
                eq("warning"), isNull());
        assertThat(to.getAllValues()).containsExactlyInAnyOrder("hr@oryfolks.com", "owner@oryfolks.com");
        assertThat(title.getAllValues()).allSatisfy(t -> assertThat(t)
                .isEqualTo("Compensation request pay structure changed — Spot award: ₹1,000 to ₹10,000, 4 a year → ₹1,000 to ₹12,000, 6 a year"));
        assertThat(message.getAllValues()).allSatisfy(m -> assertThat(m)
                .isEqualTo("admin changed the pay structure that managers' requests are checked against. Reason: Board decision, 3 Nov"));
    }

    @Test
    @DisplayName("the title starts the way HR's bell looks for, so a click opens the compensation queue where the structure is shown")
    void theTitleOpensTheQueue() {
        notifier.structureChanged(CHANGE);

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        verify(notifications, times(2)).notifyByEmail(anyString(), any(), title.capture(), anyString(), anyString(), any());
        assertThat(title.getAllValues()).allSatisfy(t -> assertThat(t).startsWith("Compensation request"));
    }

    @Test
    @DisplayName("the person who made the change is not told of their own change, whichever address is theirs")
    void notTheActor() {
        actorHasEmail("admin", "OWNER@oryfolks.com");          // the case differs from the configured address

        notifier.structureChanged(CHANGE);

        verify(notifications).notifyByEmail(eq("hr@oryfolks.com"), any(), anyString(), anyString(), anyString(), any());
        verify(notifications, never()).notifyByEmail(eq("owner@oryfolks.com"), any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("when HR and Admin share one address it is told once, and when the actor is HR's address only Admin is told")
    void noDuplicatesAndNotTheActor() {
        when(notifications.adminAlertRecipient()).thenReturn(" HR@oryfolks.com ");

        notifier.structureChanged(CHANGE);
        verify(notifications, times(1)).notifyByEmail(eq("hr@oryfolks.com"), any(), anyString(), anyString(), anyString(), any());

        org.mockito.Mockito.reset(notifications);
        teamFollowsAlertAddresses();
        when(notifications.hrAlertRecipient()).thenReturn("hr@oryfolks.com");
        when(notifications.adminAlertRecipient()).thenReturn("owner@oryfolks.com");
        actorHasEmail("admin", "hr@oryfolks.com");
        notifier.structureChanged(CHANGE);
        verify(notifications).notifyByEmail(eq("owner@oryfolks.com"), any(), anyString(), anyString(), anyString(), any());
        verify(notifications, never()).notifyByEmail(eq("hr@oryfolks.com"), any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("an unknown actor, or one with no email, tells everyone; a blank actor reads as 'An admin'; a blank address is skipped")
    void unknownActorAndBlankAddress() {
        when(users.findByUsername("admin")).thenReturn(Optional.empty());
        notifier.structureChanged(new CompensationStructureChange("  ", SUMMARY, "Why"));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications, times(2)).notifyByEmail(anyString(), any(), anyString(), message.capture(), anyString(), any());
        assertThat(message.getAllValues()).allSatisfy(m -> assertThat(m).startsWith("An admin changed the pay structure"));

        org.mockito.Mockito.reset(notifications);
        teamFollowsAlertAddresses();
        when(notifications.hrAlertRecipient()).thenReturn("hr@oryfolks.com");
        when(notifications.adminAlertRecipient()).thenReturn("   ");
        notifier.structureChanged(CHANGE);
        verify(notifications, times(1)).notifyByEmail(anyString(), any(), anyString(), anyString(), anyString(), any());
        verify(notifications).notifyByEmail(eq("hr@oryfolks.com"), any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("a long reason is cut to fit a 255-character column, and a three-type change still leaves room for a sentence of reason")
    void longReasonIsCut() {
        notifier.structureChanged(new CompensationStructureChange("admin", SUMMARY, "x".repeat(500)));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications, times(2)).notifyByEmail(anyString(), any(), anyString(), message.capture(), anyString(), any());
        assertThat(message.getAllValues()).allSatisfy(m -> assertThat(m).hasSizeLessThanOrEqualTo(255).endsWith("…"));

        org.mockito.Mockito.reset(notifications);
        teamFollowsAlertAddresses();
        when(notifications.hrAlertRecipient()).thenReturn("hr@oryfolks.com");
        when(notifications.adminAlertRecipient()).thenReturn("owner@oryfolks.com");
        String sentence = "Board decision, 3 Nov: spot awards go up to 12,000 and four a year, agreed with the finance head";
        notifier.structureChanged(new CompensationStructureChange("admin",
                "Spot award: ₹1,000 to ₹10,000, 4 a year -> ₹1,000 to ₹12,000, 4 a year; Referral bonus: ₹5,000 to ₹50,000, 6 a year -> ₹5,000 to ₹40,000, 6 a year", sentence));
        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> whole = ArgumentCaptor.forClass(String.class);
        verify(notifications, times(2)).notifyByEmail(anyString(), any(), title.capture(), whole.capture(), anyString(), any());
        assertThat(whole.getAllValues()).as("the reason is whole: the summary is in the title, not repeated here")
                .allSatisfy(m -> assertThat(m).endsWith("Reason: " + sentence));
        assertThat(title.getAllValues()).allSatisfy(t -> assertThat(t).contains("→ ₹1,000 to ₹12,000").contains("Referral bonus"));
    }

    @Test
    @DisplayName("a notification that fails never fails the change: it is already saved")
    void aFailureIsSwallowed() {
        doThrow(new RuntimeException("db gone")).when(notifications)
                .notifyByEmail(anyString(), any(), anyString(), anyString(), anyString(), any());

        notifier.structureChanged(CHANGE);          // would fail the test by propagating
        notifier.on(CHANGE);
    }

    @Test
    @DisplayName("the listener works in a transaction of its own, because the one that made the change has already committed, and never throws")
    void theListenerOpensItsOwnTransaction() {
        ArgumentCaptor<TransactionDefinition> def = ArgumentCaptor.forClass(TransactionDefinition.class);

        notifier.on(CHANGE);

        verify(transactionManager).getTransaction(def.capture());
        assertThat(def.getValue().getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        verify(notifications, times(2)).notifyByEmail(anyString(), any(), anyString(), anyString(), anyString(), any());

        when(transactionManager.getTransaction(any())).thenThrow(new RuntimeException("no connection"));
        notifier.on(CHANGE);          // would fail the test by propagating
    }
}
