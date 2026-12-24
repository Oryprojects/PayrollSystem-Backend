package com.ofps.controller;

import com.ofps.model.SupportTicket;
import com.ofps.model.SupportTicketMessage;
import com.ofps.service.NotificationService;
import com.ofps.service.SupportTicketService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Role-gating (HR/ADMIN allowed, MANAGER blocked) is covered by RbacMatrixTest,
 *  which exercises the real @PreAuthorize + SecurityConfig chain. This file covers
 *  the controller's own logic: reply fires a notification, status updates apply. */
class StaffSupportTicketControllerTest {

    private StaffSupportTicketController controller;
    private SupportTicketService service;
    private NotificationService notificationService;

    @BeforeEach
    void setUp() {
        controller = new StaffSupportTicketController();
        service = mock(SupportTicketService.class);
        notificationService = mock(NotificationService.class);
        ReflectionTestUtils.setField(controller, "supportTicketService", service);
        ReflectionTestUtils.setField(controller, "notificationService", notificationService);
    }

    private Principal principalFor(String username) { return () -> username; }

    @Test
    void replyNotifiesTheOwningEmployee() {
        SupportTicket ticket = new SupportTicket();
        ticket.setId(1L);
        ticket.setEmployeeId("EMP-001");
        ticket.setSubject("Payslip missing");
        SupportTicketMessage msg = new SupportTicketMessage();
        when(service.addStaffMessage(eq(1L), eq("hr.jane"), any(), any())).thenReturn(msg);
        when(service.getAny(1L)).thenReturn(ticket);

        StaffSupportTicketController.ReplyRequest req = new StaffSupportTicketController.ReplyRequest();
        req.message = "Looking into it";

        controller.reply(1L, req, principalFor("hr.jane"));

        verify(notificationService).notify(eq("EMP-001"),
                eq(com.ofps.model.NotificationPreference.Category.GENERAL),
                any(), any(), any(), eq("1"));
    }

    @Test
    void statusUpdateDelegatesToService() {
        SupportTicket ticket = new SupportTicket();
        ticket.setId(1L);
        ticket.setStatus("RESOLVED");
        when(service.updateStatus(1L, "hr.jane", "resolved")).thenReturn(ticket);

        StaffSupportTicketController.StatusRequest req = new StaffSupportTicketController.StatusRequest();
        req.status = "resolved";

        var resp = controller.updateStatus(1L, req, principalFor("hr.jane"));

        verify(service).updateStatus(1L, "hr.jane", "resolved");
        org.assertj.core.api.Assertions.assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
    }

    // QA bug found 2026-08-21 (Employee Help sub-area): a pure status change (no reply
    // message) used to never notify the employee at all — unlike reply(), which always
    // has. HR marking a ticket RESOLVED/CLOSED left the employee with no signal.
    @Test
    void statusUpdateNotifiesTheOwningEmployee() {
        SupportTicket ticket = new SupportTicket();
        ticket.setId(1L);
        ticket.setEmployeeId("EMP-001");
        ticket.setSubject("Payslip missing");
        ticket.setStatus("RESOLVED");
        when(service.updateStatus(1L, "hr.jane", "resolved")).thenReturn(ticket);

        StaffSupportTicketController.StatusRequest req = new StaffSupportTicketController.StatusRequest();
        req.status = "resolved";

        controller.updateStatus(1L, req, principalFor("hr.jane"));

        verify(notificationService).notify(eq("EMP-001"),
                eq(com.ofps.model.NotificationPreference.Category.GENERAL),
                any(), any(), any(), eq("1"));
    }
    // ── HR works the ATTENDANCE tickets only, by id as well as in the list ────────────────────────────────────────────────
    // The list is filtered by role; opening, replying to and closing a ticket by its id are not (BaseSupportTicketController), so an
    // HR user could read, answer and close a PAYROLL ticket by typing its number. The controller asks the service first whether the
    // ticket is one HR works; a ticket that is not is answered like one that does not exist, and nothing else is called.

    private void ticketIsOutsideHrsCategories(long id) {
        when(service.getInScope(id, "HR")).thenThrow(new IllegalArgumentException("Ticket not found"));
    }

    @Test
    void theQueueIsAskedForAsHr() {
        org.assertj.core.api.Assertions.assertThat(controller.getQueueRole(null)).isEqualTo("HR");
        controller.queue("OPEN", null, null);
        verify(service).listQueue("OPEN", null, "HR");
    }

    @Test
    void openingATicketOutsideHrsCategoriesIsNotFound_andReadsNothing() {
        ticketIsOutsideHrsCategories(7L);

        var resp = controller.getThread(7L);

        org.assertj.core.api.Assertions.assertThat(resp.getStatusCode().value()).isEqualTo(404);
        org.assertj.core.api.Assertions.assertThat(resp.getBody().getMessage()).isEqualTo("Ticket not found");
        verify(service, org.mockito.Mockito.never()).getAny(any());
        verify(service, org.mockito.Mockito.never()).getThread(any());
    }

    @Test
    void replyingToATicketOutsideHrsCategoriesIsRefused_andWritesAndNotifiesNothing() {
        ticketIsOutsideHrsCategories(7L);
        StaffSupportTicketController.ReplyRequest req = new StaffSupportTicketController.ReplyRequest();
        req.message = "Looking into it";
        req.status = "resolved";

        var resp = controller.reply(7L, req, principalFor("hr.jane"));

        org.assertj.core.api.Assertions.assertThat(resp.getStatusCode().value()).isEqualTo(400);
        org.assertj.core.api.Assertions.assertThat(resp.getBody().getMessage()).isEqualTo("Ticket not found");
        verify(service, org.mockito.Mockito.never()).addStaffMessage(any(), any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(notificationService);
    }

    @Test
    void closingATicketOutsideHrsCategoriesIsRefused_andChangesAndNotifiesNothing() {
        ticketIsOutsideHrsCategories(7L);
        StaffSupportTicketController.StatusRequest req = new StaffSupportTicketController.StatusRequest();
        req.status = "closed";

        var resp = controller.updateStatus(7L, req, principalFor("hr.jane"));

        org.assertj.core.api.Assertions.assertThat(resp.getStatusCode().value()).isEqualTo(400);
        verify(service, org.mockito.Mockito.never()).updateStatus(any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(notificationService);
    }

    @Test
    void aTicketHrWorksIsOpenedWithItsMessages_afterTheScopeWasAskedAsHr() {
        SupportTicket ticket = new SupportTicket();
        ticket.setId(1L);
        ticket.setEmployeeId("EMP-001");
        ticket.setSubject("Attendance not marked");
        ticket.setCategory("ATTENDANCE");
        SupportTicketMessage msg = new SupportTicketMessage();
        when(service.getInScope(1L, "HR")).thenReturn(ticket);
        when(service.getAny(1L)).thenReturn(ticket);
        when(service.getThread(1L)).thenReturn(java.util.List.of(msg));

        var resp = controller.getThread(1L);

        org.assertj.core.api.Assertions.assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> body = (java.util.Map<String, Object>) resp.getBody().getData();
        org.assertj.core.api.Assertions.assertThat(body.get("category")).isEqualTo("ATTENDANCE");
        org.assertj.core.api.Assertions.assertThat(body.get("messages")).isEqualTo(java.util.List.of(msg));
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(service);
        order.verify(service).getInScope(1L, "HR");          // HR's role, never ADMIN's, and before anything is read
        order.verify(service).getAny(1L);
    }

    @Test
    void theScopeIsCheckedBeforeAReplyOrAStatusChangeIsMade() {
        SupportTicket ticket = new SupportTicket();
        ticket.setId(1L);
        ticket.setEmployeeId("EMP-001");
        ticket.setSubject("Attendance not marked");
        ticket.setStatus("RESOLVED");
        when(service.addStaffMessage(eq(1L), eq("hr.jane"), any(), any())).thenReturn(new SupportTicketMessage());
        when(service.getAny(1L)).thenReturn(ticket);
        when(service.updateStatus(1L, "hr.jane", "resolved")).thenReturn(ticket);
        StaffSupportTicketController.ReplyRequest reply = new StaffSupportTicketController.ReplyRequest();
        reply.message = "Marked now";
        StaffSupportTicketController.StatusRequest status = new StaffSupportTicketController.StatusRequest();
        status.status = "resolved";

        controller.reply(1L, reply, principalFor("hr.jane"));
        controller.updateStatus(1L, status, principalFor("hr.jane"));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(service);
        order.verify(service).getInScope(1L, "HR");
        order.verify(service).addStaffMessage(eq(1L), eq("hr.jane"), any(), any());
        order.verify(service).getInScope(1L, "HR");
        order.verify(service).updateStatus(1L, "hr.jane", "resolved");
    }

    // BUG-03: the staff row carried only the raw employee ID, which cannot be checked by eye against the person who raised the ticket.
    @Test
    void queueRowsAndTheThreadCarryTheEmployeesNameBesideTheId() {
        com.ofps.repository.EmployeeRepository employees = mock(com.ofps.repository.EmployeeRepository.class);
        ReflectionTestUtils.setField(controller, "employeeRepository", employees);
        com.ofps.model.Employee thanusree = new com.ofps.model.Employee();
        thanusree.setEmployeeId("EMP-2024-004");
        thanusree.setName("Thanusree Challagundla");
        SupportTicket ticket = new SupportTicket();
        ticket.setId(5L);
        ticket.setEmployeeId("EMP-2024-004");
        ticket.setSubject("Mismatch");
        ticket.setCategory("ATTENDANCE");
        when(service.listQueue("OPEN", null, "HR")).thenReturn(java.util.List.of(ticket));
        when(employees.findByEmployeeIdIn(any())).thenReturn(java.util.List.of(thanusree));
        when(service.getInScope(5L, "HR")).thenReturn(ticket);
        when(service.getAny(5L)).thenReturn(ticket);
        when(employees.findByEmployeeId("EMP-2024-004")).thenReturn(java.util.Optional.of(thanusree));

        var queue = controller.queue("OPEN", null, null).getBody().getData();
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> thread = (java.util.Map<String, Object>) controller.getThread(5L).getBody().getData();

        org.assertj.core.api.Assertions.assertThat(queue).hasSize(1);
        org.assertj.core.api.Assertions.assertThat(queue.get(0)).containsEntry("employeeId", "EMP-2024-004").containsEntry("employeeName", "Thanusree Challagundla");
        org.assertj.core.api.Assertions.assertThat(thread).containsEntry("employeeId", "EMP-2024-004").containsEntry("employeeName", "Thanusree Challagundla");
        verify(employees, org.mockito.Mockito.times(1)).findByEmployeeIdIn(any());   // one lookup for the page, not one per row
    }
}
