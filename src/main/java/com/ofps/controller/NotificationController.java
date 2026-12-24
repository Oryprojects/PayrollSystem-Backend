package com.ofps.controller;

import com.ofps.model.Notification;
import com.ofps.repository.NotificationRepository;
import com.ofps.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/notifications")
@PreAuthorize("isAuthenticated()")
public class NotificationController {

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private UserRepository userRepository;

    @GetMapping
    public List<Notification> getNotifications(Principal principal) {
        if (principal == null)
            return List.of();

        String username = principal.getName();
        com.ofps.model.User user = userRepository.findByUsernameIgnoreCase(username)
                .or(() -> userRepository.findByEmailIgnoreCase(username))
                .orElse(null);

        if (user == null || user.getEmail() == null) {
            return List.of();
        }

        return notificationRepository.findByRecipientIdIgnoreCaseOrderByCreatedAtDesc(user.getEmail());
    }

    // Ownership check added: previously this looked the notification up by ID
    // alone with no principal check at all, so any authenticated user (any
    // role) could mark any OTHER user's notification as read just by knowing
    // or guessing its numeric id — a real, if low-severity, IDOR (CLAUDE.md
    // §15: never trust a caller-supplied identifier for ownership). Mirrors
    // the email-based lookup already used in getNotifications() above.
    // Bug fix: the previous void return meant Spring always sent 200 OK even
    // when the ownership check failed and no update was made — now returns
    // 404 Not Found for a missing or cross-owner notification ID.
    @PutMapping("/{id}/read")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<Void> markAsRead(@PathVariable Long id, Principal principal) {
        if (principal == null) return ResponseEntity.notFound().build();
        com.ofps.model.User user = userRepository.findByUsernameIgnoreCase(principal.getName())
                .or(() -> userRepository.findByEmailIgnoreCase(principal.getName()))
                .orElse(null);
        if (user == null || user.getEmail() == null) return ResponseEntity.notFound().build();

        Notification n = notificationRepository.findById(id).orElse(null);
        if (n == null || n.getRecipientId() == null
                || !n.getRecipientId().equalsIgnoreCase(user.getEmail())) {
            // Notification does not exist OR belongs to a different user — return
            // 404 so the caller gets no information about other users' notifications.
            return ResponseEntity.notFound().build();
        }
        n.setRead(true);
        notificationRepository.save(n);
        return ResponseEntity.ok().build();
    }

    /** The e-mail notifications are addressed to for the signed-in caller, or null when there is none to act for. */
    private String recipientEmail(Principal principal) {
        if (principal == null) return null;
        com.ofps.model.User user = userRepository.findByUsernameIgnoreCase(principal.getName())
                .or(() -> userRepository.findByEmailIgnoreCase(principal.getName()))
                .orElse(null);
        return user == null ? null : user.getEmail();
    }

    // Bug-007: "Clear all" used to only empty local state, so the next 30s poll
    // brought every notification back. It now deletes the caller's own rows.
    @DeleteMapping
    @org.springframework.transaction.annotation.Transactional
    public void clearAll(Principal principal) {
        String email = recipientEmail(principal);
        if (email == null) return;
        notificationRepository.deleteAll(notificationRepository.findByRecipientIdIgnoreCaseOrderByCreatedAtDesc(email));
    }

    // Bug-007: "Clear" on a single notification. Same ownership rule as markAsRead: only a row addressed to the caller
    // is deleted, so knowing or guessing another user's notification id does nothing.
    @DeleteMapping("/{id}")
    @org.springframework.transaction.annotation.Transactional
    public void clearOne(@PathVariable Long id, Principal principal) {
        String email = recipientEmail(principal);
        if (email == null) return;
        notificationRepository.findById(id).ifPresent(n -> {
            if (n.getRecipientId() == null || !n.getRecipientId().equalsIgnoreCase(email)) return;
            notificationRepository.delete(n);
        });
    }
}
