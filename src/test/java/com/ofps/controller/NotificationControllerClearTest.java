package com.ofps.controller;

import com.ofps.model.Notification;
import com.ofps.model.User;
import com.ofps.repository.NotificationRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Bug-007: notifications stayed visible after "Clear" / "Clear all". Clearing has to remove the rows on the server
 * (a local-only clear came back with the next poll), and only ever the caller's own rows.
 */
class NotificationControllerClearTest {

    private NotificationController ctrl;
    private NotificationRepository notifications;
    private UserRepository users;

    @BeforeEach
    void setUp() {
        notifications = mock(NotificationRepository.class);
        users = mock(UserRepository.class);
        ctrl = new NotificationController();
        ReflectionTestUtils.setField(ctrl, "notificationRepository", notifications);
        ReflectionTestUtils.setField(ctrl, "userRepository", users);

        User hr = new User();
        hr.setUsername("hr");
        hr.setEmail("hr@oryfolks.com");
        when(users.findByUsernameIgnoreCase("hr")).thenReturn(Optional.of(hr));
        when(users.findByUsernameIgnoreCase("ghost")).thenReturn(Optional.empty());
        when(users.findByEmailIgnoreCase("ghost")).thenReturn(Optional.empty());
    }

    private Notification note(long id, String recipient) {
        Notification n = new Notification();
        n.setId(id);
        n.setRecipientId(recipient);
        return n;
    }

    private static Principal as(String name) {
        return () -> name;
    }

    @SuppressWarnings("unchecked")
    @Test
    void clearAllDeletesTheCallersOwnNotifications() {
        List<Notification> mine = List.of(note(1, "hr@oryfolks.com"), note(2, "HR@oryfolks.com"));
        when(notifications.findByRecipientIdIgnoreCaseOrderByCreatedAtDesc("hr@oryfolks.com")).thenReturn(mine);

        ctrl.clearAll(as("hr"));

        verify(notifications).deleteAll((Iterable<Notification>) mine);
    }

    @Test
    void clearAllWithNoSignedInUserDeletesNothing() {
        ctrl.clearAll(null);
        ctrl.clearAll(as("ghost"));

        verify(notifications, never()).deleteAll(anyIterable());
        verify(notifications, never()).deleteAll();
    }

    @Test
    void clearOneDeletesTheCallersNotification() {
        Notification mine = note(7, "hr@oryfolks.com");
        when(notifications.findById(7L)).thenReturn(Optional.of(mine));

        ctrl.clearOne(7L, as("hr"));

        verify(notifications).delete(mine);
    }

    @Test
    void clearOneRefusesSomeoneElsesNotification() {
        Notification theirs = note(8, "manager@oryfolks.com");
        when(notifications.findById(8L)).thenReturn(Optional.of(theirs));

        ctrl.clearOne(8L, as("hr"));

        verify(notifications, never()).delete(any(Notification.class));
    }

    @Test
    void clearOneIgnoresANotificationWithNoRecipientAndAnUnknownId() {
        when(notifications.findById(9L)).thenReturn(Optional.of(note(9, null)));
        when(notifications.findById(10L)).thenReturn(Optional.empty());

        ctrl.clearOne(9L, as("hr"));
        ctrl.clearOne(10L, as("hr"));

        verify(notifications, never()).delete(any(Notification.class));
    }

    @Test
    void clearOneWithNoSignedInUserDeletesNothing() {
        ctrl.clearOne(7L, null);
        ctrl.clearOne(7L, as("ghost"));

        verify(notifications, never()).delete(any(Notification.class));
    }
}
