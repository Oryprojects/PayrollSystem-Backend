package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.SupportTicket;
import com.ofps.model.SupportTicketMessage;
import com.ofps.service.SupportTicketService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public abstract class BaseSupportTicketController {

    @Autowired protected SupportTicketService supportTicketService;
    @Autowired protected com.ofps.service.NotificationService notificationService;
    @Autowired(required = false) protected com.ofps.repository.EmployeeRepository employeeRepository;
    @Autowired(required = false) protected com.ofps.repository.UserRepository userRepository;

    public static class ReplyRequest {
        public String message;
        public String status;
    }

    public static class StatusRequest {
        public String status;
    }

    protected Map<String, Object> toSummary(SupportTicket t) {
        return toSummary(t, nameOf(t.getEmployeeId()), 0);
    }

    protected Map<String, Object> toSummary(SupportTicket t, String employeeName) {
        return toSummary(t, employeeName, 0);
    }

    /**
     * The staff row carries the employee's NAME beside the ID. An ID alone cannot be checked by eye: a tester (or an HR user)
     * comparing it with the person who raised the ticket has to go and look the person up (BUG-03).
     */
    protected Map<String, Object> toSummary(SupportTicket t, String employeeName, int unreadCount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("employeeId", t.getEmployeeId());
        m.put("employeeName", employeeName);
        m.put("subject", t.getSubject());
        m.put("category", t.getCategory());
        m.put("status", t.getStatus());
        m.put("priority", t.getPriority());
        m.put("assignedTo", t.getAssignedTo());
        m.put("unreadCount", unreadCount);
        m.put("createdAt", t.getCreatedAt());
        m.put("updatedAt", t.getUpdatedAt());
        return m;
    }

    protected String resolveCallerEmail(Principal principal) {
        if (principal == null || principal.getName() == null) return null;
        String name = principal.getName().trim();
        if (userRepository != null) {
            String fromUser = userRepository.findByUsernameIgnoreCase(name)
                    .or(() -> userRepository.findByEmailIgnoreCase(name))
                    .map(com.ofps.model.User::getEmail)
                    .orElse(null);
            if (fromUser != null && !fromUser.isBlank()) return fromUser;
        }
        return name.contains("@") ? name : null;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> queue(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String category,
            org.springframework.security.core.Authentication auth) {
        String role = getQueueRole(auth);
        List<SupportTicket> found = supportTicketService.listQueue(status, category, role);
        // One lookup for the whole page, not one per row.
        Map<String, String> names = namesOf(found.stream().map(SupportTicket::getEmployeeId).collect(java.util.stream.Collectors.toSet()));
        String callerEmail = resolveCallerEmail(auth);
        Map<String, Integer> unread = (notificationService != null && callerEmail != null)
                ? notificationService.unreadCountsByEntity(callerEmail, "ticket")
                : Map.of();
        List<Map<String, Object>> tickets = found.stream()
                .map(t -> toSummary(t, names.get(t.getEmployeeId()), unread.getOrDefault(String.valueOf(t.getId()), 0)))
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(tickets));
    }

    private String nameOf(String employeeId) {
        if (employeeId == null || employeeRepository == null) return null;
        return employeeRepository.findByEmployeeId(employeeId).map(com.ofps.model.Employee::getName).orElse(null);
    }

    private Map<String, String> namesOf(java.util.Set<String> employeeIds) {
        Map<String, String> names = new java.util.HashMap<>();
        if (employeeRepository == null || employeeIds.isEmpty()) return names;
        employeeRepository.findByEmployeeIdIn(employeeIds).forEach(e -> names.put(e.getEmployeeId(), e.getName()));
        return names;
    }

    protected abstract String getQueueRole(org.springframework.security.core.Authentication auth);

    public ResponseEntity<ApiResponse<?>> getThread(Long id) {
        return getThread(id, null);
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<?>> getThread(@PathVariable Long id, Principal principal) {
        try {
            SupportTicket ticket = supportTicketService.getAny(id);
            List<SupportTicketMessage> messages = supportTicketService.getThread(id);
            String callerEmail = resolveCallerEmail(principal);
            if (notificationService != null && callerEmail != null) {
                notificationService.markEntityNotificationsRead(callerEmail, "ticket", String.valueOf(id));
            }
            Map<String, Object> resp = toSummary(ticket);
            resp.put("messages", messages);
            return ResponseEntity.ok(ApiResponse.ok(resp));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        }
    }

    @PostMapping("/{id}/reply")
    public ResponseEntity<ApiResponse<?>> reply(@PathVariable Long id, @RequestBody ReplyRequest req, Principal principal) {
        String staffName = principal != null ? principal.getName() : "staff";
        try {
            SupportTicketMessage msg = supportTicketService.addStaffMessage(id, staffName, com.ofps.common.NoteText.limit(req.message, "The message", com.ofps.common.NoteText.LONG_MAX), req.status);
            SupportTicket ticket = supportTicketService.getAny(id);
            notificationService.notify(ticket.getEmployeeId(),
                    com.ofps.model.NotificationPreference.Category.GENERAL,
                    "Support ticket updated — " + ticket.getSubject(),
                    "There's a new reply on your support ticket \"" + ticket.getSubject() + "\".",
                    "ticket", String.valueOf(ticket.getId()));
            return ResponseEntity.ok(ApiResponse.ok(msg));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    @PutMapping("/{id}/status")
    public ResponseEntity<ApiResponse<?>> updateStatus(@PathVariable Long id, @RequestBody StatusRequest req, Principal principal) {
        String staffName = principal != null ? principal.getName() : "staff";
        try {
            SupportTicket ticket = supportTicketService.updateStatus(id, staffName, req.status);
            notificationService.notify(ticket.getEmployeeId(),
                    com.ofps.model.NotificationPreference.Category.GENERAL,
                    "Support ticket " + ticket.getStatus().toLowerCase() + " — " + ticket.getSubject(),
                    "Your support ticket \"" + ticket.getSubject() + "\" is now " + ticket.getStatus().toLowerCase() + ".",
                    "ticket", String.valueOf(ticket.getId()));
            return ResponseEntity.ok(ApiResponse.ok(toSummary(ticket)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }
}

