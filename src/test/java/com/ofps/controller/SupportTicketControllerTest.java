package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.SupportTicketService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Ownership must be resolved from the JWT principal — an employee must never be
 *  able to read another employee's ticket thread by guessing an id. */
class SupportTicketControllerTest {

    private SupportTicketController controller;
    private UserRepository userRepo;
    private EmployeeRepository empRepo;
    private SupportTicketService service;
    private com.ofps.service.NotificationService notificationService;

    @BeforeEach
    void setUp() {
        controller = new SupportTicketController();
        userRepo = mock(UserRepository.class);
        empRepo = mock(EmployeeRepository.class);
        service = mock(SupportTicketService.class);
        notificationService = mock(com.ofps.service.NotificationService.class);
        ReflectionTestUtils.setField(controller, "userRepository", userRepo);
        ReflectionTestUtils.setField(controller, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(controller, "supportTicketService", service);
        ReflectionTestUtils.setField(controller, "notificationService", notificationService);
    }

    private Principal principalFor(String username) { return () -> username; }

    private void wireEmployee(String username, String employeeId) {
        User user = new User();
        user.setUsername(username);
        user.setEmail(username + "@oryfolks.com");
        Employee emp = new Employee();
        emp.setEmployeeId(employeeId);
        emp.setEmail(username + "@oryfolks.com");
        when(userRepo.findByUsername(username)).thenReturn(Optional.of(user));
        when(userRepo.findByUsernameIgnoreCase(username)).thenReturn(Optional.of(user));
        when(empRepo.findByEmail(username + "@oryfolks.com")).thenReturn(Optional.of(emp));
        when(empRepo.findByEmailIgnoreCase(username + "@oryfolks.com")).thenReturn(Optional.of(emp));
    }

    @Test
    void cannotReadAnotherEmployeesTicket() {
        wireEmployee("empB", "EMP-002");
        when(service.getOwned(1L, "EMP-002")).thenThrow(new IllegalArgumentException("Ticket not found"));

        ResponseEntity<ApiResponse<?>> resp = controller.getThread(1L, principalFor("empB"));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void aSubjectOverTheLimitIsRefusedBeforeAnythingIsStored() {
        wireEmployee("empA", "EMP-001");
        SupportTicketController.CreateTicketRequest req = new SupportTicketController.CreateTicketRequest();
        req.subject = "x".repeat(SupportTicketController.SUBJECT_MAX + 1);
        req.category = "PAYROLL";
        req.message = "My payslip is wrong";

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.create(req, principalFor("empA")))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("The subject must be 120 characters or fewer");
        org.mockito.Mockito.verifyNoInteractions(service);
    }

    @Test
    void aSubjectAtTheLimitIsTrimmedAndStored() {
        wireEmployee("empA", "EMP-001");
        com.ofps.model.SupportTicket stored = new com.ofps.model.SupportTicket();
        stored.setEmployeeId("EMP-001");
        stored.setSubject("ok");
        stored.setCategory("PAYROLL");
        stored.setStatus("OPEN");
        when(service.create(org.mockito.ArgumentMatchers.eq("EMP-001"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("PAYROLL"), org.mockito.ArgumentMatchers.anyString())).thenReturn(stored);
        SupportTicketController.CreateTicketRequest req = new SupportTicketController.CreateTicketRequest();
        req.subject = "  " + "x".repeat(SupportTicketController.SUBJECT_MAX) + "  ";
        req.category = "PAYROLL";
        req.message = "My payslip is wrong";

        ResponseEntity<ApiResponse<?>> resp = controller.create(req, principalFor("empA"));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        org.mockito.Mockito.verify(service).create("EMP-001", "x".repeat(SupportTicketController.SUBJECT_MAX), "PAYROLL", "My payslip is wrong");
    }

    @Test
    void unauthenticatedListReturnsEmpty() {
        var resp = controller.listMine(null);
        assertThat(resp.getBody().getData()).isEmpty();
    }

    @Test
    void listMineIncludesUnreadCountAndOpeningThreadMarksTicketNotificationsRead() {
        wireEmployee("empA", "EMP-001");
        com.ofps.model.SupportTicket ticket = new com.ofps.model.SupportTicket();
        ticket.setId(99L);
        ticket.setEmployeeId("EMP-001");
        ticket.setSubject("Tax query");
        ticket.setCategory("PAYROLL");
        ticket.setStatus("OPEN");
        when(service.listMine("EMP-001")).thenReturn(java.util.List.of(ticket));
        when(notificationService.unreadCountsByEntity("empA@oryfolks.com", "ticket"))
                .thenReturn(java.util.Map.of("99", 2));
        when(service.getOwned(99L, "EMP-001")).thenReturn(ticket);
        when(service.getThread(99L)).thenReturn(java.util.List.of());

        var listResp = controller.listMine(principalFor("empA"));
        assertThat(listResp.getBody().getData().get(0)).containsEntry("unreadCount", 2);

        controller.getThread(99L, principalFor("empA"));
        org.mockito.Mockito.verify(notificationService).markEntityNotificationsRead("empA@oryfolks.com", "ticket", "99");
    }
}
