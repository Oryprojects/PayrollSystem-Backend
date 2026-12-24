package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.model.Employee;
import com.ofps.model.InvestmentProofDocument;
import com.ofps.repository.EmployeeRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.ApprovalHistoryService;
import com.ofps.service.InvestmentProofService;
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

/**
 * HR-side approve/reject wiring: pins that a decision (a) requires SUBMITTED status
 * (delegated to the service, which this test doesn't re-prove), (b) always writes to
 * approval_history with the INVESTMENT_PROOF domain, and (c) always notifies the
 * employee — matching the pattern StaffSupportTicketController already established.
 */
class HrInvestmentProofControllerTest {

    private HrInvestmentProofController controller;
    private InvestmentProofService investmentProofService;
    private EmployeeRepository employeeRepository;
    private ApprovalHistoryService approvalHistoryService;
    private NotificationService notificationService;
    private AuthorizationService authz;

    @BeforeEach
    void setUp() {
        controller = new HrInvestmentProofController();
        investmentProofService = mock(InvestmentProofService.class);
        employeeRepository = mock(EmployeeRepository.class);
        approvalHistoryService = mock(ApprovalHistoryService.class);
        notificationService = mock(NotificationService.class);
        authz = mock(AuthorizationService.class);

        ReflectionTestUtils.setField(controller, "investmentProofService", investmentProofService);
        ReflectionTestUtils.setField(controller, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(controller, "approvalHistoryService", approvalHistoryService);
        ReflectionTestUtils.setField(controller, "notificationService", notificationService);
        ReflectionTestUtils.setField(controller, "authz", authz);
    }

    private Principal principalFor(String username) {
        return () -> username;
    }

    private InvestmentProofDocument doc() {
        InvestmentProofDocument d = new InvestmentProofDocument();
        d.setId(1L);
        d.setEmployeeId("EMP-001");
        d.setFinancialYear("2025-26");
        d.setSection("80C");
        d.setOriginalFilename("proof.pdf");
        d.setStatus("SUBMITTED");
        return d;
    }

    @Test
    void approveRecordsApprovalHistoryAndNotifies() {
        InvestmentProofDocument approved = doc();
        approved.setStatus("APPROVED");
        when(investmentProofService.approve(1L, "hr1", "looks good")).thenReturn(approved);
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-001");
        emp.setName("Jane Doe");
        when(employeeRepository.findByEmployeeId("EMP-001")).thenReturn(Optional.of(emp));
        Authentication auth = mock(Authentication.class);
        when(authz.primaryRole(auth)).thenReturn("HR");

        HrInvestmentProofController.ReviewRequest req = new HrInvestmentProofController.ReviewRequest();
        req.note = "looks good";

        ResponseEntity<ApiResponse<?>> resp = controller.approve(1L, req, principalFor("hr1"), auth);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(approvalHistoryService).record(
                eq(Domain.INVESTMENT_PROOF), eq("1"), anyString(),
                eq("EMP-001"), eq("Jane Doe"),
                eq(Decision.APPROVED), eq("looks good"), anyString(),
                eq("hr1"), eq("HR"));
        verify(notificationService).notify(eq("EMP-001"), any(), anyString(), anyString(), eq("success"), eq("1"));
    }

    @Test
    void rejectRequiresReasonAtServiceLevel() {
        when(investmentProofService.reject(1L, "hr1", null))
                .thenThrow(new IllegalStateException("reason required"));

        HrInvestmentProofController.ReviewRequest req = new HrInvestmentProofController.ReviewRequest();
        Authentication auth = mock(Authentication.class);

        ResponseEntity<ApiResponse<?>> resp = controller.reject(1L, req, principalFor("hr1"), auth);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(approvalHistoryService);
    }

    @Test
    void rejectRecordsApprovalHistoryAndNotifies() {
        InvestmentProofDocument rejected = doc();
        rejected.setStatus("REJECTED");
        when(investmentProofService.reject(1L, "hr1", "blurry scan")).thenReturn(rejected);
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-001");
        emp.setName("Jane Doe");
        when(employeeRepository.findByEmployeeId("EMP-001")).thenReturn(Optional.of(emp));
        Authentication auth = mock(Authentication.class);
        when(authz.primaryRole(auth)).thenReturn("HR");

        HrInvestmentProofController.ReviewRequest req = new HrInvestmentProofController.ReviewRequest();
        req.reason = "blurry scan";

        ResponseEntity<ApiResponse<?>> resp = controller.reject(1L, req, principalFor("hr1"), auth);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(approvalHistoryService).record(
                eq(Domain.INVESTMENT_PROOF), eq("1"), anyString(),
                eq("EMP-001"), eq("Jane Doe"),
                eq(Decision.REJECTED), eq("blurry scan"), anyString(),
                eq("hr1"), eq("HR"));
        verify(notificationService).notify(eq("EMP-001"), any(), anyString(), anyString(), eq("warning"), eq("1"));
    }

    @Test
    void downloadReturns404WhenDocumentMissing() throws Exception {
        when(investmentProofService.getAny(99L)).thenThrow(new IllegalArgumentException("Document not found"));

        ResponseEntity<byte[]> resp = controller.download(99L);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
