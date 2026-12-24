package com.ofps.service;

import com.lowagie.text.Document;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.PayslipDispatchLog;
import com.ofps.repository.CompanyPayrollSettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipDispatchLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PayslipDispatchTest {

    private static final UUID RUN = UUID.randomUUID();

    // collaborators (recreated per builder call)
    private PayrollRunRepository runRepo;
    private PayrollRecordRepository recordRepo;
    private EmployeeRepository employeeRepo;
    private PayslipDispatchLogRepository logRepo;
    private PayslipPdfService pdfService;
    private PdfPasswordService passwordService;
    private EmailService emailService;
    private CompanyPayrollSettingsRepository settingsRepo;

    private PayslipDispatchService service(PayrollRunStatus runStatus, List<PayrollRecord> records,
                                           PdfPasswordService pwdSvc) {
        runRepo = mock(PayrollRunRepository.class);
        recordRepo = mock(PayrollRecordRepository.class);
        employeeRepo = mock(EmployeeRepository.class);
        logRepo = mock(PayslipDispatchLogRepository.class);
        pdfService = mock(PayslipPdfService.class);
        passwordService = pwdSvc;
        emailService = mock(EmailService.class);
        settingsRepo = mock(CompanyPayrollSettingsRepository.class);

        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setStatus(runStatus);
        run.setMonth("March");
        run.setYear(2026);
        when(runRepo.findById(RUN)).thenReturn(Optional.of(run));
        when(recordRepo.findByRunId(RUN)).thenReturn(records);
        when(settingsRepo.findFirstByOrderByIdAsc()).thenReturn(Optional.empty()); // default scheme PAN
        when(logRepo.save(any(PayslipDispatchLog.class))).thenAnswer(i -> i.getArgument(0));
        when(logRepo.saveAndFlush(any(PayslipDispatchLog.class))).thenAnswer(i -> i.getArgument(0));
        when(logRepo.claim(any(), anyString(), any(), any())).thenReturn(1);   // nobody else holds the row

        PayslipDispatchService svc = new PayslipDispatchService();
        ReflectionTestUtils.setField(svc, "runRepository", runRepo);
        ReflectionTestUtils.setField(svc, "recordRepository", recordRepo);
        ReflectionTestUtils.setField(svc, "employeeRepository", employeeRepo);
        ReflectionTestUtils.setField(svc, "dispatchLogRepository", logRepo);
        ReflectionTestUtils.setField(svc, "payslipPdfService", pdfService);
        ReflectionTestUtils.setField(svc, "pdfPasswordService", passwordService);
        ReflectionTestUtils.setField(svc, "emailService", emailService);
        ReflectionTestUtils.setField(svc, "payrollSettingsRepository", settingsRepo);
        return svc;
    }

    private PayrollRecord record(String empId, long id) {
        PayrollRecord r = new PayrollRecord();
        r.setEmployeeId(empId);
        r.setId(id);
        return r;
    }

    private Employee emp(String id, String email, String pan) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(id + " Name");
        e.setEmail(email);
        e.setPanNumber(pan);
        return e;
    }

    private static byte[] plainPdf() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        Document doc = new Document();
        PdfWriter.getInstance(doc, b);
        doc.open();
        doc.add(new Paragraph("Payslip"));
        doc.close();
        return b.toByteArray();
    }

    // ── Guard ───────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("dispatch of a non-locked run is rejected")
    void nonLockedRunRejected() {
        PayslipDispatchService svc = service(PayrollRunStatus.APPROVED, List.of(),
                mock(PdfPasswordService.class));
        assertThatThrownBy(() -> svc.runDispatch(RUN, false))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("PAYMENT_INITIATED");
        verify(emailService, never()).sendPayslipWithAttachment(anyString(), anyString(), anyString(), anyInt(), any(), any());
    }

    // ── Success ───────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("SENT on success; recipient is the employee's company email")
    void sentOnSuccess() throws Exception {
        PdfPasswordService pwd = mock(PdfPasswordService.class);
        when(pwd.resolvePassword(any(), any())).thenReturn("PWD");
        when(pwd.encrypt(any(), eq("PWD"))).thenReturn("ENC".getBytes());

        PayslipDispatchService svc = service(PayrollRunStatus.PAYMENT_INITIATED, List.of(record("EMP-1", 11L)), pwd);
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp("EMP-1", "emp1@oryfolks.com", "abcde1234f")));
        when(pdfService.generatePayslipPdf("EMP-1", "March", 2026)).thenReturn("PLAIN".getBytes());

        PayslipDispatchService.Result r = svc.runDispatch(RUN, false);

        assertThat(r.sent).isEqualTo(1);
        assertThat(r.failed).isZero();

        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
        verify(emailService).sendPayslipWithAttachment(to.capture(), anyString(), eq("March"), eq(2026), bytes.capture(), any());
        assertThat(to.getValue()).isEqualTo("emp1@oryfolks.com");      // company email
        assertThat(bytes.getValue()).isEqualTo("ENC".getBytes());      // encrypted payload sent

        ArgumentCaptor<PayslipDispatchLog> log = ArgumentCaptor.forClass(PayslipDispatchLog.class);
        verify(logRepo).save(log.capture());
        assertThat(log.getValue().getStatus()).isEqualTo("SENT");
        assertThat(log.getValue().getSentAt()).isNotNull();
        assertThat(log.getValue().getEmailAddress()).isEqualTo("emp1@oryfolks.com");
    }

    // ── SMTP failure → FAILED, retryable ─────────────────────────────────────────
    @Test
    @DisplayName("SMTP failure → FAILED with reason and incremented retry count")
    void smtpFailureMarksFailed() throws Exception {
        PdfPasswordService pwd = mock(PdfPasswordService.class);
        when(pwd.resolvePassword(any(), any())).thenReturn("PWD");
        when(pwd.encrypt(any(), any())).thenReturn("ENC".getBytes());

        PayslipDispatchService svc = service(PayrollRunStatus.PAYMENT_INITIATED, List.of(record("EMP-1", 11L)), pwd);
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp("EMP-1", "emp1@oryfolks.com", "ABCDE1234F")));
        when(pdfService.generatePayslipPdf("EMP-1", "March", 2026)).thenReturn("PLAIN".getBytes());
        doThrow(new RuntimeException("SMTP 535 auth failed"))
                .when(emailService).sendPayslipWithAttachment(anyString(), anyString(), anyString(), anyInt(), any(), any());

        PayslipDispatchService.Result r = svc.runDispatch(RUN, false);

        assertThat(r.failed).isEqualTo(1);
        ArgumentCaptor<PayslipDispatchLog> log = ArgumentCaptor.forClass(PayslipDispatchLog.class);
        verify(logRepo).save(log.capture());
        assertThat(log.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(log.getValue().getFailureReason()).contains("SMTP 535");
        assertThat(log.getValue().getRetryCount()).isEqualTo(1);
    }

    // ── Retry touches only FAILED; SENT is skipped ───────────────────────────────
    @Test
    @DisplayName("retry re-sends only FAILED; already-SENT is skipped")
    void retryReSendsOnlyFailed() throws Exception {
        PdfPasswordService pwd = mock(PdfPasswordService.class);
        when(pwd.resolvePassword(any(), any())).thenReturn("PWD");
        when(pwd.encrypt(any(), any())).thenReturn("ENC".getBytes());

        PayslipDispatchService svc = service(PayrollRunStatus.PAYMENT_INITIATED,
                List.of(record("EMP-1", 11L), record("EMP-2", 22L)), pwd);

        PayslipDispatchLog sent = new PayslipDispatchLog();
        sent.setStatus("SENT");
        PayslipDispatchLog failed = new PayslipDispatchLog();
        failed.setStatus("FAILED");
        failed.setRetryCount(1);
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(sent));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-2")).thenReturn(Optional.of(failed));
        when(employeeRepo.findByEmployeeId("EMP-2")).thenReturn(Optional.of(emp("EMP-2", "emp2@oryfolks.com", "ABCDE1234F")));
        when(pdfService.generatePayslipPdf("EMP-2", "March", 2026)).thenReturn("PLAIN".getBytes());

        PayslipDispatchService.Result r = svc.runDispatch(RUN, true);

        assertThat(r.sent).isEqualTo(1);     // EMP-2 retried
        assertThat(r.skipped).isEqualTo(1);  // EMP-1 already SENT
        // only EMP-2 emailed; EMP-1 (SENT) never re-sent; EMP-1's employee never even loaded
        verify(emailService, times(1)).sendPayslipWithAttachment(eq("emp2@oryfolks.com"), anyString(), anyString(), anyInt(), any(), any());
        verify(employeeRepo, never()).findByEmployeeId("EMP-1");
    }

    @Test
    @DisplayName("already-SENT employee is skipped on a normal dispatch (idempotent)")
    void alreadySentSkipped() {
        PayslipDispatchService svc = service(PayrollRunStatus.PAYMENT_INITIATED, List.of(record("EMP-1", 11L)),
                mock(PdfPasswordService.class));
        PayslipDispatchLog sent = new PayslipDispatchLog();
        sent.setStatus("SENT");
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(sent));

        PayslipDispatchService.Result r = svc.runDispatch(RUN, false);

        assertThat(r.skipped).isEqualTo(1);
        assertThat(r.sent).isZero();
        verify(emailService, never()).sendPayslipWithAttachment(anyString(), anyString(), anyString(), anyInt(), any(), any());
    }

    // ── The pay news goes with the first send of a payslip only (2026-12-10) ─────────────────────────
    private EmployeePayNews newsOn(PayslipDispatchService svc) {
        EmployeePayNews news = mock(EmployeePayNews.class);
        ReflectionTestUtils.setField(svc, "payNews", news);
        return news;
    }

    private PdfPasswordService encrypting() throws Exception {
        PdfPasswordService pwd = mock(PdfPasswordService.class);
        when(pwd.resolvePassword(any(), any())).thenReturn("PWD");
        when(pwd.encrypt(any(), any())).thenReturn("ENC".getBytes());
        return pwd;
    }

    @Test
    @DisplayName("the employee is told what changed in their pay when the payslip is first sent")
    void firstSendTellsThePayNews() throws Exception {
        PayslipDispatchService svc = service(PayrollRunStatus.PAYMENT_INITIATED, List.of(record("EMP-1", 11L)), encrypting());
        EmployeePayNews news = newsOn(svc);
        Employee e = emp("EMP-1", "emp1@oryfolks.com", "abcde1234f");
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(e));
        when(pdfService.generatePayslipPdf("EMP-1", "March", 2026)).thenReturn("PLAIN".getBytes());

        svc.runDispatch(RUN, false);

        verify(news, times(1)).announceWithPayslip(eq(e), any(PayrollRun.class));
    }

    @Test
    @DisplayName("a payslip sent again (its row claimed back to PENDING) does not repeat the pay news")
    void reSendDoesNotRepeatThePayNews() throws Exception {
        PayslipDispatchService svc = service(PayrollRunStatus.PAID, List.of(record("EMP-1", 11L)), encrypting());
        EmployeePayNews news = newsOn(svc);
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp("EMP-1", "emp1@oryfolks.com", "abcde1234f")));
        when(pdfService.generatePayslipPdf("EMP-1", "March", 2026)).thenReturn("PLAIN".getBytes());
        PayslipDispatchLog claimed = new PayslipDispatchLog();
        claimed.setStatus("PENDING");                                   // what the claim of a re-send leaves
        claimed.setSentAt(java.time.LocalDateTime.of(2026, 12, 31, 10, 0));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(claimed));

        PayslipDispatchService.Result r = svc.runDispatch(RUN, false, java.util.Set.of("EMP-1"));

        assertThat(r.sent).isEqualTo(1);
        verify(news, never()).announceWithPayslip(any(), any());
    }

    @Test
    @DisplayName("a send that fails tells nothing; the retry that succeeds does")
    void failedSendTellsNothing() throws Exception {
        PayslipDispatchService svc = service(PayrollRunStatus.PAYMENT_INITIATED, List.of(record("EMP-1", 11L)), encrypting());
        EmployeePayNews news = newsOn(svc);
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp("EMP-1", "emp1@oryfolks.com", "abcde1234f")));
        when(pdfService.generatePayslipPdf("EMP-1", "March", 2026)).thenReturn("PLAIN".getBytes());
        doThrow(new RuntimeException("SMTP down")).when(emailService)
                .sendPayslipWithAttachment(anyString(), anyString(), anyString(), anyInt(), any(), any());

        svc.runDispatch(RUN, false);
        verify(news, never()).announceWithPayslip(any(), any());

        PayslipDispatchLog failed = new PayslipDispatchLog();
        failed.setStatus("FAILED");
        failed.setRetryCount(1);
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(failed));
        doNothing().when(emailService).sendPayslipWithAttachment(anyString(), anyString(), anyString(), anyInt(), any(), any());

        svc.runDispatch(RUN, true);
        verify(news, times(1)).announceWithPayslip(any(), any());
    }

    // ── Attachment is actually password-protected ───────────────────────────────
    @Test
    @DisplayName("the emailed attachment is a password-protected PDF")
    void attachmentIsEncrypted() throws Exception {
        // REAL password service so the bytes are genuinely encrypted with the PAN.
        PayslipDispatchService svc = service(PayrollRunStatus.PAYMENT_INITIATED, List.of(record("EMP-1", 11L)),
                new PdfPasswordService());
        Employee e = emp("EMP-1", "emp1@oryfolks.com", "abcde1234f"); // PAN scheme → "ABCDE1234F"
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(e));
        byte[] plain = plainPdf();
        when(pdfService.generatePayslipPdf("EMP-1", "March", 2026)).thenReturn(plain);

        svc.runDispatch(RUN, false);

        ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
        verify(emailService).sendPayslipWithAttachment(anyString(), anyString(), anyString(), anyInt(), bytes.capture(), any());
        byte[] sentPdf = bytes.getValue();
        assertThat(sentPdf).isNotEqualTo(plain);                       // transformed (encrypted)

        // Opening WITH the resolved password works and reports the document encrypted…
        try (PDDocument ok = PDDocument.load(sentPdf, "ABCDE1234F")) {
            assertThat(ok.isEncrypted()).isTrue();
        }
        // …and opening WITHOUT a password is rejected — genuinely password-protected.
        assertThatThrownBy(() -> PDDocument.load(sentPdf))
                .isInstanceOf(InvalidPasswordException.class);
    }

    // ── HR row selection (UI-HR-PAY-003) ──────────────────────────────────────────
    @Test
    @DisplayName("a selection mails only the chosen employees, even one already SENT")
    void selectionMailsOnlyChosen() throws Exception {
        PdfPasswordService pwd = mock(PdfPasswordService.class);
        when(pwd.resolvePassword(any(), any())).thenReturn("PWD");
        when(pwd.encrypt(any(), eq("PWD"))).thenReturn("ENC".getBytes());

        PayslipDispatchService svc = service(PayrollRunStatus.PAID,
                List.of(record("EMP-1", 11L), record("EMP-2", 12L)), pwd);
        when(employeeRepo.findByEmployeeId("EMP-2")).thenReturn(Optional.of(emp("EMP-2", "emp2@oryfolks.com", "abcde1234f")));
        when(pdfService.generatePayslipPdf("EMP-2", "March", 2026)).thenReturn("PLAIN".getBytes());
        PayslipDispatchLog already = new PayslipDispatchLog();
        already.setStatus("SENT");
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-2")).thenReturn(Optional.of(already));

        PayslipDispatchService.Result r = svc.runDispatch(RUN, false, java.util.Set.of("EMP-2"));

        assertThat(r.sent).isEqualTo(1);
        verify(emailService, times(1)).sendPayslipWithAttachment(eq("emp2@oryfolks.com"), anyString(), anyString(), anyInt(), any(), any());
        verify(emailService, never()).sendPayslipWithAttachment(eq("emp1@oryfolks.com"), anyString(), anyString(), anyInt(), any(), any());
    }

    @Test
    @DisplayName("validateSelection rejects an empty selection and employees outside the run")
    void validateSelection() {
        PayslipDispatchService svc = service(PayrollRunStatus.PAID, List.of(record("EMP-1", 11L)),
                mock(PdfPasswordService.class));
        assertThatThrownBy(() -> svc.validateSelection(RUN, List.of()))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("at least one");
        assertThatThrownBy(() -> svc.validateSelection(RUN, List.of("EMP-9")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("EMP-9");
        assertThat(svc.validateSelection(RUN, List.of("EMP-1", " EMP-1 "))).containsExactly("EMP-1");
    }

    // ── queue(): who a send / retry covers, marked PENDING before the async loop ──
    private PayslipDispatchLog logOf(String empId, String status) {
        PayslipDispatchLog l = new PayslipDispatchLog();
        l.setRunId(RUN);
        l.setEmployeeId(empId);
        l.setStatus(status);
        return l;
    }

    @Test
    @DisplayName("retry with no selection queues every FAILED employee and marks them PENDING")
    void retryQueuesAllFailed() {
        PayslipDispatchService svc = service(PayrollRunStatus.PAID,
                List.of(record("EMP-1", 11L), record("EMP-2", 12L), record("EMP-3", 13L)), mock(PdfPasswordService.class));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(logOf("EMP-1", "FAILED")));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-2")).thenReturn(Optional.of(logOf("EMP-2", "SENT")));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-3")).thenReturn(Optional.of(logOf("EMP-3", "FAILED")));

        assertThat(svc.queue(RUN, null, true)).containsExactly("EMP-1", "EMP-3");

        // each claimed with one atomic UPDATE, not read-modify-write
        verify(logRepo).claim(eq(RUN), eq("EMP-1"), any(), any());
        verify(logRepo).claim(eq(RUN), eq("EMP-3"), any(), any());
        verify(logRepo, never()).claim(eq(RUN), eq("EMP-2"), any(), any());
    }

    @Test
    @DisplayName("retry of a selection queues only the selected employees that FAILED")
    void retrySelectionOnlyFailedAndSelected() {
        PayslipDispatchService svc = service(PayrollRunStatus.PAID,
                List.of(record("EMP-1", 11L), record("EMP-2", 12L), record("EMP-3", 13L)), mock(PdfPasswordService.class));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(logOf("EMP-1", "FAILED")));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-2")).thenReturn(Optional.of(logOf("EMP-2", "SENT")));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-3")).thenReturn(Optional.of(logOf("EMP-3", "FAILED")));

        assertThat(svc.queue(RUN, java.util.Set.of("EMP-3", "EMP-2"), true)).containsExactly("EMP-3");
    }

    @Test
    @DisplayName("a whole-run send skips employees already SENT; a named employee is queued even if SENT")
    void wholeRunSkipsSentNamedDoesNot() {
        PayslipDispatchService svc = service(PayrollRunStatus.PAID,
                List.of(record("EMP-1", 11L), record("EMP-2", 12L)), mock(PdfPasswordService.class));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(logOf("EMP-1", "SENT")));

        assertThat(svc.queue(RUN, null, false)).containsExactly("EMP-2");
        assertThat(svc.queue(RUN, java.util.Set.of("EMP-1"), false)).containsExactly("EMP-1");
    }

    @Test
    @DisplayName("queueing someone another send already holds is refused (409) - the lock is the database row, not memory")
    void queueWhileAnotherSendHoldsTheRowIs409() {
        PayslipDispatchService svc = service(PayrollRunStatus.PAID, List.of(record("EMP-1", 11L)), mock(PdfPasswordService.class));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(logOf("EMP-1", "PENDING")));
        when(logRepo.claim(any(), eq("EMP-1"), any(), any())).thenReturn(0);   // another node's PENDING is still fresh

        assertThatThrownBy(() -> svc.queue(RUN, java.util.Set.of("EMP-1"), false))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("already in progress");
    }

    @Test
    @DisplayName("a never-sent employee is inserted PENDING; losing the unique-index race is also a 409")
    void newRowIsInsertedAndALostInsertRaceIs409() {
        PayslipDispatchService svc = service(PayrollRunStatus.PAID, List.of(record("EMP-1", 11L)), mock(PdfPasswordService.class));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.empty());
        assertThat(svc.queue(RUN, null, false)).containsExactly("EMP-1");
        ArgumentCaptor<PayslipDispatchLog> inserted = ArgumentCaptor.forClass(PayslipDispatchLog.class);
        verify(logRepo).saveAndFlush(inserted.capture());
        assertThat(inserted.getValue().getStatus()).isEqualTo("PENDING");
        assertThat(inserted.getValue().getQueuedAt()).isNotNull();

        when(logRepo.saveAndFlush(any(PayslipDispatchLog.class)))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("uq_payslip_dispatch_run_employee"));
        assertThatThrownBy(() -> svc.queue(RUN, null, false))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("already in progress");
    }

    @Test
    @DisplayName("an aborted send turns its still-PENDING employees into FAILED so Retry works at once")
    void abortedSendReleasesPendingRows() {
        PayslipDispatchService svc = service(PayrollRunStatus.PAID, List.of(record("EMP-1", 11L)), mock(PdfPasswordService.class));
        PayslipDispatchLog pending = logOf("EMP-1", "PENDING");
        PayslipDispatchLog sent = logOf("EMP-2", "SENT");
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-1")).thenReturn(Optional.of(pending));
        when(logRepo.findByRunIdAndEmployeeId(RUN, "EMP-2")).thenReturn(Optional.of(sent));

        svc.releaseUnfinished(RUN, List.of("EMP-1", "EMP-2"), "Dispatch aborted: boom");

        assertThat(pending.getStatus()).isEqualTo("FAILED");
        assertThat(pending.getFailureReason()).contains("boom");
        assertThat(sent.getStatus()).isEqualTo("SENT");   // finished ones are never touched
    }
}
