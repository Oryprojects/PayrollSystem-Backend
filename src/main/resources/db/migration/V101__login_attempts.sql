-- Failed sign-in / 2FA / password-reset attempts, so the lockout in LoginRateLimiter
-- (5 failures / 15 minutes) survives a backend restart. Until now the counters lived only in
-- memory, so restarting the server handed every locked-out caller a fresh set of attempts.
--
-- One row per failed attempt. attempt_key is the limiter's own key ("<ip>|<username>",
-- "<ip>|2fa:<username>", "<ip>|reset:<email>", ...); attempted_at_ms is epoch milliseconds
-- (a BIGINT, so the value cannot be misread if the server's time zone ever changes).
-- Rows older than the 15-minute window are meaningless and are deleted by the application.
-- Written only AFTER a failure and read once at startup, so it adds nothing to a normal login.
CREATE TABLE IF NOT EXISTS login_attempts (
  id BIGSERIAL PRIMARY KEY,
  attempt_key VARCHAR(512) NOT NULL,
  attempted_at_ms BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_login_attempts_key ON login_attempts(attempt_key);
CREATE INDEX IF NOT EXISTS idx_login_attempts_at ON login_attempts(attempted_at_ms);
