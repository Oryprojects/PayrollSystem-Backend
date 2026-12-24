package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.SupportTicket;
import com.ofps.model.SupportTicketMessage;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.SupportTicketService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Employee self-service: create/list-mine/view-thread/reply. Identity is always
// resolved from the JWT principal — never a path/query employeeId (CLAUDE.md §5).
@RestController
@RequestMapping("/api/employee/support-tickets")
public class SupportTicketController {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private SupportTicketService supportTicketService;
    @Autowired(required = false) private com.ofps.service.NotificationService notificationService;

    private Employee resolveEmployee(Principal principal) {
        if (principal == null || principal.getName() == null) return null;
        String name = principal.getName();
        User user = userRepository.findByUsernameIgnoreCase(name)
                .or(() -> userRepository.findByUsername(name))
                .or(() -> userRepository.findByEmailIgnoreCase(name))
                .or(() -> userRepository.findByEmail(name))
                .orElse(null);
        String email = user != null ? user.getEmail() : (name.contains("@") ? name : null);
        if (email == null) return null;
        return employeeRepository.findByEmailIgnoreCase(email)
                .or(() -> employeeRepository.findByEmail(email))
                .orElse(null);
    }

    public static class CreateTicketRequest {
        public String subject;
        public String category;
        public String message;
    }

    public static class ReplyRequest {
        public String message;
    }

    private Map<String, Object> toSummary(SupportTicket t) {
        return toSummary(t, 0);
    }

    private Map<String, Object> toSummary(SupportTicket t, int unreadCount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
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

    /** Longest ticket subject. Keep in step with TICKET_SUBJECT_MAX_LENGTH in frontend/src/utils/textLimits.js. */
    static final int SUBJECT_MAX = 120;

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> create(@RequestBody CreateTicketRequest req, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        // The screen stops typing at SUBJECT_MAX; this is the server side of the same limit, so a direct call cannot store a subject
        // that would not fit its column. Read before the try: a refusal here is a 400 from the shared handler.
        String subject = com.ofps.common.NoteText.limit(req.subject, "The subject", SUBJECT_MAX);
        String description = com.ofps.common.NoteText.limit(req.message, "The description", com.ofps.common.NoteText.LONG_MAX);
        try {
            SupportTicket ticket = supportTicketService.create(employee.getEmployeeId(), subject, req.category, description);
            return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(toSummary(ticket)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> listMine(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.ok(ApiResponse.ok(List.of()));
        String email = employee.getEmail();
        Map<String, Integer> unread = (notificationService != null && email != null)
                ? notificationService.unreadCountsByEntity(email, "ticket")
                : Map.of();
        List<Map<String, Object>> tickets = supportTicketService.listMine(employee.getEmployeeId())
                .stream()
                .map(t -> toSummary(t, unread.getOrDefault(String.valueOf(t.getId()), 0)))
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(tickets));
    }

    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> getThread(@PathVariable Long id, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        try {
            SupportTicket ticket = supportTicketService.getOwned(id, employee.getEmployeeId());
            List<SupportTicketMessage> messages = supportTicketService.getThread(id);
            if (notificationService != null && employee.getEmail() != null) {
                notificationService.markEntityNotificationsRead(employee.getEmail(), "ticket", String.valueOf(id));
            }
            Map<String, Object> resp = toSummary(ticket);
            resp.put("messages", messages);
            return ResponseEntity.ok(ApiResponse.ok(resp));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        }
    }

    @PostMapping("/{id}/reply")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> reply(@PathVariable Long id, @RequestBody ReplyRequest req, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        try {
            SupportTicketMessage msg = supportTicketService.addMessage(id, employee.getEmployeeId(), com.ofps.common.NoteText.limit(req.message, "The message", com.ofps.common.NoteText.LONG_MAX));
            return ResponseEntity.ok(ApiResponse.ok(msg));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        }
    }
}
