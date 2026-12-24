-- V50: email_outbox — one row per outgoing email, whatever happens to it.
--
-- Before this, only payslip dispatch kept a delivery record (payslip_dispatch_log);
-- every other mail (OTP, welcome credentials, password-changed notice, scheduler
-- alerts) vanished into stdout on failure. Nobody could answer "did the welcome
-- mail ever reach them?" — the admin's only signal was a stderr line on a server
-- they can't see.
--
-- The outbox is written by EmailService at send time: a row is created, the send
-- is attempted, and the outcome (SENT / FAILED + error) is recorded on the same
-- row. A scheduled sweep (EmailOutboxRetryJob) re-attempts FAILED rows that are
-- marked retryable, with capped attempts and spaced re-tries, using whatever SMTP
-- settings are CURRENT at retry time — so fixing a bad SMTP password in Settings
-- flushes the backlog without re-triggering the business events.
--
-- Attachment mails (payslips) are recorded but NOT retryable here: the PDF bytes
-- are deliberately not stored (PII at rest), and payslip_dispatch_log already owns
-- payslip retries with per-employee idempotency.

CREATE TABLE IF NOT EXISTS email_outbox (
    id              BIGSERIAL     PRIMARY KEY,

    -- What kind of mail this was (WELCOME_CREDENTIALS, OTP, PASSWORD_CHANGED, ...).
    mail_type       VARCHAR(40)   NOT NULL,
    recipient       VARCHAR(255)  NOT NULL,
    subject         VARCHAR(255)  NOT NULL,

    -- The rendered content, exactly as sent. body_html is NULL for plain-text mails.
    body_text       TEXT,
    body_html       TEXT,

    -- TRUE for payslip mails; the attachment itself is never stored here.
    has_attachment  BOOLEAN       NOT NULL DEFAULT FALSE,

    status          VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    retryable       BOOLEAN       NOT NULL DEFAULT TRUE,
    attempts        INT           NOT NULL DEFAULT 0,
    last_error      VARCHAR(1000),
    next_attempt_at TIMESTAMP,

    created_at      TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    sent_at         TIMESTAMP,

    CONSTRAINT chk_email_outbox_status CHECK (status IN ('PENDING', 'SENT', 'FAILED'))
);

-- The retry sweep's exact query: retryable failures whose back-off has elapsed.
CREATE INDEX IF NOT EXISTS idx_email_outbox_retry
    ON email_outbox (status, retryable, next_attempt_at);

-- The admin view: newest first, filterable by status.
CREATE INDEX IF NOT EXISTS idx_email_outbox_created
    ON email_outbox (created_at DESC);
