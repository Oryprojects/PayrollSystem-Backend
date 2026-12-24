package com.ofps.controller;

import com.ofps.model.SupportTicket;
import com.ofps.model.SupportTicketMessage;
import com.ofps.service.NotificationService;
import com.ofps.service.SupportTicketService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AdminSupportTicketControllerTest {

    private AdminSupportTicketController controller;
    private SupportTicketService service;
    private NotificationService notificationService;

    @BeforeEach
    void setUp() {
        controller = new AdminSupportTicketController();
        service = mock(SupportTicketService.class);
        notificationService = mock(NotificationService.class);
        ReflectionTestUtils.setField(controller, "supportTicketService", service);
        ReflectionTestUtils.setField(controller, "notificationService", notificationService);
    }

    private Principal principalFor(String username) { return () -> username; }

    @Test
    void getQueueRoleReturnsAdmin() {
        assertThat(controller.getQueueRole(null)).isEqualTo("ADMIN");
    }

    @Test
    void queueFetchesWithAdminRole() {
        SupportTicket ticket = new SupportTicket();
        ticket.setId(10L);
        ticket.setEmployeeId("EMP-001");
        ticket.setSubject("Payroll deduction query");
        ticket.setCategory("PAYROLL");
        ticket.setStatus("OPEN");
        when(service.listQueue(eq("OPEN"), eq("PAYROLL"), eq("ADMIN"))).thenReturn(List.of(ticket));

        var resp = controller.queue("OPEN", "PAYROLL", null);
        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getData()).hasSize(1);
        assertThat(resp.getBody().getData().get(0).get("category")).isEqualTo("PAYROLL");
    }

    @Test
    void replyNotifiesTheOwningEmployee() {
        SupportTicket ticket = new SupportTicket();
        ticket.setId(10L);
        ticket.setEmployeeId("EMP-001");
        ticket.setSubject("Payroll deduction query");
        SupportTicketMessage msg = new SupportTicketMessage();
        when(service.addStaffMessage(eq(10L), eq("admin.user"), any(), any())).thenReturn(msg);
        when(service.getAny(10L)).thenReturn(ticket);

        BaseSupportTicketController.ReplyRequest req = new BaseSupportTicketController.ReplyRequest();
        req.message = "We corrected your deduction";

        controller.reply(10L, req, principalFor("admin.user"));

        verify(notificationService).notify(eq("EMP-001"),
                eq(com.ofps.model.NotificationPreference.Category.GENERAL),
                any(), any(), any(), eq("10"));
    }

    @Test
    void queueIncludesUnreadCountAndOpeningThreadMarksTicketNotificationsRead() {
        SupportTicket ticket = new SupportTicket();
        ticket.setId(42L);
        ticket.setEmployeeId("EMP-001");
        ticket.setSubject("Salary mismatch");
        ticket.setCategory("PAYROLL");
        ticket.setStatus("OPEN");
        when(service.listQueue(eq("OPEN"), eq(null), eq("ADMIN"))).thenReturn(List.of(ticket));
        when(notificationService.unreadCountsByEntity("admin@oryfolks.com", "ticket"))
                .thenReturn(java.util.Map.of("42", 3));
        when(service.getAny(42L)).thenReturn(ticket);
        when(service.getThread(42L)).thenReturn(List.of());

        var queueResp = controller.queue("OPEN", null,
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("admin@oryfolks.com", "pw"));
        assertThat(queueResp.getBody().getData().get(0)).containsEntry("unreadCount", 3);

        controller.getThread(42L, principalFor("admin@oryfolks.com"));
        verify(notificationService).markEntityNotificationsRead("admin@oryfolks.com", "ticket", "42");
    }
}

