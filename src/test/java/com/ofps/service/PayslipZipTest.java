package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.controller.EmployeeSelfServiceController;
import com.ofps.model.Payslip;
import com.ofps.model.PayslipDownloadLog;
import com.ofps.repository.PayslipDownloadLogRepository;
import com.ofps.repository.PayslipRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ESS payslip ZIP download: the bundle contains only the requesting employee's stored
 * payslips in range (right count, months with no snapshot skipped), and the range
 * download is recorded in payslip_download_log.
 */
class PayslipZipTest {

    private Payslip slip(String empId, String month, int year) {
        return slip(empId, month, year, "Locked");
    }

    private Payslip slip(String empId, String month, int year, String status) {
        Payslip p = new Payslip();
        p.setEmployeeId(empId);
        p.setMonth(month);
        p.setYear(year);
        p.setStatus(status);
        p.setNetSalary(Money.of("50000.00"));
        return p;
    }

    @Test
    @DisplayName("ZIP contains only the employee's stored payslips in range; missing months skipped")
    void zip_onlyOwnPayslips_correctCount() throws Exception {
        PayslipRepository payslipRepo = mock(PayslipRepository.class);
        PayslipPdfService pdf = mock(PayslipPdfService.class);

        // EMP-1 has Mar & Apr 2026; Feb 2026 missing → skipped
        when(payslipRepo.findByEmployeeIdAndMonthAndYear("EMP-1", "February", 2026)).thenReturn(Optional.empty());
        when(payslipRepo.findByEmployeeIdAndMonthAndYear("EMP-1", "March", 2026))
                .thenReturn(Optional.of(slip("EMP-1", "March", 2026)));
        when(payslipRepo.findByEmployeeIdAndMonthAndYear("EMP-1", "April", 2026))
                .thenReturn(Optional.of(slip("EMP-1", "April", 2026)));
        when(pdf.generatePayslipPdf("EMP-1", "March", 2026)).thenReturn("PDF-MAR".getBytes());
        when(pdf.generatePayslipPdf("EMP-1", "April", 2026)).thenReturn("PDF-APR".getBytes());

        PayslipZipService svc = new PayslipZipService();
        ReflectionTestUtils.setField(svc, "payslipRepository", payslipRepo);
        ReflectionTestUtils.setField(svc, "payslipPdfService", pdf);

        PayslipZipService.ZipResult result =
                svc.buildZip("EMP-1", YearMonth.of(2026, 2), YearMonth.of(2026, 4), true);

        assertThat(result.getCount()).isEqualTo(2);                  // Feb skipped
        assertThat(result.getMonths()).containsExactly("March 2026", "April 2026");

        List<String> entries = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(result.getBytes()))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) entries.add(e.getName());
        }
        assertThat(entries).containsExactlyInAnyOrder(
                "Payslip_EMP-1_March_2026.pdf", "Payslip_EMP-1_April_2026.pdf");

        // Never rendered the skipped (missing) month; scoped to EMP-1 only.
        verify(pdf, never()).generatePayslipPdf(eq("EMP-1"), eq("February"), eq(2026));
    }

    @Test
    @DisplayName("lockedOnly=true excludes a Generated (pre-payment) payslip; lockedOnly=false (HR/ADMIN) includes it")
    void zip_lockedOnlyFlag_gatesUnlockedPayslips() throws Exception {
        PayslipRepository payslipRepo = mock(PayslipRepository.class);
        PayslipPdfService pdf = mock(PayslipPdfService.class);

        when(payslipRepo.findByEmployeeIdAndMonthAndYear("EMP-1", "March", 2026))
                .thenReturn(Optional.of(slip("EMP-1", "March", 2026, "Generated")));
        when(pdf.generatePayslipPdf("EMP-1", "March", 2026)).thenReturn("PDF-MAR".getBytes());

        PayslipZipService svc = new PayslipZipService();
        ReflectionTestUtils.setField(svc, "payslipRepository", payslipRepo);
        ReflectionTestUtils.setField(svc, "payslipPdfService", pdf);

        PayslipZipService.ZipResult selfService =
                svc.buildZip("EMP-1", YearMonth.of(2026, 3), YearMonth.of(2026, 3), true);
        assertThat(selfService.getCount()).isEqualTo(0);

        PayslipZipService.ZipResult hrPreview =
                svc.buildZip("EMP-1", YearMonth.of(2026, 3), YearMonth.of(2026, 3), false);
        assertThat(hrPreview.getCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("ESS range download delegates to the ZIP service and is logged")
    void essRange_delegatesAndLogs() throws Exception {
        PayslipZipService zipService = mock(PayslipZipService.class);
        PayslipDownloadLogRepository logRepo = mock(PayslipDownloadLogRepository.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("1.2.3.4");
        when(zipService.buildZip(eq("EMP-1"), any(), any(), eq(true)))
                .thenReturn(new PayslipZipService.ZipResult("ZIPBYTES".getBytes(), 2, List.of("March 2026", "April 2026")));

        com.ofps.security.AuthorizationService authz = mock(com.ofps.security.AuthorizationService.class);
        Authentication employeeAuth = new UsernamePasswordAuthenticationToken("employee1", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));
        when(authz.hasAnyRole(employeeAuth, "HR", "ADMIN")).thenReturn(false);
        when(authz.isSelf(employeeAuth, "EMP-1")).thenReturn(true);       // EMP-1 is the employee asking for their own payslips

        EmployeeSelfServiceController controller = new EmployeeSelfServiceController();
        ReflectionTestUtils.setField(controller, "payslipZipService", zipService);
        ReflectionTestUtils.setField(controller, "payslipDownloadLogRepository", logRepo);
        ReflectionTestUtils.setField(controller, "authz", authz);

        ResponseEntity<byte[]> resp = controller.getPayslipsByRange("EMP-1", "2026-02", "2026-04", request, employeeAuth);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody()).isEqualTo("ZIPBYTES".getBytes());
        assertThat(resp.getHeaders().getFirst("X-Payslip-Count")).isEqualTo("2");

        // download recorded (requirement 6 history), scoped to EMP-1, type RANGE
        org.mockito.ArgumentCaptor<PayslipDownloadLog> cap =
                org.mockito.ArgumentCaptor.forClass(PayslipDownloadLog.class);
        verify(logRepo, times(1)).save(cap.capture());
        assertThat(cap.getValue().getEmployeeId()).isEqualTo("EMP-1");
        assertThat(cap.getValue().getDownloadType()).isEqualTo("RANGE");
        verify(zipService, times(1)).buildZip(eq("EMP-1"), any(), any(), eq(true));
    }

    @Test
    @DisplayName("an HR/Admin range download is audited but NOT written into the employee's own download history (BUG-003)")
    void essRange_hrDownloadIsAuditedNotLoggedUnderTheEmployee() throws Exception {
        PayslipZipService zipService = mock(PayslipZipService.class);
        PayslipDownloadLogRepository logRepo = mock(PayslipDownloadLogRepository.class);
        AuditLogService audit = mock(AuditLogService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(zipService.buildZip(eq("EMP-1"), any(), any(), eq(false)))
                .thenReturn(new PayslipZipService.ZipResult("ZIPBYTES".getBytes(), 1, List.of("March 2026")));

        com.ofps.security.AuthorizationService authz = mock(com.ofps.security.AuthorizationService.class);
        Authentication hrAuth = new UsernamePasswordAuthenticationToken("hr.priya", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_HR")));
        when(authz.hasAnyRole(hrAuth, "HR", "ADMIN")).thenReturn(true);
        when(authz.isSelf(hrAuth, "EMP-1")).thenReturn(false);

        EmployeeSelfServiceController controller = new EmployeeSelfServiceController();
        ReflectionTestUtils.setField(controller, "payslipZipService", zipService);
        ReflectionTestUtils.setField(controller, "payslipDownloadLogRepository", logRepo);
        ReflectionTestUtils.setField(controller, "auditLogService", audit);
        ReflectionTestUtils.setField(controller, "authz", authz);

        ResponseEntity<byte[]> resp = controller.getPayslipsByRange("EMP-1", "2026-02", "2026-04", request, hrAuth);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(logRepo, never()).save(any(PayslipDownloadLog.class));
        verify(audit).log(eq("hr.priya"), eq("PAYSLIP_DOWNLOAD"), eq("PAYROLL"), any());
    }
}
