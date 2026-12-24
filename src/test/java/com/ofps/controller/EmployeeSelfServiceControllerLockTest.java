package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.model.Payslip;
import com.ofps.repository.PayslipDownloadLogRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.security.AuthorizationService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bug found 2026-08-21 during Employee Payslips testing: unlike the sibling
 * PayslipController (already fixed/tested in PayslipControllerSelfServiceLockTest),
 * EmployeeSelfServiceController.getSinglePayslip served ANY stored snapshot — including
 * "Generated" (pre-payment) ones — with no status filter, reachable directly by any
 * employee against their own record (ownership was already correctly enforced via
 * @authz.isSelf, so this was a contract violation, not an IDOR). The ZIP/range sibling
 * endpoint has the equivalent fix covered in PayslipZipTest.
 */
class EmployeeSelfServiceControllerLockTest {

    private EmployeeSelfServiceController ctrl;
    private PayslipRepository payslipRepository;
    private PayslipDownloadLogRepository downloadLogs;
    private com.ofps.service.AuditLogService audit;
    private AuthorizationService authz;

    @BeforeEach
    void setUp() {
        payslipRepository = mock(PayslipRepository.class);
        downloadLogs = mock(PayslipDownloadLogRepository.class);
        audit = mock(com.ofps.service.AuditLogService.class);
        authz = mock(AuthorizationService.class);

        ctrl = new EmployeeSelfServiceController();
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepository);
        ReflectionTestUtils.setField(ctrl, "payslipDownloadLogRepository", downloadLogs);
        ReflectionTestUtils.setField(ctrl, "payslipPdfService", mock(com.ofps.service.PayslipPdfService.class));
        ReflectionTestUtils.setField(ctrl, "auditLogService", audit);
        ReflectionTestUtils.setField(ctrl, "authz", authz);
    }

    private Payslip slip(String status) {
        Payslip p = new Payslip();
        p.setEmployeeId("EMP-1");
        p.setMonth("March");
        p.setYear(2026);
        p.setStatus(status);
        p.setNetSalary(Money.of("50000.00"));
        return p;
    }

    @Test
    void getSinglePayslip_refusesAnEmployeeDownloadingAnUnlockedPayslip() {
        when(payslipRepository.findByEmployeeIdAndMonthAndYear("EMP-1", "March", 2026))
                .thenReturn(Optional.of(slip("Generated")));
        Authentication employeeAuth = new UsernamePasswordAuthenticationToken("employee1", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));
        when(authz.hasAnyRole(employeeAuth, "HR", "ADMIN")).thenReturn(false);

        ResponseEntity<byte[]> resp = ctrl.getSinglePayslip(
                "EMP-1", "March", 2026, mock(HttpServletRequest.class), employeeAuth);

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void getSinglePayslip_hrIsNotRestrictedToLockedPayslips() {
        when(payslipRepository.findByEmployeeIdAndMonthAndYear("EMP-1", "March", 2026))
                .thenReturn(Optional.of(slip("Generated")));
        Authentication hrAuth = new UsernamePasswordAuthenticationToken("hr1", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_HR")));
        when(authz.hasAnyRole(hrAuth, "HR", "ADMIN")).thenReturn(true);

        // payslipPdfService is a bare mock returning null bytes — the point here is only
        // that the lock-gate itself doesn't fire (i.e. we don't get 404), not the PDF content.
        ResponseEntity<byte[]> resp = ctrl.getSinglePayslip(
                "EMP-1", "March", 2026, mock(HttpServletRequest.class), hrAuth);

        assertThat(resp.getStatusCode().value()).isNotEqualTo(404);
    }

    // BUG-003: an HR/Admin download is HR's action - audited, but not written into the EMPLOYEE's own download history
    // (it showed up in their My Downloads with HR's time and no request behind it).
    @Test
    void getSinglePayslip_hrDownloadIsAuditedNotLoggedUnderTheEmployee() {
        when(payslipRepository.findByEmployeeIdAndMonthAndYear("EMP-1", "March", 2026))
                .thenReturn(Optional.of(slip("Generated")));
        Authentication hrAuth = new UsernamePasswordAuthenticationToken("hr1", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_HR")));
        when(authz.hasAnyRole(hrAuth, "HR", "ADMIN")).thenReturn(true);
        when(authz.isSelf(hrAuth, "EMP-1")).thenReturn(false);

        ctrl.getSinglePayslip("EMP-1", "March", 2026, mock(HttpServletRequest.class), hrAuth);

        org.mockito.Mockito.verify(downloadLogs, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(audit).log(org.mockito.ArgumentMatchers.eq("hr1"),
                org.mockito.ArgumentMatchers.eq("PAYSLIP_DOWNLOAD"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.contains("EMP-1 March 2026"));
    }

    @Test
    void getSinglePayslip_theEmployeesOwnDownloadIsLoggedInTheirHistory() {
        when(payslipRepository.findByEmployeeIdAndMonthAndYear("EMP-1", "March", 2026))
                .thenReturn(Optional.of(slip("Locked")));
        Authentication employeeAuth = new UsernamePasswordAuthenticationToken("employee1", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));
        when(authz.hasAnyRole(employeeAuth, "HR", "ADMIN")).thenReturn(false);
        when(authz.isSelf(employeeAuth, "EMP-1")).thenReturn(true);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getRemoteAddr()).thenReturn("10.0.0.7");

        ctrl.getSinglePayslip("EMP-1", "March", 2026, req, employeeAuth);

        org.mockito.ArgumentCaptor<com.ofps.model.PayslipDownloadLog> saved =
                org.mockito.ArgumentCaptor.forClass(com.ofps.model.PayslipDownloadLog.class);
        org.mockito.Mockito.verify(downloadLogs).save(saved.capture());
        assertThat(saved.getValue().getEmployeeId()).isEqualTo("EMP-1");
        assertThat(saved.getValue().getDownloadType()).isEqualTo("SINGLE");
        org.mockito.Mockito.verifyNoInteractions(audit);
    }
}
