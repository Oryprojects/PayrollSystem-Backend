package com.ofps.service;

import com.ofps.model.CompanyPayrollSettings;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.Month;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Emails the (change-set-6) payslip snapshots to employees, password-protected.
 *
 * Rules:
 *   • Only a LOCKED/FINALIZED run may be dispatched — numbers must be frozen first.
 *   • Each PDF is password-protected before sending (PII over email).
 *   • Recipient is the employee's company email.
 *   • Idempotent: already-SENT employees are skipped; a retry re-sends only FAILED ones.
 *
 * The heavy loop ({@link #runDispatch}) renders+encrypts+emails N payslips and is invoked
 * off the request/scheduler thread by {@code AsyncPayslipDispatcher} (single-node @Async;
 * a durable queue would be needed for multi-node/scale). Per-employee progress is written
 * to {@code payslip_dispatch_log} as it goes, which the UI polls.
 */
@Service
public class PayslipDispatchService {

    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayrollRecordRepository recordRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private PayslipDispatchLogRepository dispatchLogRepository;
    @Autowired private PayslipPdfService payslipPdfService;
    @Autowired private PdfPasswordService pdfPasswordService;
    @Autowired private EmailService emailService;
    @Autowired private CompanyPayrollSettingsRepository payrollSettingsRepository;
    @Autowired(required = false) private EmployeePayNews payNews;

    /** A PENDING claim older than this is treated as abandoned (a crash mid-send) and may be claimed again. */
    static final java.time.Duration STALE = java.time.Duration.ofMinutes(10);

    /** A run is dispatchable only once payment is initiated (numbers frozen at APPROVED). */
    public PayrollRun assertDispatchable(UUID runId) {
        PayrollRun run = runRepository.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "PayrollRun not found: " + runId));
        if (run.getStatus() != PayrollRunStatus.PAYMENT_INITIATED
                && run.getStatus() != PayrollRunStatus.PAID) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Payslips can only be dispatched once payment is initiated (PAYMENT_INITIATED/PAID). Current status: "
                            + run.getStatus());
        }
        return run;
    }

    /**
     * Decides who a send request covers, marks them PENDING (so the screen shows progress at once, before the async mail loop
     * starts) and returns their ids; the caller then hands exactly those ids to the dispatcher.
     *
     * @param selection  HR's chosen employees, or null for the whole run
     * @param onlyFailed true for a retry: keep only employees whose last attempt FAILED
     * Without a selection, employees already SENT are left alone (the idempotent rule); a named employee is always included.
     * @throws ResponseStatusException 409 if any of them is already being sent
     */
    @Transactional
    public List<String> queue(UUID runId, Set<String> selection, boolean onlyFailed) {
        boolean named = selection != null && !selection.isEmpty();
        List<String> ids = new java.util.ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime staleBefore = now.minus(STALE);

        for (PayrollRecord rec : recordRepository.findByRunId(runId)) {
            String empId = rec.getEmployeeId();
            if (named && !selection.contains(empId)) continue;
            PayslipDispatchLog log = dispatchLogRepository.findByRunIdAndEmployeeId(runId, empId).orElse(null);
            String st = log == null ? null : log.getStatus();
            if (onlyFailed && !"FAILED".equals(st)) continue;
            if (!named && !onlyFailed && "SENT".equals(st)) continue;

            // The claim is the lock. An existing row is claimed by one atomic UPDATE; a missing row is inserted, and the unique
            // (run_id, employee_id) index makes a concurrent insert fail instead of creating a second row. Either way, losing
            // the race means someone else is already sending this payslip: refuse, and the transaction rolls back every
            // claim made so far in this request.
            boolean claimed;
            if (log != null) {
                claimed = dispatchLogRepository.claim(runId, empId, now, staleBefore) == 1;
            } else {
                log = new PayslipDispatchLog();
                log.setRunId(runId);
                log.setEmployeeId(empId);
                log.setPayrollRecordId(rec.getId());
                log.setCycleId(rec.getCycleId() != null ? rec.getCycleId() : 0L);
                log.setRetryCount(0);
                log.setStatus("PENDING");
                log.setQueuedAt(now);
                try {
                    dispatchLogRepository.saveAndFlush(log);
                    claimed = true;
                } catch (org.springframework.dao.DataIntegrityViolationException e) {
                    claimed = false;
                }
            }
            if (!claimed) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A send is already in progress for " + empId + ". Wait for it to finish.");
            }
            ids.add(empId);
        }
        return ids;
    }

    /**
     * A send that dies before it reaches an employee (e.g. the run stopped being dispatchable) would leave those employees
     * PENDING until the stale window passes. Turn them into FAILED with the reason, so the screen shows it and Retry works now.
     */
    public void releaseUnfinished(UUID runId, java.util.Collection<String> employeeIds, String reason) {
        if (employeeIds == null) return;
        for (String empId : employeeIds) {
            dispatchLogRepository.findByRunIdAndEmployeeId(runId, empId).ifPresent(l -> {
                if ("PENDING".equals(l.getStatus())) {
                    l.setStatus("FAILED");
                    l.setFailureReason(reason != null && reason.length() > 1000 ? reason.substring(0, 1000) : reason);
                    dispatchLogRepository.save(l);
                }
            });
        }
    }

    public List<PayslipDispatchLog> getStatus(UUID runId) {
        return dispatchLogRepository.findByRunId(runId);
    }

    /**
     * Render → encrypt → email every employee in the run (synchronous core). Re-validates
     * the lock. When {@code retryOnly} is true, only previously-FAILED entries are retried;
     * already-SENT entries are always skipped.
     */
    public Result runDispatch(UUID runId, boolean retryOnly) {
        return runDispatch(runId, retryOnly, null);
    }

    /**
     * Checks an HR-chosen selection (BUG UI-HR-PAY-003) before anything is queued: it must be non-empty and every id must
     * have a computed record in this run. Returns the cleaned set.
     */
    public Set<String> validateSelection(UUID runId, java.util.Collection<String> employeeIds) {
        Set<String> wanted = new LinkedHashSet<>();
        if (employeeIds != null) {
            for (String id : employeeIds) if (id != null && !id.isBlank()) wanted.add(id.trim());
        }
        if (wanted.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select at least one employee.");
        }
        Set<String> inRun = new java.util.HashSet<>();
        for (PayrollRecord rec : recordRepository.findByRunId(runId)) inRun.add(rec.getEmployeeId());
        List<String> unknown = new java.util.ArrayList<>();
        for (String id : wanted) if (!inRun.contains(id)) unknown.add(id);
        if (!unknown.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Not part of this pay run: " + String.join(", ", unknown));
        }
        return wanted;
    }

    /**
     * As {@link #runDispatch(UUID, boolean)}, optionally limited to {@code onlyEmployeeIds}. A named employee is mailed
     * even if an earlier send succeeded - HR asked for that person explicitly (e.g. after fixing a wrong address). With no
     * selection the idempotent "never re-send a SENT payslip" rule still applies.
     *
     * Deliberately NOT one big @Transactional: each employee's log row is saved (and committed) as soon as that mail is done, so
     * the screen polling dispatch-status sees PENDING -> SENT/FAILED one employee at a time instead of every row flipping at the
     * very end.
     */
    public Result runDispatch(UUID runId, boolean retryOnly, Set<String> onlyEmployeeIds) {
        boolean targeted = onlyEmployeeIds != null && !onlyEmployeeIds.isEmpty();
        PayrollRun run = assertDispatchable(runId);
        String monthName = run.getMonth();
        int year = run.getYear();

        String scheme = payrollSettingsRepository.findFirstByOrderByIdAsc()
                .map(CompanyPayrollSettings::getPayslipPasswordScheme)
                .orElse("PAN");

        List<PayrollRecord> records = recordRepository.findByRunId(runId);
        int sent = 0, failed = 0, skipped = 0;

        for (PayrollRecord rec : records) {
            String empId = rec.getEmployeeId();
            if (targeted && !onlyEmployeeIds.contains(empId)) continue;
            PayslipDispatchLog log = dispatchLogRepository.findByRunIdAndEmployeeId(runId, empId).orElse(null);

            if (!targeted && log != null && "SENT".equals(log.getStatus())) {   // idempotent — never re-send
                skipped++;
                continue;
            }
            if (retryOnly && (log == null || !"FAILED".equals(log.getStatus()))) {
                continue;                                            // retry touches only FAILED
            }
            if (log == null) {
                log = new PayslipDispatchLog();
                log.setRunId(runId);
                log.setEmployeeId(empId);
                log.setPayrollRecordId(rec.getId());
                log.setCycleId(rec.getCycleId() != null ? rec.getCycleId() : 0L);
                log.setRetryCount(0);
            }

            Employee emp = employeeRepository.findByEmployeeId(empId).orElse(null);
            String companyEmail = emp != null ? emp.getEmail() : null;
            log.setEmailAddress(companyEmail);

            try {
                if (emp == null || companyEmail == null || companyEmail.isBlank()) {
                    throw new RuntimeException("No company email on file for " + empId);
                }
                byte[] pdf = payslipPdfService.generatePayslipPdf(empId, monthName, year); // snapshot
                String password = pdfPasswordService.resolvePassword(emp, scheme);
                byte[] encrypted = pdfPasswordService.encrypt(pdf, password);
                emailService.sendPayslipWithAttachment(companyEmail, emp.getName(), monthName, year,
                        encrypted, pdfPasswordService.passwordHint(emp, scheme));

                // never sent before: a re-send's claim turns a SENT row back to PENDING but leaves its sent time, so the time decides
                boolean firstTime = log.getSentAt() == null && !"SENT".equals(log.getStatus());
                log.setStatus("SENT");
                log.setSentAt(LocalDateTime.now());
                log.setFailureReason(null);
                sent++;
                // the employee hears about a raise, bonus, allowance or arrears with the payslip that pays it (2026-12-10)
                if (firstTime && payNews != null) payNews.announceWithPayslip(emp, run);
            } catch (Exception ex) {
                log.setStatus("FAILED");
                String msg = ex.getMessage();
                log.setFailureReason(msg != null && msg.length() > 1000 ? msg.substring(0, 1000) : msg);
                log.setRetryCount((log.getRetryCount() != null ? log.getRetryCount() : 0) + 1);
                failed++;
            }
            dispatchLogRepository.save(log);
        }

        Result r = new Result();
        r.runId = runId;
        r.total = records.size();
        r.sent = sent;
        r.failed = failed;
        r.skipped = skipped;
        return r;
    }

    /** Lightweight summary of a dispatch pass. */
    public static class Result {
        public UUID runId;
        public int total;
        public int sent;
        public int failed;
        public int skipped;
    }
}
