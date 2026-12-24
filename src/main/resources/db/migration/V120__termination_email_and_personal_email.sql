-- The termination e-mail is editable in Settings, and a person can have a personal e-mail on record for the time after they
-- leave, when the company mailbox may be closed (owner, 2026-12-14).
CREATE TABLE IF NOT EXISTS email_templates (
    template_key   VARCHAR(60)   PRIMARY KEY,
    subject        VARCHAR(200)  NOT NULL,
    body           VARCHAR(4000) NOT NULL,
    asset_handover VARCHAR(1500),
    fnf_timeline   VARCHAR(500),
    updated_by     VARCHAR(255),
    updated_at     TIMESTAMP
);

ALTER TABLE employees ADD COLUMN IF NOT EXISTS personal_email VARCHAR(255);
