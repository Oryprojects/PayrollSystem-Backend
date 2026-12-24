-- Sign-ins ended early by logout, a password reset or an administrator's two-factor reset
-- (TokenRevocationService). Until now this lived only in the memory of the instance that handled the
-- request: on a server running two instances the other one went on accepting the token, a restart
-- forgot all of it, and a password reset's cut-off was dropped after two hours.

-- One row per token ended by logout. Needed only until the token would have expired anyway, after
-- which the application deletes it.
CREATE TABLE IF NOT EXISTS revoked_tokens (
  jti VARCHAR(64) PRIMARY KEY,
  expires_at_ms BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_revoked_tokens_expires ON revoked_tokens(expires_at_ms);

-- One row per account whose sign-ins were all ended: every token issued before cutoff_ms (epoch
-- milliseconds) is refused. Kept for good - at most one row per account.
CREATE TABLE IF NOT EXISTS session_cutoffs (
  username VARCHAR(255) PRIMARY KEY,
  cutoff_ms BIGINT NOT NULL
);
