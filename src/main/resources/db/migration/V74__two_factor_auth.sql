-- Per-user TOTP-based Two-Factor Authentication (CLAUDE.md §12).
-- two_factor_secret holds an AES-GCM-encrypted, base64 blob — never plaintext
-- (see com.ofps.security.TwoFactorSecretCipher).

ALTER TABLE users
  ADD COLUMN two_factor_enabled BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN two_factor_secret VARCHAR(255);

-- One-time recovery codes, hashed with the same PasswordEncoder used for
-- login passwords (Argon2id) — see com.ofps.service.TwoFactorService.
CREATE TABLE two_factor_backup_codes (
  id BIGSERIAL PRIMARY KEY,
  user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  code_hash VARCHAR(255) NOT NULL,
  used BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMP NOT NULL DEFAULT now(),
  used_at TIMESTAMP
);
CREATE INDEX idx_2fa_backup_codes_user_id ON two_factor_backup_codes(user_id);

-- Opaque, single-use, short-lived pending-login state issued after a correct
-- password when the account has 2FA enabled. Deliberately NOT a JWT — this
-- mirrors otp_tokens (email OTP) rather than adding a claim-based distinction
-- to the shared JwtAuthenticationFilter. See com.ofps.controller.AuthController
-- POST /api/auth/2fa/verify-login.
CREATE TABLE two_factor_challenges (
  id BIGSERIAL PRIMARY KEY,
  user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token VARCHAR(64) NOT NULL UNIQUE,
  created_at TIMESTAMP NOT NULL DEFAULT now(),
  expires_at TIMESTAMP NOT NULL,
  used BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX idx_2fa_challenges_token ON two_factor_challenges(token);
