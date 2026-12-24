package com.ofps.service;

import com.ofps.model.SupportTicket;
import com.ofps.model.SupportTicketMessage;
import com.ofps.repository.SupportTicketMessageRepository;
import com.ofps.repository.SupportTicketRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SupportTicketServiceTest {

    @Mock private SupportTicketRepository ticketRepository;
    @Mock private SupportTicketMessageRepository messageRepository;
    @Mock private NotificationService notificationService;
    @Mock private com.ofps.repository.UserRepository userRepository;

    @InjectMocks private SupportTicketService service;

    @Test
    void createSeedsFirstMessage() {
        when(ticketRepository.save(any(SupportTicket.class))).thenAnswer(inv -> {
            SupportTicket t = inv.getArgument(0);
            t.setId(1L);
            return t;
        });
        when(messageRepository.save(any(SupportTicketMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        SupportTicket ticket = service.create("EMP-001", "Payslip missing", "PAYROLL", "My March payslip is missing.");

        assertThat(ticket.getStatus()).isEqualTo("OPEN");
        assertThat(ticket.getCategory()).isEqualTo("PAYROLL");
        verify(messageRepository).save(any(SupportTicketMessage.class));
    }

    @Test
    void createRejectsBlankSubject() {
        assertThatThrownBy(() -> service.create("EMP-001", "  ", "PAYROLL", "msg"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void createDefaultsUnknownCategoryToGeneral() {
        when(ticketRepository.save(any(SupportTicket.class))).thenAnswer(inv -> {
            SupportTicket t = inv.getArgument(0);
            t.setId(1L);
            return t;
        });
        when(messageRepository.save(any(SupportTicketMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        SupportTicket ticket = service.create("EMP-001", "Help", "NOT_A_CATEGORY", "msg");

        assertThat(ticket.getCategory()).isEqualTo("GENERAL");
    }

    @Test
    void getOwnedThrowsForNonOwner() {
        SupportTicket t = new SupportTicket();
        t.setId(1L);
        t.setEmployeeId("EMP-001");
        when(ticketRepository.findById(1L)).thenReturn(Optional.of(t));

        assertThatThrownBy(() -> service.getOwned(1L, "EMP-002"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void employeeReplyReopensResolvedTicket() {
        SupportTicket t = new SupportTicket();
        t.setId(1L);
        t.setEmployeeId("EMP-001");
        t.setStatus("RESOLVED");
        when(ticketRepository.findById(1L)).thenReturn(Optional.of(t));
        when(ticketRepository.save(any(SupportTicket.class))).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepository.save(any(SupportTicketMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        service.addMessage(1L, "EMP-001", "Still not fixed");

        assertThat(t.getStatus()).isEqualTo("OPEN");
    }

    @Test
    void staffReplyOnOpenTicketMovesToInProgress() {
        SupportTicket t = new SupportTicket();
        t.setId(1L);
        t.setEmployeeId("EMP-001");
        t.setStatus("OPEN");
        when(ticketRepository.findById(1L)).thenReturn(Optional.of(t));
        when(ticketRepository.save(any(SupportTicket.class))).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepository.save(any(SupportTicketMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        service.addStaffMessage(1L, "hr.jane", "Looking into it", null);

        assertThat(t.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(t.getAssignedTo()).isEqualTo("hr.jane");
    }

    @Test
    void staffReplyCanExplicitlySetStatus() {
        SupportTicket t = new SupportTicket();
        t.setId(1L);
        t.setEmployeeId("EMP-001");
        t.setStatus("IN_PROGRESS");
        when(ticketRepository.findById(1L)).thenReturn(Optional.of(t));
        when(ticketRepository.save(any(SupportTicket.class))).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepository.save(any(SupportTicketMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        service.addStaffMessage(1L, "hr.jane", "All set", "resolved");

        assertThat(t.getStatus()).isEqualTo("RESOLVED");
    }

    @Test
    void listQueue_asHr_scopesToHrCategories() {
        when(ticketRepository.findByStatusInAndCategoryInOrderByCreatedAtDesc(
                org.mockito.ArgumentMatchers.eq(java.util.List.of("OPEN")),
                org.mockito.ArgumentMatchers.eq(SupportTicketService.HR_CATEGORIES)))
                .thenReturn(java.util.List.of());

        var result = service.listQueue("OPEN", null, "HR");
        assertThat(result).isNotNull();
        verify(ticketRepository).findByStatusInAndCategoryInOrderByCreatedAtDesc(
                java.util.List.of("OPEN"), SupportTicketService.HR_CATEGORIES);
    }

    @Test
    void listQueue_asAdmin_withAll_queriesAdminCategories() {
        when(ticketRepository.findByStatusInAndCategoryInOrderByCreatedAtDesc(
                org.mockito.ArgumentMatchers.eq(java.util.List.of("OPEN")),
                org.mockito.ArgumentMatchers.eq(SupportTicketService.ADMIN_CATEGORIES)))
                .thenReturn(java.util.List.of());

        var result = service.listQueue("OPEN", "all", "ADMIN");
        assertThat(result).isNotNull();
        verify(ticketRepository).findByStatusInAndCategoryInOrderByCreatedAtDesc(
                java.util.List.of("OPEN"), SupportTicketService.ADMIN_CATEGORIES);
    }

    @Test
    void listQueue_asAdmin_withTechnical_queriesTechnicalCategory() {
        when(ticketRepository.findByStatusInAndCategoryInOrderByCreatedAtDesc(
                org.mockito.ArgumentMatchers.eq(java.util.List.of("OPEN")),
                org.mockito.ArgumentMatchers.eq(java.util.List.of("TECHNICAL"))))
                .thenReturn(java.util.List.of());

        var result = service.listQueue("OPEN", "TECHNICAL", "ADMIN");
        assertThat(result).isNotNull();
        verify(ticketRepository).findByStatusInAndCategoryInOrderByCreatedAtDesc(
                java.util.List.of("OPEN"), java.util.List.of("TECHNICAL"));
    }

    @Test
    void createPayrollTicketNotifiesAdminOnly() {
        when(ticketRepository.save(any(SupportTicket.class))).thenAnswer(inv -> {
            SupportTicket t = inv.getArgument(0);
            t.setId(2L);
            return t;
        });
        when(messageRepository.save(any(SupportTicketMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        com.ofps.model.User admin = new com.ofps.model.User();
        admin.setEmail("admin@oryfolks.com");

        when(userRepository.findByRole(com.ofps.model.Role.ADMIN)).thenReturn(java.util.List.of(admin));

        SupportTicket ticket = service.create("EMP-001", "Tax deduction query", "PAYROLL", "Why was TDS higher?");

        assertThat(ticket.getCategory()).isEqualTo("PAYROLL");
        verify(notificationService).notifyByEmail(eq("admin@oryfolks.com"), any(), any(), any(), any(), eq("2"));
        verify(notificationService, never()).notifyByEmail(eq("hr@oryfolks.com"), any(), any(), any(), any(), eq("2"));
    }

    @Test
    void createAttendanceTicketNotifiesHrOnly() {
        when(ticketRepository.save(any(SupportTicket.class))).thenAnswer(inv -> {
            SupportTicket t = inv.getArgument(0);
            t.setId(3L);
            return t;
        });
        when(messageRepository.save(any(SupportTicketMessage.class))).thenAnswer(inv -> inv.getArgument(0));

        com.ofps.model.User hr = new com.ofps.model.User();
        hr.setEmail("hr@oryfolks.com");

        when(userRepository.findByRole(com.ofps.model.Role.HR)).thenReturn(java.util.List.of(hr));

        SupportTicket ticket = service.create("EMP-001", "Punch missing", "ATTENDANCE", "Missed check-in yesterday");

        assertThat(ticket.getCategory()).isEqualTo("ATTENDANCE");
        verify(notificationService).notifyByEmail(eq("hr@oryfolks.com"), any(), any(), any(), any(), eq("3"));
        verify(notificationService, never()).notifyByEmail(eq("admin@oryfolks.com"), any(), any(), any(), any(), eq("3"));
    }
    // ── by id, not only in the list: HR works the ATTENDANCE tickets; an Admin triages every category ─────────────────────

    private SupportTicket ticketIn(String category) {
        SupportTicket t = new SupportTicket();
        t.setId(9L);
        t.setEmployeeId("EMP-001");
        t.setCategory(category);
        t.setStatus("OPEN");
        when(ticketRepository.findById(9L)).thenReturn(Optional.of(t));
        return t;
    }

    @Test
    void hrWorksAttendanceOnly_anAdminEveryCategory() {
        assertThat(SupportTicketService.worksCategory("HR", "ATTENDANCE")).isTrue();
        for (String other : new String[]{"PAYROLL", "PROFILE", "TECHNICAL", "GENERAL"}) {
            assertThat(SupportTicketService.worksCategory("HR", other)).as("HR and " + other).isFalse();
            assertThat(SupportTicketService.worksCategory("ADMIN", other)).as("ADMIN and " + other).isTrue();
        }
        assertThat(SupportTicketService.worksCategory("ADMIN", "ATTENDANCE")).as("an Admin can list ATTENDANCE by filtering for it, so can open it").isTrue();
        assertThat(SupportTicketService.worksCategory("admin", "PAYROLL")).as("the role is not case-sensitive").isTrue();
        assertThat(SupportTicketService.worksCategory(null, "PAYROLL")).as("anything that is not ADMIN is held to HR's categories, as in the list").isFalse();
        assertThat(SupportTicketService.worksCategory("HR", null)).as("a ticket with no category is in nobody's categories but an Admin's").isFalse();
        assertThat(SupportTicketService.worksCategory("HR", " attendance ")).as("whatever its case or spacing").isTrue();
    }

    @Test
    void hrOpensAnAttendanceTicketAndNotAnyOther() {
        SupportTicket attendance = ticketIn("ATTENDANCE");
        assertThat(service.getInScope(9L, "HR")).isSameAs(attendance);

        for (String other : new String[]{"PAYROLL", "PROFILE", "TECHNICAL", "GENERAL", null, ""}) {
            ticketIn(other);
            assertThatThrownBy(() -> service.getInScope(9L, "HR")).as(String.valueOf(other)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Ticket not found");
        }
    }

    @Test
    void anAdminOpensATicketOfAnyCategory() {
        for (String category : new String[]{"PAYROLL", "PROFILE", "TECHNICAL", "GENERAL", "ATTENDANCE"}) {
            SupportTicket t = ticketIn(category);
            assertThat(service.getInScope(9L, "ADMIN")).as(category).isSameAs(t);
        }
    }

    @Test
    void aTicketThatDoesNotExistIsNotFoundForEveryRole_withTheSameWordsAsOneOutsideTheRolesCategories() {
        when(ticketRepository.findById(404L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getInScope(404L, "HR")).isInstanceOf(IllegalArgumentException.class).hasMessage("Ticket not found");
        assertThatThrownBy(() -> service.getInScope(404L, "ADMIN")).isInstanceOf(IllegalArgumentException.class).hasMessage("Ticket not found");
    }

    @Test
    void lookingATicketUpInScopeChangesNothing() {
        ticketIn("ATTENDANCE");
        service.getInScope(9L, "HR");
        verify(ticketRepository, never()).save(any());
        verify(messageRepository, never()).save(any());
    }

    // BUG-04: a new message from the employee triggered no notification at all (only a NEW ticket did), so a follow-up on a ticket
    // that was already in progress sat unseen until someone happened to open the queue.
    private SupportTicket ownedTicket(String category, String status, String assignedTo) {
        SupportTicket t = new SupportTicket();
        t.setId(7L);
        t.setEmployeeId("EMP-001");
        t.setSubject("Punch missing");
        t.setCategory(category);
        t.setStatus(status);
        t.setAssignedTo(assignedTo);
        when(ticketRepository.findById(7L)).thenReturn(Optional.of(t));
        when(ticketRepository.save(any(SupportTicket.class))).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepository.save(any(SupportTicketMessage.class))).thenAnswer(inv -> inv.getArgument(0));
        return t;
    }

    private static com.ofps.model.User userWithEmail(String email) {
        com.ofps.model.User u = new com.ofps.model.User();
        u.setEmail(email);
        return u;
    }

    @Test
    void employeeMessageOnAnAttendanceTicketNotifiesHrOnly() {
        ownedTicket("ATTENDANCE", "IN_PROGRESS", null);
        when(userRepository.findByRole(com.ofps.model.Role.HR)).thenReturn(java.util.List.of(userWithEmail("hr@oryfolks.com")));

        service.addMessage(7L, "EMP-001", "Any update?");

        verify(notificationService).notifyByEmail(eq("hr@oryfolks.com"), any(), any(), any(), eq("ticket"), eq("7"));
        verify(notificationService, never()).notifyByEmail(eq("admin@oryfolks.com"), any(), any(), any(), any(), any());
        verify(userRepository, never()).findByRole(com.ofps.model.Role.ADMIN);
    }

    @Test
    void employeeMessageOnAPayrollTicketNotifiesAdminOnly() {
        ownedTicket("PAYROLL", "OPEN", null);
        when(userRepository.findByRole(com.ofps.model.Role.ADMIN)).thenReturn(java.util.List.of(userWithEmail("admin@oryfolks.com")));

        service.addMessage(7L, "EMP-001", "Still wrong");

        verify(notificationService).notifyByEmail(eq("admin@oryfolks.com"), any(), any(), any(), eq("ticket"), eq("7"));
        verify(userRepository, never()).findByRole(com.ofps.model.Role.HR);
    }

    @Test
    void employeeMessageAlsoReachesTheAssigneeWhoseRoleDoesNotWorkTheCategoryAndNobodyTwice() {
        // an Admin picked up an ATTENDANCE ticket: HR works it by role, the Admin by assignment
        ownedTicket("ATTENDANCE", "IN_PROGRESS", "admin");
        when(userRepository.findByRole(com.ofps.model.Role.HR)).thenReturn(java.util.List.of(userWithEmail("hr@oryfolks.com")));
        when(userRepository.findByUsernameIgnoreCase("admin")).thenReturn(Optional.of(userWithEmail("Admin@oryfolks.com")));

        service.addMessage(7L, "EMP-001", "Any update?");

        verify(notificationService).notifyByEmail(eq("hr@oryfolks.com"), any(), any(), any(), eq("ticket"), eq("7"));
        verify(notificationService).notifyByEmail(eq("admin@oryfolks.com"), any(), any(), any(), eq("ticket"), eq("7"));
    }

    @Test
    void anAssigneeWhoIsAlsoInTheRoleIsTold_once() {
        ownedTicket("ATTENDANCE", "IN_PROGRESS", "hr");
        when(userRepository.findByRole(com.ofps.model.Role.HR)).thenReturn(java.util.List.of(userWithEmail("hr@oryfolks.com")));
        when(userRepository.findByUsernameIgnoreCase("hr")).thenReturn(Optional.of(userWithEmail("hr@oryfolks.com")));

        service.addMessage(7L, "EMP-001", "Any update?");

        verify(notificationService, org.mockito.Mockito.times(1)).notifyByEmail(eq("hr@oryfolks.com"), any(), any(), any(), any(), any());
    }

    @Test
    void aFailingNotificationNeverLosesTheEmployeesMessage() {
        ownedTicket("ATTENDANCE", "OPEN", null);
        when(userRepository.findByRole(com.ofps.model.Role.HR)).thenThrow(new IllegalStateException("db down"));

        SupportTicketMessage saved = service.addMessage(7L, "EMP-001", "Hello");

        assertThat(saved.getMessage()).isEqualTo("Hello");
        verify(messageRepository).save(any(SupportTicketMessage.class));
    }

    @Test
    void employeeMessageStampsTheTicketsLastActivityEvenWhenItIsNotReopened() {
        SupportTicket t = ownedTicket("ATTENDANCE", "IN_PROGRESS", null);
        java.time.LocalDateTime raised = java.time.LocalDateTime.now().minusDays(3);
        t.setCreatedAt(raised);
        t.setUpdatedAt(raised);

        service.addMessage(7L, "EMP-001", "Any update?");

        assertThat(t.getUpdatedAt()).as("a message three days after the ticket moves its last-activity time").isAfter(raised.plusDays(2));
        assertThat(t.getCreatedAt()).isEqualTo(raised);
        assertThat(t.getUpdatedBy()).isEqualTo("EMP-001");
        verify(ticketRepository).save(t);
    }

    @Test
    void staffReplyStampsTheTicketsLastActivityToo() {
        SupportTicket t = ownedTicket("ATTENDANCE", "IN_PROGRESS", "hr.jane");
        java.time.LocalDateTime raised = java.time.LocalDateTime.now().minusDays(3);
        t.setUpdatedAt(raised);
        t.setUpdatedBy("hr.jane");

        service.addStaffMessage(7L, "hr.jane", "Looking into it", null);   // nothing else on the ticket changes

        assertThat(t.getUpdatedAt()).isAfter(raised.plusDays(2));
    }
}
