package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.model.Employee;
import com.ofps.model.EmployeeDocument;
import com.ofps.repository.EmployeeRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.ApprovalHistoryService;
import com.ofps.service.EmployeeDocumentService;
import com.ofps.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HrEmployeeDocumentControllerTest {

    private HrEmployeeDocumentController controller;
    private EmployeeDocumentService employeeDocumentService;
    private EmployeeRepository employeeRepository;
    private ApprovalHistoryService approvalHistoryService;
    private NotificationService notificationService;
    private AuthorizationService authz;

    @BeforeEach
    void setUp() {
        controller = new HrEmployeeDocumentController();
        employeeDocumentService = mock(EmployeeDocumentService.class);
        employeeRepository = mock(EmployeeRepository.class);
        approvalHistoryService = mock(ApprovalHistoryService.class);
        notificationService = mock(NotificationService.class);
        authz = mock(AuthorizationService.class);

        ReflectionTestUtils.setField(controller, "employeeDocumentService", employeeDocumentService);
        ReflectionTestUtils.setField(controller, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(controller, "approvalHistoryService", approvalHistoryService);
        ReflectionTestUtils.setField(controller, "notificationService", notificationService);
        ReflectionTestUtils.setField(controller, "authz", authz);
    }

    private Principal principalFor(String username) {
        return () -> username;
    }

    private EmployeeDocument doc() {
        EmployeeDocument d = new EmployeeDocument();
        d.setId(1L);
        d.setEmployeeId("EMP-001");
        d.setDocumentType("PAN_CARD");
        d.setOriginalFilename("pan.pdf");
        d.setStatus("SUBMITTED");
        return d;
    }

    @Test
    void approveRecordsApprovalHistoryAndNotifies() {
        EmployeeDocument approved = doc();
        approved.setStatus("APPROVED");
        when(employeeDocumentService.approve(1L, "hr1", "ok")).thenReturn(approved);
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-001");
        emp.setName("Jane Doe");
        when(employeeRepository.findByEmployeeId("EMP-001")).thenReturn(Optional.of(emp));
        Authentication auth = mock(Authentication.class);
        when(authz.primaryRole(auth)).thenReturn("HR");

        HrEmployeeDocumentController.ReviewRequest req = new HrEmployeeDocumentController.ReviewRequest();
        req.note = "ok";

        ResponseEntity<ApiResponse<?>> resp = controller.approve(1L, req, principalFor("hr1"), auth);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(approvalHistoryService).record(
                eq(Domain.EMPLOYEE_DOCUMENT), eq("1"), anyString(),
                eq("EMP-001"), eq("Jane Doe"),
                eq(Decision.APPROVED), eq("ok"), anyString(),
                eq("hr1"), eq("HR"));
        verify(notificationService).notify(eq("EMP-001"), any(), anyString(), anyString(), eq("success"), eq("1"));
    }

    @Test
    void rejectRequiresReasonAtServiceLevel() {
        when(employeeDocumentService.reject(1L, "hr1", null))
                .thenThrow(new IllegalStateException("reason required"));

        HrEmployeeDocumentController.ReviewRequest req = new HrEmployeeDocumentController.ReviewRequest();
        Authentication auth = mock(Authentication.class);

        ResponseEntity<ApiResponse<?>> resp = controller.reject(1L, req, principalFor("hr1"), auth);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(approvalHistoryService);
    }

    @Test
    void downloadReturns404WhenDocumentMissing() throws Exception {
        when(employeeDocumentService.getAny(99L)).thenThrow(new IllegalArgumentException("Document not found"));

        ResponseEntity<byte[]> resp = controller.download(99L);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
