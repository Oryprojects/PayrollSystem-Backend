-- Every running instance fires the same cron jobs. A job that must happen once (the monthly attendance
-- sync of the 20th, which mails the payroll alert address) is claimed here first: the primary key lets
-- exactly one instance win.
CREATE TABLE IF NOT EXISTS scheduled_job_claims (
  job_key VARCHAR(120) PRIMARY KEY,
  claimed_at_ms BIGINT NOT NULL
);
