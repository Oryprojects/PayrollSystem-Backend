package com.ofps.service;

import com.ofps.model.SupportTicket;
import com.ofps.model.SupportTicketMessage;
import com.ofps.repository.SupportTicketMessageRepository;
import com.ofps.repository.SupportTicketRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class SupportTicketService {

    private static final List<String> VALID_CATEGORIES =
            List.of("ATTENDANCE", "PAYROLL", "PROFILE", "TECHNICAL", "GENERAL");
    private static final List<String> VALID_STATUSES =
            List.of("OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED");

    public static final List<String> HR_CATEGORIES =
            List.of("ATTENDANCE");
    public static final List<String> ADMIN_CATEGORIES =
            List.of("PAYROLL", "PROFILE", "TECHNICAL", "GENERAL");

    @Autowired private SupportTicketRepository ticketRepository;
    @Autowired private SupportTicketMessageRepository messageRepository;
    @Autowired(required = false) private NotificationService notificationService;
    @Autowired(required = false) private com.ofps.repository.UserRepository userRepository;

    @Transactional
    public SupportTicket create(String employeeId, String subject, String category, String message) {
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("subject is required");
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message is required");
        }
        String normalizedCategory = (category != null && VALID_CATEGORIES.contains(category.toUpperCase()))
                ? category.toUpperCase() : "GENERAL";

        SupportTicket ticket = new SupportTicket();
        ticket.setEmployeeId(employeeId);
        ticket.setSubject(subject.trim());
        ticket.setCategory(normalizedCategory);
        ticket.setStatus("OPEN");
        ticket.setCreatedBy(employeeId);
        ticket.setUpdatedBy(employeeId);
        SupportTicket saved = ticketRepository.save(ticket);

        addMessageInternal(saved.getId(), "EMPLOYEE", employeeId, message);
        notifyStaffOnNewTicket(saved);
        return saved;
    }

    private void notifyStaffOnNewTicket(SupportTicket ticket) {
        String cat = ticket.getCategory();
        notifyStaff(ticket,
                "New Support Ticket [" + cat + "] — " + ticket.getSubject(),
                "Employee " + ticket.getEmployeeId() + " raised a " + cat + " ticket: \"" + ticket.getSubject() + "\".");
    }

    /**
     * An employee's follow-up message is as much news to the people working the ticket as the ticket itself (BUG-04: it
     * triggered nothing, so a reply on a ticket already in progress sat unseen until someone opened the queue).
     */
    private void notifyStaffOnEmployeeMessage(SupportTicket ticket) {
        String cat = ticket.getCategory();
        notifyStaff(ticket,
                "New message on Support Ticket [" + cat + "] — " + ticket.getSubject(),
                "Employee " + ticket.getEmployeeId() + " sent a new message on the " + cat + " ticket \"" + ticket.getSubject() + "\".");
    }

    /**
     * Tells whoever works {@code ticket}: Admin for the admin-managed categories, HR for ATTENDANCE, and the person the ticket is
     * assigned to even when their role would not normally see this category (an Admin who picked up an attendance ticket). Each
     * person is told once. Never breaks the caller: a notification problem must not lose the employee's ticket or message.
     */
    private void notifyStaff(SupportTicket ticket, String title, String message) {
        if (notificationService == null || userRepository == null) return;
        try {
            String cat = ticket.getCategory();
            java.util.Set<String> emails = new java.util.LinkedHashSet<>();
            // Admin is notified for admin-managed categories; HR is notified for ATTENDANCE tickets
            if (ADMIN_CATEGORIES.contains(cat)) {
                userRepository.findByRole(com.ofps.model.Role.ADMIN).forEach(u -> addEmail(emails, u.getEmail()));
            }
            if (HR_CATEGORIES.contains(cat)) {
                userRepository.findByRole(com.ofps.model.Role.HR).forEach(u -> addEmail(emails, u.getEmail()));
            }
            String assignee = ticket.getAssignedTo();
            if (assignee != null && !assignee.isBlank()) {
                userRepository.findByUsernameIgnoreCase(assignee.trim()).ifPresent(u -> addEmail(emails, u.getEmail()));
            }
            emails.forEach(email -> notificationService.notifyByEmail(email,
                    com.ofps.model.NotificationPreference.Category.GENERAL,
                    title, message, "ticket", String.valueOf(ticket.getId())));
        } catch (Exception ignored) {}
    }

    private static void addEmail(java.util.Set<String> emails, String email) {
        if (email != null && !email.isBlank()) emails.add(email.trim().toLowerCase());
    }

    /** Returns the ticket only if owned by employeeId; throws otherwise (never leak existence). */
    public SupportTicket getOwned(Long ticketId, String employeeId) {
        SupportTicket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("Ticket not found"));
        if (employeeId == null || !ticket.getEmployeeId().equalsIgnoreCase(employeeId.trim())) {
            throw new IllegalArgumentException("Ticket not found");
        }
        return ticket;
    }

    public SupportTicket getAny(Long ticketId) {
        return ticketRepository.findById(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("Ticket not found"));
    }

    @Transactional
    public SupportTicketMessage addMessage(Long ticketId, String employeeId, String message) {
        SupportTicket ticket = getOwned(ticketId, employeeId);
        if ("RESOLVED".equals(ticket.getStatus()) || "CLOSED".equals(ticket.getStatus())) {
            ticket.setStatus("OPEN"); // employee reply reopens the ticket
        }
        // Any message is activity on the ticket. Stamp it, so the queue can say when the LAST message arrived instead of only
        // when the ticket was raised (an unchanged entity is never written, so @PreUpdate would not do it for an open ticket).
        ticket.setUpdatedBy(employeeId);
        ticket.setUpdatedAt(java.time.LocalDateTime.now());
        ticketRepository.save(ticket);
        SupportTicketMessage saved = addMessageInternal(ticketId, "EMPLOYEE", employeeId, message);
        notifyStaffOnEmployeeMessage(ticket);
        return saved;
    }

    /**
     * Whether a staff member of {@code role} works tickets of {@code category}. HR works the ATTENDANCE tickets and nothing else. An
     * Admin triages every category: their queue lists the other four by default and any category they filter for
     * ({@link #listQueue(String, String, String)}), so no ticket is outside an Admin's reach.
     */
    public static boolean worksCategory(String role, String category) {
        if ("ADMIN".equalsIgnoreCase(role)) return true;
        return HR_CATEGORIES.contains(category == null ? "" : category.trim().toUpperCase());
    }

    /**
     * A ticket by id for a staff member of {@code role}: only one of a category that role works. Anything else is "not found", as it
     * is for an employee asking for someone else's ticket, so the queue's split by role cannot be walked round by typing an id.
     */
    public SupportTicket getInScope(Long ticketId, String role) {
        SupportTicket ticket = getAny(ticketId);
        if (!worksCategory(role, ticket.getCategory())) {
            throw new IllegalArgumentException("Ticket not found");
        }
        return ticket;
    }

    @Transactional
    public SupportTicketMessage addStaffMessage(Long ticketId, String staffName, String message, String newStatus) {
        SupportTicket ticket = getAny(ticketId);
        if (newStatus != null && !newStatus.isBlank()) {
            if (!VALID_STATUSES.contains(newStatus.toUpperCase())) {
                throw new IllegalArgumentException("status must be one of " + VALID_STATUSES);
            }
            ticket.setStatus(newStatus.toUpperCase());
        } else if ("OPEN".equals(ticket.getStatus())) {
            ticket.setStatus("IN_PROGRESS"); // a staff reply on an open ticket picks it up
        }
        ticket.setAssignedTo(staffName);
        ticket.setUpdatedBy(staffName);
        ticket.setUpdatedAt(java.time.LocalDateTime.now()); // a reply is activity even when nothing else on the ticket changed
        ticketRepository.save(ticket);

        if (message == null || message.isBlank()) return null;
        return addMessageInternal(ticketId, "STAFF", staffName, message);
    }

    @Transactional
    public SupportTicket updateStatus(Long ticketId, String staffName, String newStatus) {
        if (!VALID_STATUSES.contains(newStatus.toUpperCase())) {
            throw new IllegalArgumentException("status must be one of " + VALID_STATUSES);
        }
        SupportTicket ticket = getAny(ticketId);
        ticket.setStatus(newStatus.toUpperCase());
        ticket.setUpdatedBy(staffName);
        return ticketRepository.save(ticket);
    }

    private SupportTicketMessage addMessageInternal(Long ticketId, String senderType, String senderName, String message) {
        SupportTicketMessage msg = new SupportTicketMessage();
        msg.setTicketId(ticketId);
        msg.setSenderType(senderType);
        msg.setSenderName(senderName);
        msg.setMessage(message.trim());
        msg.setCreatedBy(senderName);
        msg.setUpdatedBy(senderName);
        return messageRepository.save(msg);
    }

    public List<SupportTicket> listMine(String employeeId) {
        if (employeeId == null || employeeId.isBlank()) return List.of();
        return ticketRepository.findByEmployeeIdIgnoreCaseOrderByCreatedAtDesc(employeeId.trim());
    }

    public List<SupportTicket> listQueue(String statusFilter) {
        if (statusFilter == null || statusFilter.isBlank() || "all".equalsIgnoreCase(statusFilter)) {
            return ticketRepository.findAllByOrderByCreatedAtDesc();
        }
        return ticketRepository.findByStatusInOrderByCreatedAtDesc(List.of(statusFilter.toUpperCase()));
    }

    public List<SupportTicket> listQueue(String statusFilter, String categoryFilter, String role) {
        if (role == null || role.isBlank()) {
            return listQueue(statusFilter);
        }
        boolean isAllStatus = (statusFilter == null || statusFilter.isBlank() || "all".equalsIgnoreCase(statusFilter));
        List<String> statuses = isAllStatus ? null : List.of(statusFilter.toUpperCase());

        String cat = (categoryFilter != null && !categoryFilter.isBlank() && !"all".equalsIgnoreCase(categoryFilter))
                ? categoryFilter.trim().toUpperCase() : null;

        List<String> targetCategories;
        if ("ADMIN".equalsIgnoreCase(role)) {
            if (cat != null) {
                targetCategories = List.of(cat);
            } else {
                targetCategories = ADMIN_CATEGORIES; // Admin triage covers PAYROLL, PROFILE, TECHNICAL, GENERAL
            }
        } else {
            // HR role: restricted to ATTENDANCE only
            if (cat != null) {
                if (HR_CATEGORIES.contains(cat)) {
                    targetCategories = List.of(cat);
                } else {
                    targetCategories = List.of(); // Category outside HR scope (PAYROLL, PROFILE, TECHNICAL, GENERAL)
                }
            } else {
                targetCategories = HR_CATEGORIES;
            }
        }

        if (targetCategories == null) {
            return isAllStatus
                    ? ticketRepository.findAllByOrderByCreatedAtDesc()
                    : ticketRepository.findByStatusInOrderByCreatedAtDesc(statuses);
        } else if (targetCategories.isEmpty()) {
            return List.of();
        } else {
            return isAllStatus
                    ? ticketRepository.findByCategoryInOrderByCreatedAtDesc(targetCategories)
                    : ticketRepository.findByStatusInAndCategoryInOrderByCreatedAtDesc(statuses, targetCategories);
        }
    }

    public List<SupportTicketMessage> getThread(Long ticketId) {
        return messageRepository.findByTicketIdOrderByCreatedAtAsc(ticketId);
    }
}
