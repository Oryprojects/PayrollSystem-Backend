package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayslipDownloadLog;
import com.ofps.model.User;
import com.ofps.repository.CompanyPayrollSettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipDownloadLogRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.AuditLogService;
import com.ofps.service.EmailService;
import com.ofps.service.PayslipPdfService;
import com.ofps.service.PdfPasswordService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BUG-003 (reopened): "Time is mismatching between the request details and My
 * Download History."
 *
 * Root cause found on a real run: the employee's download history was every row
 * stored under their id, and HR/Admin
 * actions are stored under the employee's id too - an HR preview of the payslip
 * PDF (the payroll "Paid" step) and an HR
 * bulk send (purpose hr_bulk_send). They showed up at the top of the employee's
 * My Downloads with HR's time and no
 * request behind them, so the employee compared their own request with the
 * wrong row.
 */
class PayslipDownloadHistoryTest {

    private PayslipController ctrl;
    private PayslipDownloadLogRepository logRepo;
    private PayslipRepository payslipRepository;
    private PayslipPdfService pdfService;
    private AuditLogService audit;
    private AuthorizationService authz;
    private EmailService emailService;

    private final Principal asha = () -> "asha";
    private final Authentication ashaAuth = new UsernamePasswordAuthenticationToken("asha", "pw",
            List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));
    private final Authentication hrAuth = new UsernamePasswordAuthenticationToken("hr.priya", "pw",
            List.of(new SimpleGrantedAuthority("ROLE_HR")));

    @BeforeEach
    void setUp() throws Exception {
        logRepo = mock(PayslipDownloadLogRepository.class);
        payslipRepository = mock(PayslipRepository.class);
        pdfService = mock(PayslipPdfService.class);
        audit = mock(AuditLogService.class);
        authz = mock(AuthorizationService.class);
        emailService = mock(EmailService.class);
        EmployeeRepository employeeRepository = mock(EmployeeRepository.class);
        UserRepository userRepository = mock(UserRepository.class);
        PdfPasswordService pdfPasswordService = mock(PdfPasswordService.class);
        CompanyPayrollSettingsRepository settings = mock(CompanyPayrollSettingsRepository.class);

        ctrl = new PayslipController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(ctrl, "userRepository", userRepository);
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepository);
        ReflectionTestUtils.setField(ctrl, "payslipPdfService", pdfService);
        ReflectionTestUtils.setField(ctrl, "downloadLogRepository", logRepo);
        ReflectionTestUtils.setField(ctrl, "emailService", emailService);
        ReflectionTestUtils.setField(ctrl, "auditLogService", audit);
        ReflectionTestUtils.setField(ctrl, "pdfPasswordService", pdfPasswordService);
        ReflectionTestUtils.setField(ctrl, "payrollSettingsRepository", settings);
        ReflectionTestUtils.setField(ctrl, "authz", authz);

        User user = new User();
        user.setUsername("asha");
        user.setEmail("asha@oryfolks.com");
        when(userRepository.findByUsername("asha")).thenReturn(Optional.of(user));
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-1");
        emp.setName("Asha");
        when(employeeRepository.findByEmail("asha@oryfolks.com")).thenReturn(Optional.of(emp));

        Payslip locked = new Payslip();
        locked.setEmployeeId("EMP-1");
        locked.setStatus("Locked");
        when(payslipRepository.findByEmployeeIdAndMonthAndYear("EMP-1", "September", 2026))
                .thenReturn(Optional.of(locked));
        when(pdfService.generatePayslipPdf("EMP-1", "September", 2026)).thenReturn(new byte[] { 1, 2, 3 });
        when(settings.findFirstByOrderByIdAsc()).thenReturn(Optional.empty());
        when(pdfPasswordService.encrypt(any(), any())).thenReturn(new byte[] { 9, 9 });
        when(logRepo.save(any(PayslipDownloadLog.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static PayslipDownloadLog row(long id, String type, String purpose, LocalDateTime at) {
        return PayslipDownloadLog.builder().id(id).employeeId("EMP-1").downloadedMonth("September").downloadedYear(2026)
                .downloadType(type).purpose(purpose).downloadedAt(at).emailCopySent("EMAIL".equals(type)).build();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> historyRows() {
        Map<String, Object> body = (Map<String, Object>) ctrl.getDownloadHistory(asha).getBody();
        assertThat(body).containsKey("downloads");
        return (List<Map<String, Object>>) body.get("downloads");
    }

    // ── The reader: My Downloads is the employee's own requests
    // ──────────────────────────────────────────────

    @Test
    @DisplayName("isOwnRequest: only an email the employee asked for is theirs - not an HR bulk send, not a PDF preview")
    void isOwnRequest() {
        LocalDateTime t = LocalDateTime.of(2026, 10, 8, 11, 23, 56);
        assertThat(PayslipController.isOwnRequest(row(1, "EMAIL", "bank_loan", t))).isTrue();
        assertThat(PayslipController.isOwnRequest(row(2, "EMAIL", "personal", t))).isTrue();
        assertThat(PayslipController.isOwnRequest(row(3, "EMAIL", "hr_bulk_send", t))).isFalse();
        assertThat(PayslipController.isOwnRequest(row(4, "SINGLE", null, t))).isFalse();
        assertThat(PayslipController.isOwnRequest(row(5, "RANGE", null, t))).isFalse();
        assertThat(PayslipController.isOwnRequest(row(6, null, null, t))).isFalse();
    }

    @Test
    @DisplayName("My Downloads lists the employee's own requests only, newest first; HR's bulk send and PDF preview are not in it")
    void history_leavesOutWhatHrDidUnderTheEmployeesId() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDateTime mine = LocalDateTime.of(2026, 10, 8, 16, 53, 56, 499_280_000);
        when(logRepo.findByEmployeeIdOrderByDownloadedAtDesc("EMP-1")).thenReturn(List.of(
                row(9, "SINGLE", null, mine.plusMinutes(3)), // HR opened the PDF three minutes later
                row(8, "EMAIL", "bank_loan", mine), // the employee's own request
                row(7, "EMAIL", "hr_bulk_send", mine.minusMinutes(20)), // HR's bulk send before it
                row(6, "EMAIL", "visa", mine.minusDays(2)))); // an earlier request of theirs

        List<Map<String, Object>> rows = historyRows();

        assertThat(rows).extracting(r -> r.get("id")).containsExactly(8L, 6L);
        assertThat(rows.get(0).get("downloadedAt")).isEqualTo(mine.atZone(zone).toInstant().toString());
        assertThat((String) rows.get(0).get("downloadedAt")).endsWith("Z");
        assertThat(rows.get(0).get("purpose")).isEqualTo("bank_loan");
        assertThat(rows.get(0).get("emailCopySent")).isEqualTo(true);
    }

    @Test
    @DisplayName("requestPayslipByEmail works with omitted body and uppercase month name")
    void emailRequest_allowsNullBodyAndUppercaseMonth() throws Exception {
        Payslip aug = new Payslip();
        aug.setEmployeeId("EMP-1");
        aug.setStatus("Locked");
        when(payslipRepository.findByEmployeeIdAndMonthIgnoreCaseAndYear("EMP-1", "AUGUST", 2026))
                .thenReturn(Optional.of(aug));
        when(pdfService.generatePayslipPdf("EMP-1", "AUGUST", 2026)).thenReturn(new byte[] { 1, 2, 3 });

        ResponseEntity<Map<String, Object>> resp = ctrl.requestPayslipByEmail(
                "EMP-1", "AUGUST", 2026, null, asha, mock(HttpServletRequest.class));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        ArgumentCaptor<PayslipDownloadLog> saved = ArgumentCaptor.forClass(PayslipDownloadLog.class);
        verify(logRepo).save(saved.capture());
        assertThat(saved.getValue().getPurpose()).isEqualTo("personal");
    }

    // ── The writers
    // ──────────────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("an HR/Admin preview of the payslip PDF is audited but NOT written into the employee's download history")
    void hrPreview_isNotLoggedUnderTheEmployee() {
        when(authz.hasAnyRole(hrAuth, "HR", "ADMIN")).thenReturn(true);
        when(authz.isSelf(hrAuth, "EMP-1")).thenReturn(false);
        Principal hr = () -> "hr.priya";

        ResponseEntity<byte[]> resp = ctrl.getPayslipPdf("EMP-1", "September", 2026, hr, hrAuth,
                mock(HttpServletRequest.class));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(logRepo, never()).save(any(PayslipDownloadLog.class));
        verify(audit).log(anyString(), org.mockito.ArgumentMatchers.eq("PAYSLIP_DOWNLOAD"), anyString(), anyString());
    }

    @Test
    @DisplayName("the employee's own PDF download is still written into their history")
    void ownDownload_isLogged() {
        when(authz.hasAnyRole(ashaAuth, "HR", "ADMIN")).thenReturn(false);
        when(authz.isSelf(ashaAuth, "EMP-1")).thenReturn(true);

        ctrl.getPayslipPdf("EMP-1", "September", 2026, asha, ashaAuth, mock(HttpServletRequest.class));

        ArgumentCaptor<PayslipDownloadLog> saved = ArgumentCaptor.forClass(PayslipDownloadLog.class);
        verify(logRepo).save(saved.capture());
        assertThat(saved.getValue().getEmployeeId()).isEqualTo("EMP-1");
        assertThat(saved.getValue().getDownloadType()).isEqualTo("SINGLE");
    }

    @Test
    @DisplayName("the success response and the stored history row carry the SAME instant, to the microsecond")
    @SuppressWarnings("unchecked")
    void emailRequest_responseAndRowAreOneInstant() {
        ResponseEntity<Map<String, Object>> resp = ctrl.requestPayslipByEmail("EMP-1", "September", 2026,
                Map.of("purpose", "bank_loan"), asha, mock(HttpServletRequest.class));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        ArgumentCaptor<PayslipDownloadLog> saved = ArgumentCaptor.forClass(PayslipDownloadLog.class);
        verify(logRepo).save(saved.capture());
        PayslipDownloadLog row = saved.getValue();
        assertThat(row.getDownloadType()).isEqualTo("EMAIL");
        assertThat(row.getPurpose()).isEqualTo("bank_loan");
        assertThat(row.getEmailCopySent()).isTrue();

        String shownOnTheSuccessScreen = (String) resp.getBody().get("sentAt");
        String shownInMyDownloads = PayslipController.toInstantString(row.getDownloadedAt(), ZoneId.systemDefault());
        assertThat(shownOnTheSuccessScreen).isEqualTo(shownInMyDownloads);
        // microsecond precision: what the database keeps, so a re-read can never differ
        // from this response
        assertThat(row.getDownloadedAt().getNano() % 1000).isZero();
        assertThat(Instant.parse(shownOnTheSuccessScreen)).isNotNull();
    }

    @Test
    @DisplayName("the time is taken before the hand-off to SMTP, so a slow mail server cannot push it past the mail's own time")
    void emailRequest_timeIsStampedBeforeTheSend() {
        LocalDateTime[] sendStarted = new LocalDateTime[1];
        LocalDateTime[] sendReturned = new LocalDateTime[1];
        org.mockito.Mockito.doAnswer(inv -> {
            sendStarted[0] = LocalDateTime.now();
            Thread.sleep(150);
            sendReturned[0] = LocalDateTime.now();
            return null;
        }).when(emailService).sendPayslipWithAttachment(anyString(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt(),
                any(byte[].class), any());

        ctrl.requestPayslipByEmail("EMP-1", "September", 2026, Map.of("purpose", "visa"), asha,
                mock(HttpServletRequest.class));

        ArgumentCaptor<PayslipDownloadLog> saved = ArgumentCaptor.forClass(PayslipDownloadLog.class);
        verify(logRepo).save(saved.capture());
        LocalDateTime recorded = saved.getValue().getDownloadedAt();
        assertThat(recorded).isBeforeOrEqualTo(sendStarted[0]);
        assertThat(recorded).isBefore(sendReturned[0].minus(java.time.Duration.ofMillis(100)));
    }

    @Test
    @DisplayName("if the history row cannot be saved the employee still gets their success response (and the failure is logged)")
    void emailRequest_historySaveFailure_doesNotFailTheRequest() {
        when(logRepo.save(any(PayslipDownloadLog.class))).thenThrow(new RuntimeException("db down"));

        ResponseEntity<Map<String, Object>> resp = ctrl.requestPayslipByEmail("EMP-1", "September", 2026,
                Map.of("purpose", "visa"), asha, mock(HttpServletRequest.class));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody()).containsEntry("success", true);
    }
}
