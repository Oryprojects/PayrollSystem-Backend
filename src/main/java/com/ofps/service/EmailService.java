package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.model.EmailOutbox;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmailOutboxRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import jakarta.mail.internet.MimeMessage;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Properties;

@Service
public class EmailService {

    // ── Spring-auto-configured sender (reads application.properties at startup)
    @Autowired
    private JavaMailSender fallbackMailSender;

    /** Public URL of the employee portal, used in email bodies. MUST be set to the
     *  real domain in production (app.frontend.url) — otherwise emails would point
     *  users at a developer's localhost. */
    @org.springframework.beans.factory.annotation.Value("${app.frontend.url:http://localhost:5174}")
    private String frontendUrl;

    public String getFrontendUrl() {
        return frontendUrl;
    }

    @Autowired
    private CompanySettingsRepository settingsRepository;

    @Autowired
    private EmailOutboxRepository outboxRepository;

    @Autowired
    private EmailTemplateService templateService;

    /** The wording an Admin may change in Settings → E-mails. */
    @Autowired
    private AutomatedEmails automated;

    // ─────────────────────────────────────────────────────────────────────────
    // buildSender()
    //
    // Reads SMTP config from company_settings table at call-time.
    // This means any change saved via Settings → Email & SMTP takes effect
    // on the NEXT email send, without a server restart.
    //
    // Falls back to the Spring-injected sender (application.properties)
    // if the DB has no SMTP host or username configured.
    // ─────────────────────────────────────────────────────────────────────────
    /** Minimal SMTP connection config — used both for the DB-saved settings (buildSender)
     *  and for ad-hoc overrides (the test-email path; see RC-11 / QA bug SET-007).
     *  Package-private (not private) so SmtpConfigurationTest, in the same package, can
     *  inspect resolveOverrideConfig()'s result directly. */
    record SmtpConfig(String host, Integer port, String username, String password) {}

    private JavaMailSender buildSender() {
        try {
            CompanySettings cfg = settingsRepository.findFirstByOrderByIdDesc().orElse(null);

            boolean dbConfigured = cfg != null
                    && cfg.getSmtpHost() != null && !cfg.getSmtpHost().isBlank()
                    && cfg.getSmtpUsername() != null && !cfg.getSmtpUsername().isBlank()
                    && cfg.getSmtpPassword() != null && !cfg.getSmtpPassword().isBlank();

            if (!dbConfigured) {
                System.out.println("[EmailService] DB SMTP not configured — using application.properties fallback");
                return fallbackMailSender;
            }

            JavaMailSenderImpl sender = buildSenderFrom(new SmtpConfig(
                    cfg.getSmtpHost(), cfg.getSmtpPort(), cfg.getSmtpUsername(), cfg.getSmtpPassword()));

            System.out.println("[EmailService] Using DB SMTP: " + sender.getHost()
                    + ":" + sender.getPort() + " user=" + sender.getUsername());
            return sender;

        } catch (Exception e) {
            System.err.println("[EmailService] buildSender failed — using fallback: " + e.getMessage());
            return fallbackMailSender;
        }
    }

    /** Pure sender construction — same STARTTLS/SSL/timeout rules regardless of where
     *  the config came from (DB-saved, via {@link #buildSender()}, or an ad-hoc
     *  override, via the test-email path). Extracted so there is exactly one place
     *  that decides port-465-means-SSL vs STARTTLS (QA bug SET-007). */
    private JavaMailSenderImpl buildSenderFrom(SmtpConfig cfg) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(cfg.host().trim());
        int port = cfg.port() != null ? cfg.port() : 587;
        sender.setPort(port);
        sender.setUsername(cfg.username().trim());
        sender.setPassword(cfg.password().trim());

        Properties props = sender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", "true");
        if (port == 465) {
            // Port 465 is implicit SSL (SMTPS) — STARTTLS on it can never
            // complete a handshake ("Connection Failed", QA bug SET-007).
            props.put("mail.smtp.ssl.enable", "true");
        } else {
            props.put("mail.smtp.starttls.enable", "true");
            props.put("mail.smtp.starttls.required", "true");
        }
        // Fail fast instead of hanging when the host/port is unreachable.
        props.put("mail.smtp.connectiontimeout", "10000");
        props.put("mail.smtp.timeout", "10000");
        props.put("mail.smtp.writetimeout", "10000");
        props.put("mail.debug", "false");
        return sender;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // fromAddress() — reads from DB, falls back to application.properties value
    // ─────────────────────────────────────────────────────────────────────────
    private String fromAddress() {
        try {
            CompanySettings cfg = settingsRepository.findFirstByOrderByIdDesc().orElse(null);
            if (cfg != null && cfg.getFromEmail() != null && !cfg.getFromEmail().isBlank()) {
                return cfg.getFromEmail().trim();
            }
        } catch (Exception ignored) {}
        return "noreply@oryfolks.com";
    }

    // ─── Brand logo (inline image) ───────────────────────────────────────────

    static final String LOGO_CID = "brandLogo";
    static final String LOGO_ASSET = "company_logo_final.png";

    /** Attaches the brand logo as an inline image when the rendered HTML references it.
     *  Inline (cid:) rather than a remote URL: mail clients block remote images by default
     *  — far more so for mail sitting in Junk — but show inline parts. Must be called after
     *  {@code helper.setText}. A missing asset is skipped; the mail still goes out. */
    static void addBrandLogo(MimeMessageHelper helper, String html) throws jakarta.mail.MessagingException {
        if (html == null || !html.contains("cid:" + LOGO_CID)) return;
        java.nio.file.Path logo = PayslipPdfService.extractAsset(LOGO_ASSET);
        if (logo == null) return;
        helper.addInline(LOGO_CID, new org.springframework.core.io.FileSystemResource(logo), "image/png");
    }

    // ─── Outbox core ─────────────────────────────────────────────────────────
    //
    // Every business mail below is recorded in email_outbox: row created, send
    // attempted, outcome written back to the same row (V50). Bodies that contain a
    // one-time secret (temp password, OTP) are NOT stored and can therefore never
    // be re-sent from the outbox — re-issue through the owning flow instead.
    // sendTestEmail() deliberately bypasses the outbox: it is an interactive
    // diagnostic, not a business mail.

    /** Stored instead of bodies that contain a secret. Rows carrying this marker
     *  are never retryable — there is nothing to re-send. */
    public static final String BODY_WITHHELD =
            "(body withheld — contained a one-time secret; re-issue it instead of re-sending)";

    /** Attempts after which the retry sweep gives up on a row (1 original + 3 retries). */
    public static final int MAX_SEND_ATTEMPTS = 4;

    private EmailOutbox record(EmailOutbox.MailType type, String to, String subject,
                               String storedText, String storedHtml,
                               boolean retryable, boolean hasAttachment) {
        EmailOutbox row = new EmailOutbox();
        row.setMailType(type);
        row.setRecipient(to);
        row.setSubject(subject);
        row.setBodyText(storedText);
        row.setBodyHtml(storedHtml);
        row.setRetryable(retryable);
        row.setHasAttachment(hasAttachment);
        row.setStatus(EmailOutbox.Status.PENDING);
        return saveQuietly(row);
    }

    /** Outbox book-keeping must never break the send it describes. */
    private EmailOutbox saveQuietly(EmailOutbox row) {
        try {
            return outboxRepository.save(row);
        } catch (Exception e) {
            System.err.println("[EmailService] outbox write failed (mail unaffected): " + e.getMessage());
            return row;
        }
    }

    private void markSent(EmailOutbox row) {
        row.setAttempts(row.getAttempts() + 1);
        row.setStatus(EmailOutbox.Status.SENT);
        row.setSentAt(LocalDateTime.now());
        row.setLastError(null);
        row.setNextAttemptAt(null);
        saveQuietly(row);
    }

    private void markFailed(EmailOutbox row, Exception e) {
        row.setAttempts(row.getAttempts() + 1);
        row.setStatus(EmailOutbox.Status.FAILED);
        String msg = e.getMessage() != null ? e.getMessage() : e.toString();
        row.setLastError(msg.length() > 1000 ? msg.substring(0, 1000) : msg);
        // Spaced retries: 10, 20, 30 minutes after each failure. The sweep also
        // respects MAX_SEND_ATTEMPTS, so this never grows unbounded.
        row.setNextAttemptAt(LocalDateTime.now().plusMinutes(10L * row.getAttempts()));
        saveQuietly(row);
    }

    /** One transport for every business mail: plain text when {@code html} is null,
     *  multipart/alternative otherwise. Always throws {@link org.springframework.mail.MailException}
     *  on failure so existing caller contracts (e.g. the forgot-password
     *  anti-enumeration catch) keep working. */
    private void transportSend(String to, String subject, String text, String html) {
        JavaMailSender sender = buildSender();
        String from = fromAddress();
        if (html == null || html.isBlank()) {
            SimpleMailMessage msg = new SimpleMailMessage();
            msg.setTo(to);
            msg.setFrom(from);
            msg.setSubject(subject);
            msg.setText(text);
            sender.send(msg);
        } else {
            MimeMessage mime = sender.createMimeMessage();
            try {
                MimeMessageHelper helper = new MimeMessageHelper(mime, true, "UTF-8");
                helper.setTo(to);
                helper.setFrom(from);
                helper.setSubject(subject);
                helper.setText(text != null ? text : "", html);
                addBrandLogo(helper, html);
            } catch (jakarta.mail.MessagingException e) {
                throw new MailPreparationException("Could not build email: " + e.getMessage(), e);
            }
            sender.send(mime);
        }
    }

    /** Record + send; rethrows the transport failure for callers that surface it. */
    private void sendRecorded(EmailOutbox.MailType type, String to, String subject,
                              String text, String html, boolean retryable, boolean storeBody) {
        EmailOutbox row = record(type, to, subject,
                storeBody ? text : BODY_WITHHELD,
                storeBody ? html : null,
                retryable && storeBody,   // a withheld body can never be re-sent
                false);
        try {
            transportSend(to, subject, text, html);
            markSent(row);
        } catch (RuntimeException e) {
            markFailed(row, e);
            throw e;
        }
    }

    /** Record + send; swallows failures (the outbox row and the retry sweep are the
     *  follow-up) for mails that must never break the flow that produced them. */
    private void trySendRecorded(EmailOutbox.MailType type, String to, String subject,
                                 String text, String html, boolean retryable) {
        try {
            sendRecorded(type, to, subject, text, html, retryable, true);
        } catch (Exception e) {
            System.err.println("[EmailService] Failed to send to " + to + ": " + e.getMessage());
        }
    }

    /** Re-attempt a FAILED row from its stored content. Used by the scheduled retry
     *  sweep and the admin "retry now" action. Returns whether the send succeeded.
     *  Attachment rows and withheld bodies are refused — the former are re-sent via
     *  payslip dispatch retry, the latter re-issued via their owning flow. */
    public boolean resendOutboxRow(EmailOutbox row) {
        if (row.getStatus() == EmailOutbox.Status.SENT) return true;
        if (row.isHasAttachment() || BODY_WITHHELD.equals(row.getBodyText())) return false;
        try {
            transportSend(row.getRecipient(), row.getSubject(), row.getBodyText(), row.getBodyHtml());
            markSent(row);
            return true;
        } catch (Exception e) {
            markFailed(row, e);
            return false;
        }
    }

    /** Render the HTML part, or fall back to plain text — a broken template must
     *  never block a mail. */
    private String renderOrNull(String template, Map<String, Object> vars) {
        try {
            return templateService.render(template, vars);
        } catch (Exception e) {
            System.err.println("[EmailService] template '" + template
                    + "' failed to render — sending plain text: " + e.getMessage());
            return null;
        }
    }

    /** Template variables as key/value pairs. Unlike {@code Map.of}, tolerates null
     *  values (Thymeleaf renders them as empty) — a missing value must degrade the
     *  HTML, never abort the send. */
    private static Map<String, Object> vars(Object... kv) {
        Map<String, Object> m = new java.util.HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    // ─── OTP ─────────────────────────────────────────────────────────────────

    public void sendOtpEmail(String toEmail, String otp) {
        String text =
            "Your verification code is: " + otp + "\n\n" +
            "This code will expire in 10 minutes.\n\n" +
            "If you did not request this code, please ignore this email.\n\n" +
            "Best Regards,\nOFPS Security Team";
        String html = renderOrNull("otp", vars("otp", otp, "expiryMinutes", 10));
        // storeBody=false: the code is a live secret until it expires; a stale retry
        // is useless anyway (10-minute expiry), so the row is record-only.
        sendRecorded(EmailOutbox.MailType.OTP, toEmail, "OFPS - Your Verification Code",
                text, html, false, false);
    }

    // ─── Welcome credentials (fresher onboarding) ─────────────────────────────

    /** Temporary credentials mailed after the admin creates the employee profile.
     *  The account carries must_change_password, so the first login forces a
     *  strong-password change (or "remind me later"). */
    public void sendWelcomeCredentials(String toEmail, String employeeName,
                                       String username, String tempPassword) {
        AutomatedEmails.Rendered mail = automated.compose(EmailScenario.WELCOME, automated.values(
                "Employee_Name", employeeName, "Work_Email", toEmail, "Username", username,
                "Temporary_Password", tempPassword));
        String text = mail.body();
        String html = mail.customised()
                ? renderOrNull("custom-message", vars("heading", mail.subject(), "paragraphs", EmailWording.paragraphs(text)))
                : renderOrNull("welcome-credentials", vars(
                        "name", employeeName, "email", toEmail, "username", username,
                        "tempPassword", tempPassword, "loginUrl", frontendUrl));
        // storeBody=false: the body carries the temporary password — never persist it.
        // Delivery failure is surfaced to the admin (ProvisionResult) and the recovery
        // path is the Reset & Resend Credentials action, not an outbox retry.
        sendRecorded(EmailOutbox.MailType.WELCOME_CREDENTIALS, toEmail,
                mail.subject(), text, html, false, false);
    }

    // ─── HRMS attendance correction request ──────────────────────────────────

    /** Reply mail to the HRMS team when HR rejects a synced attendance batch.
     *  Carries the HR reviewer's rejection reason plus any admin note, so the
     *  HRMS side can correct the source data before the next sync. Throws on
     *  SMTP failure so the caller can surface it (and hand the text over
     *  manually if delivery is impossible). */
    public void sendHrmsCorrectionRequest(String toEmail, String runLabel,
                                          String cycleFrom, String cycleTo,
                                          String hrReason, String adminNote,
                                          String actorName) throws Exception {
        String text =
            "Hello HRMS Team,\n\n" +
            "During payroll review for " + runLabel + " (cycle " + cycleFrom + " to " + cycleTo + "), "
            + "our HR reviewer flagged issues in the attendance data your system provided.\n\n" +
            "HR reviewer's reason for rejection:\n" +
            "  " + (hrReason != null && !hrReason.isBlank() ? hrReason : "(not specified)") + "\n\n" +
            (adminNote != null && !adminNote.isBlank()
                ? "Additional note from payroll admin (" + actorName + "):\n  " + adminNote + "\n\n" : "") +
            "Please review and correct the attendance records for the above cycle so we can re-sync.\n\n" +
            "Best Regards,\n" + (actorName != null ? actorName : "OFPS Payroll Admin") + "\nOFPS Payroll";
        // Throws on failure so the endpoint can report it (and echo the text for manual
        // send). retryable=false: the admin handles failures manually — an auto-retry
        // behind their back could double-send after they've already mailed it themselves.
        sendRecorded(EmailOutbox.MailType.HRMS_CORRECTION, toEmail,
                "OFPS — Attendance correction needed for " + runLabel, text, null, false, true);
    }

    // ─── Password changed (security notice) ──────────────────────────────────

    /** Confirmation sent AFTER a successful password change or reset. Security
     *  notification, not a gate: the change has already happened, so delivery is
     *  best-effort ({@link #trySend}) and never fails the operation. The value is
     *  the "I didn't do this" signal — an attacker who changes a password can no
     *  longer do so silently. Never includes the password itself. */
    @Async
    public void sendPasswordChangedNotice(String toEmail, String changeContext) {
        String changedAt = LocalDateTime.now().toString();
        String text =
            "Hello,\n\n" +
            "The password for your OFPS account (" + toEmail + ") was changed on "
            + changedAt + " via " + changeContext + ".\n\n" +
            "If this was you, no action is needed.\n\n" +
            "If you did NOT make this change, your account may be compromised:\n" +
            "  1. Reset your password immediately using \"Forgot Password\": " + frontendUrl + "\n" +
            "  2. Contact HR/Admin so the incident is on record.\n\n" +
            "Best Regards,\nOFPS Security Team";
        String html = renderOrNull("password-changed", vars(
                "email", toEmail, "changedAt", changedAt,
                "context", changeContext, "loginUrl", frontendUrl));
        // @Async + swallow: the password is already changed — this notice must delay
        // nothing and fail nothing. A failed send lands in the outbox and is retried.
        trySendRecorded(EmailOutbox.MailType.PASSWORD_CHANGED, toEmail,
                "OFPS — Your password was changed", text, html, true);
    }

    // ─── Two-factor reset (security notice) ──────────────────────────────────

    /** Sent to a person AFTER an administrator has reset their two-factor sign-in. Like the
     *  password-changed notice it is a security signal, not a gate: the reset has already
     *  happened, so delivery is best-effort and never fails the operation. It is also the
     *  "I didn't ask for this" tripwire — an admin (or someone holding an admin's session) can no
     *  longer switch off a person's 2FA without that person being told. Contains no secret. */
    @Async
    public void sendTwoFactorResetNotice(String toEmail, String resetBy) {
        String resetAt = LocalDateTime.now().toString();
        String text =
            "Hello,\n\n" +
            "Two-factor sign-in on your OFPS account (" + toEmail + ") was reset on "
            + resetAt + " by an administrator (" + resetBy + ").\n\n" +
            "Your backup codes were deleted and you can now sign in with just your password. " +
            "To turn two-factor back on, open My Profile > Security (or Settings) after signing in.\n\n" +
            "If you did NOT ask for this, treat your account as compromised:\n" +
            "  1. Reset your password immediately using \"Forgot Password\": " + frontendUrl + "\n" +
            "  2. Contact HR/Admin so the incident is on record.\n\n" +
            "Best Regards,\nOFPS Security Team";
        String html = renderOrNull("two-factor-reset", vars(
                "email", toEmail, "resetAt", resetAt,
                "resetBy", resetBy, "loginUrl", frontendUrl));
        trySendRecorded(EmailOutbox.MailType.TWO_FACTOR_RESET, toEmail,
                "OFPS — Two-factor sign-in was reset on your account", text, html, true);
    }

    // ─── Payroll FSM / approval-domain notices ───────────────────────────────
    //
    // These close the gap flagged in the mail audit: the FSM and the approval
    // domains (e.g. profile update) recorded decisions but never told anyone.
    // All are best-effort (trySendRecorded) — a mail outage must never block a
    // payroll transition or an approval decision.

    /** Sent to each Reporting Manager with someone in a run when it enters MANAGER_REVIEW (an Admin for the people with no
     *  reporting manager login). In-app Notification is written by the caller regardless; this is the higher-visibility channel
     *  for something time-sensitive. {@code whose} finishes "The pay of 3 people ...": "who report to you". */
    public void sendManagerReviewRequest(String toEmail, String managerName, String runLabel,
                                         int peopleCount, String whose, String reviewUrl) {
        String people = peopleCount + (peopleCount == 1 ? " person" : " people") + " " + whose;
        String text =
            "Hello " + managerName + ",\n\n" +
            runLabel + " payroll has been computed. The pay of " + people
            + " who report to you is waiting on your approval.\n\n" +
            "Review: " + reviewUrl + "\n\n" +
            "The run cannot be paid until every Reporting Manager has approved the pay of their own reports.";
        String html = renderOrNull("payroll-approval-request", vars(
                "managerName", managerName, "runLabel", runLabel,
                "peopleText", people, "reviewUrl", reviewUrl));
        trySendRecorded(EmailOutbox.MailType.MANAGER_REVIEW_REQUEST, toEmail,
                "Payroll Ready for Your Approval — " + runLabel, text, html, true);
    }

    public void sendBankDetailsChanged(String toEmail, String text) {
        sendBankDetailsChanged(toEmail, EmailScenario.BANK_CHANGED.defaultSubject(), text);
    }

    public void sendBankDetailsChanged(String toEmail, String subject, String text) {
        trySendRecorded(EmailOutbox.MailType.BANK_DETAILS_CHANGED, toEmail, subject, text, null, true);
    }

    /** One of the notices in Settings → E-mails (EmailScenario): recorded in the outbox, and re-tried like the others if it fails. */
    public void sendScenarioMail(EmailOutbox.MailType type, String toEmail, String subject, String text) {
        trySendRecorded(type, toEmail, subject, text, null, true);
    }

    /** Their employment has been ended: the fact and the last working day (TerminationNotice). */
    public void sendEmploymentEnded(String toEmail, String subject, String text) {
        trySendRecorded(EmailOutbox.MailType.EMPLOYMENT_ENDED, toEmail, subject, text, null, true);
    }

    /** The morning list a Reporting Manager gets: probation ending soon and appraisals fallen due. */
    public void sendPeopleAlert(String toEmail, String subject, String text) {
        trySendRecorded(EmailOutbox.MailType.PEOPLE_ALERT, toEmail, subject, text, null, true);
    }

    /** Sent to HR when Admin submits synced attendance for HR review in the payroll run wizard. */
    public void sendAttendanceReviewRequest(String toEmail, String recipientName, String runLabel,
                                            String cycleStart, String cycleEnd, String reviewUrl) {
        String text =
            "Hello " + (recipientName != null ? recipientName : "HR Team") + ",\n\n" +
            "Synced attendance for " + runLabel + " (cycle " + cycleStart + " to " + cycleEnd + ") "
            + "has been submitted and is awaiting your review and approval.\n\n" +
            "Review: " + reviewUrl + "\n\n" +
            "Please review the records and approve (lock) or reject back for corrections.\n\n" +
            "Best Regards,\nOFPS Payroll System";
        String html = renderOrNull("manager-review-request", vars(
                "managerName", recipientName != null ? recipientName : "HR Team",
                "runLabel", runLabel,
                "departmentCount", 1,
                "reviewUrl", reviewUrl));
        trySendRecorded(EmailOutbox.MailType.ATTENDANCE_SYNC_SUCCESS, toEmail,
                "Attendance Review Required — " + runLabel, text, html, true);
    }

    /** Sent to every ADMIN when a manager rejects a department — the run is held in
     *  MANAGER_REVIEW (not bounced), so ADMIN is the one who fixes the data and
     *  re-opens the department via resetDepartmentToPending. */
    public void sendDepartmentRejectedAlert(String toEmail, String runLabel, String departmentName,
                                            String reason, String rejectedBy, String fixUrl) {
        String text =
            departmentName + " was rejected by " + rejectedBy + " for " + runLabel
            + " — the run is held in review until this is fixed and resubmitted.\n\n" +
            "Reason: " + reason + "\n\n" +
            "Every other department's sign-off is unaffected — only " + departmentName
            + " blocks the run.\n\n" +
            "Open: " + fixUrl;
        String html = renderOrNull("department-rejected", vars(
                "runLabel", runLabel, "departmentName", departmentName,
                "reason", reason, "rejectedBy", rejectedBy, "fixUrl", fixUrl));
        trySendRecorded(EmailOutbox.MailType.DEPARTMENT_REJECTED, toEmail,
                "Department Rejected — " + runLabel, text, html, true);
    }

    /** Sent to every ADMIN once the LAST blocking department approves and the run
     *  auto-advances MANAGER_REVIEW → APPROVED. */
    public void sendRunApprovedNotice(String toEmail, String runLabel, String dashboardUrl) {
        String text =
            runLabel + " has been approved by every department manager and is ready "
            + "for payment initiation.\n\nOpen: " + dashboardUrl;
        String html = renderOrNull("run-approved", vars("runLabel", runLabel, "dashboardUrl", dashboardUrl));
        trySendRecorded(EmailOutbox.MailType.RUN_APPROVED, toEmail,
                "Payroll Fully Approved — " + runLabel, text, html, true);
    }

    /** Sent once a payslip dispatch (or retry) pass finishes — the async dispatcher
     *  runs off any request thread, so this is the only signal HR/ADMIN get without
     *  polling the dispatch-status endpoint. */
    public void sendDispatchSummary(String toEmail, String runLabel,
                                    int sent, int failed, int skipped, String dashboardUrl) {
        String text =
            "Payslip dispatch for " + runLabel + " has finished.\n\n" +
            "Sent    : " + sent + "\n" +
            "Skipped : " + skipped + " (already sent)\n" +
            "Failed  : " + failed + "\n\n" +
            (failed > 0
                ? "ACTION NEEDED: " + failed + " payslip(s) failed to send. Open the run and "
                  + "retry the failed employees.\n\n"
                : "") +
            "Open: " + dashboardUrl;
        String html = renderOrNull("dispatch-summary", vars(
                "runLabel", runLabel, "sent", sent, "failed", failed,
                "skipped", skipped, "dashboardUrl", dashboardUrl));
        String subject = (failed > 0 ? "ACTION NEEDED — " : "") + "Payslip Dispatch Finished — " + runLabel;
        trySendRecorded(EmailOutbox.MailType.DISPATCH_SUMMARY, toEmail, subject, text, html, true);
    }

    /** Generic approve/reject notice to the employee whose request was decided
     *  (e.g. profile update). {@code message} is the same human-written sentence
     *  already shown in the in-app notification — kept as the single source of the
     *  decision's wording rather than composed twice. */
    public void sendApprovalDecisionEmail(String toEmail, String employeeName, String subject,
                                          String message, boolean approved) {
        String html = renderOrNull("approval-decision", vars(
                "name", employeeName, "title", subject, "message", message, "approved", approved));
        trySendRecorded(EmailOutbox.MailType.APPROVAL_DECISION, toEmail, subject, message, html, true);
    }

    // ─── Attendance Sync Success ──────────────────────────────────────────────

    public void sendAttendanceSyncSuccess(
            String toEmail, String month, int year, int recordCount,
            String periodLabel, int workingDays) {
        String text =
            recordCount + " records synced successfully.\n\n" +
            "Period       : " + periodLabel + "\n" +
            "Working Days : " + workingDays + " (Mon-Fri only)\n\n" +
            "Next step: Please review and approve attendance before payroll can run.\n\n" +
            "Login: " + frontendUrl + "/hr-dashboard\n\n" +
            "Best Regards,\nOryFolks Payroll System";
        trySendRecorded(EmailOutbox.MailType.ATTENDANCE_SYNC_SUCCESS, toEmail,
                "Attendance Synced - " + month + " " + year, text, null, true);
    }

    // ─── Sync Failure Alert ───────────────────────────────────────────────────

    public void sendSyncFailureAlert(String toEmail, String month, int year, int attempts) {
        String text =
            "WARNING: Automatic attendance sync failed.\n\n" +
            "Pay Month   : " + month + " " + year + "\n" +
            "Attempts    : " + attempts + " (limit reached)\n\n" +
            "ACTION REQUIRED:\n" +
            "Please sync manually or upload Excel attendance sheet.\n" +
            "Payroll CANNOT run until attendance is approved.\n\n" +
            "Login: " + frontendUrl + "/hr-dashboard\n\n" +
            "Best Regards,\nOryFolks Payroll System";
        trySendRecorded(EmailOutbox.MailType.ATTENDANCE_SYNC_FAILURE, toEmail,
                "WARNING: Attendance Sync Failed - " + month + " " + year, text, null, true);
    }

    // ─── Attendance Approved ──────────────────────────────────────────────────

    public void sendAttendanceApproved(
            String toEmail, String month, int year,
            String salaryDay, int workingDays) {
        String text =
            "Attendance has been approved for " + month + " " + year + ".\n\n" +
            "Working Days : " + workingDays + " (Mon-Fri only)\n" +
            "Salary Day   : " + salaryDay + "\n\n" +
            "You can now run payroll:\n" +
            frontendUrl + "/dashboard\n\n" +
            "Best Regards,\nOryFolks HR Team";
        trySendRecorded(EmailOutbox.MailType.ATTENDANCE_APPROVED, toEmail,
                "Attendance Approved - Run Payroll for " + month + " " + year, text, null, true);
    }

    // ─── SMTP Test ────────────────────────────────────────────────────────────

    /**
     * Sends a real test email using the DB-configured SMTP settings.
     * Called by POST /api/settings/test-smtp.
     * Throws a descriptive exception on failure so the UI can show the error.
     */
    public void sendTestEmail(String toEmail) throws Exception {
        sendTestEmail(toEmail, null, null, null, null, null);
    }

    /**
     * Same as {@link #sendTestEmail(String)}, but lets the caller test SMTP values that
     * haven't been saved yet — the Integrations "Send Test Email" button used to always
     * test whatever was already persisted, never the form's current edits (QA bug
     * SET-007 residual). Each override falls back to the DB-saved value when blank/null,
     * mirroring the same "blank password never wipes the saved one" rule
     * {@code SettingsController.applyAllFields} already uses for the settings-save path
     * — so leaving the password field untouched while testing still uses the
     * already-saved password, not an empty one. Passing no overrides at all is
     * identical to {@link #sendTestEmail(String)}.
     */
    public void sendTestEmail(String toEmail, String hostOverride, Integer portOverride,
            String usernameOverride, String passwordOverride, String fromOverride) throws Exception {

        boolean anyOverride = notBlank(hostOverride) || portOverride != null
                || notBlank(usernameOverride) || notBlank(passwordOverride) || notBlank(fromOverride);

        JavaMailSender sender;
        String from;
        String configSource;

        if (anyOverride) {
            SmtpConfig merged = resolveOverrideConfig(hostOverride, portOverride, usernameOverride, passwordOverride);
            if (!notBlank(merged.host()) || !notBlank(merged.username()) || !notBlank(merged.password())) {
                throw new Exception("SMTP host, username, and password are required to send a test "
                        + "email — fill them in above (or save them first) and try again.");
            }
            sender = buildSenderFrom(merged);
            from = notBlank(fromOverride) ? fromOverride : fromAddress();
            configSource = "the values currently in this form (not yet saved)";
        } else {
            sender = buildSender();
            from = fromAddress();
            configSource = (sender == fallbackMailSender)
                    ? "application.properties (DB not configured)" : "Database (Settings → Email & SMTP)";
        }

        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setTo(toEmail);
        msg.setFrom(from);
        msg.setSubject("OryFolks Payroll — SMTP Test Email");
        msg.setText(
            "This is a test email sent from the OryFolks Payroll System (OFPS).\n\n" +
            "If you received this, your SMTP configuration is working correctly.\n\n" +
            "From address : " + from + "\n" +
            "Sent at      : " + java.time.LocalDateTime.now() + "\n\n" +
            "Configuration source: " + configSource +
            "\n\n" +
            "Best Regards,\nOryFolks Payroll System"
        );
        // Translate SMTP failures into ACTIONABLE messages — the admin fixing the
        // Integrations form needs to know WHAT to change, not a Java stack reason.
        try {
            sender.send(msg);
        } catch (Exception e) {
            throw new Exception(explainSmtpFailure(e, sender), e);
        }
    }

    /** Per-field: use the override when non-blank, else fall back to the DB-saved value —
     *  same "blank means keep what's saved" rule the settings-save path already uses. */
    private SmtpConfig resolveOverrideConfig(String hostOverride, Integer portOverride,
            String usernameOverride, String passwordOverride) {
        CompanySettings cfg = settingsRepository.findFirstByOrderByIdDesc().orElse(null);
        return new SmtpConfig(
                notBlank(hostOverride)     ? hostOverride     : (cfg != null ? cfg.getSmtpHost()     : null),
                portOverride != null       ? portOverride     : (cfg != null ? cfg.getSmtpPort()     : null),
                notBlank(usernameOverride) ? usernameOverride : (cfg != null ? cfg.getSmtpUsername() : null),
                notBlank(passwordOverride) ? passwordOverride : (cfg != null ? cfg.getSmtpPassword() : null));
    }

    private boolean notBlank(String s) { return s != null && !s.isBlank(); }

    /** Map common SMTP failures to plain-language, fix-it-yourself messages. */
    private String explainSmtpFailure(Exception e, JavaMailSender senderUsed) {
        String host = "the SMTP server", portInfo = "";
        if (senderUsed instanceof JavaMailSenderImpl impl) {
            host = String.valueOf(impl.getHost());
            portInfo = ":" + impl.getPort();
        }
        String chain = String.valueOf(e) + " | " + String.valueOf(e.getCause());
        if (chain.contains("AuthenticationFailed") || chain.contains("535")) {
            return "Sign-in to " + host + " was rejected — the SMTP username or password is wrong. "
                 + "For Gmail, use a 16-character App Password (Google Account → Security → App Passwords), "
                 + "not the normal account password, and re-enter it in Settings → Integrations.";
        }
        if (chain.contains("ConnectException") || chain.contains("connectiontimeout")
                || chain.contains("timed out") || chain.contains("UnknownHost")) {
            return "Could not connect to " + host + portInfo + ". Check the host name and port "
                 + "(587 for STARTTLS, 465 for SSL) and that outgoing email is allowed from this server.";
        }
        if (chain.contains("550") || chain.contains("Invalid Addresses")) {
            return "The mail server rejected the recipient address — double-check the email you entered.";
        }
        return "Email could not be sent: " + e.getMessage()
             + ". Check the SMTP settings in Settings → Integrations.";
    }

    // ─── Payslip Email with PDF Attachment ───────────────────────────────────

    /**
     * Emails a password-protected payslip PDF. {@code passwordHint} describes how the
     * recipient opens it and MUST match the scheme the PDF was actually encrypted with
     * (see {@link PdfPasswordService#passwordHint}) — the old hardcoded PAN wording
     * lied whenever the company used the EMPID_DOB scheme.
     *
     * <p>Recorded in the outbox with {@code hasAttachment=true} but never retried from
     * there: the PDF bytes are deliberately not stored (PII at rest), and
     * {@code payslip_dispatch_log} already owns payslip retries.
     */
    public void sendPayslipWithAttachment(
            String toEmail, String name, String month, int year,
            byte[] pdfBytes, String passwordHint) {
        String hint = (passwordHint != null && !passwordHint.isBlank())
                ? passwordHint
                : "your PAN in UPPERCASE (or your Employee ID in UPPERCASE if PAN is not on file)";
        AutomatedEmails.Rendered mail = automated.compose(EmailScenario.PAYSLIP, automated.values(
                "Employee_Name", name, "Pay_Month", month, "Pay_Year", String.valueOf(year), "Password_Hint", hint));
        String subject = mail.subject();
        String text = mail.body();
        String html = mail.customised()
                ? renderOrNull("custom-message", vars("heading", subject, "paragraphs", EmailWording.paragraphs(text)))
                : renderOrNull("payslip-attachment", vars(
                        "name", name, "month", month, "year", year, "passwordHint", hint));

        EmailOutbox row = record(EmailOutbox.MailType.PAYSLIP, toEmail, subject,
                text, html, false, true);
        try {
            JavaMailSender sender = buildSender();
            MimeMessage mime = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, true, "UTF-8");

            helper.setTo(toEmail);
            helper.setFrom(fromAddress());
            helper.setSubject(subject);
            if (html != null) {
                helper.setText(text, html);
                addBrandLogo(helper, html);
            } else {
                helper.setText(text, false);
            }

            String filename = "Payslip_" + month + "_" + year + ".pdf";
            helper.addAttachment(filename, new ByteArrayResource(pdfBytes), "application/pdf");

            sender.send(mime);
            markSent(row);
            System.out.println("[EmailService] Payslip attachment sent to " + toEmail);
        } catch (Exception e) {
            markFailed(row, e);
            System.err.println("[EmailService] Failed to send payslip attachment to " + toEmail + ": " + e.getMessage());
            throw new RuntimeException("Email send failed: " + e.getMessage(), e);
        }
    }
}
