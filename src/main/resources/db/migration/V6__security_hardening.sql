-- ══════════════════════════════════════════════════════════════════
-- V6__security_hardening.sql
-- Refresh Tokens
-- ══════════════════════════════════════════════════════════════════
-- NOTE: the `audit_logs` (plural) table previously created here was DEAD —
-- no JPA entity mapped it and no Java code ever referenced it. The live general
-- audit table is `audit_log` (singular, com.ofps.model.AuditLog), created in V23.
-- Removed here so it is never created (PRE-PROD rebaseline = clean history).

CREATE TABLE IF NOT EXISTS refresh_tokens (
    id BIGSERIAL PRIMARY KEY,
    token VARCHAR(512) UNIQUE NOT NULL,
    username VARCHAR(255) NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    revoked BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Indexes for refresh-token lookups
CREATE INDEX IF NOT EXISTS idx_refresh_token ON refresh_tokens(token);
CREATE INDEX IF NOT EXISTS idx_refresh_username ON refresh_tokens(username);
