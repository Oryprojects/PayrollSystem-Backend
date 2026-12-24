-- ═══════════════════════════════════════════════════════════════════════════
-- V33: brute-force lockout counter on OTP tokens
--   Per-OTP failed-attempt count. After 5 wrong guesses against a given code the
--   backend locks further attempts for that code (429) until a NEW OTP is issued
--   (a fresh forgot-password / send-otp creates a new row with the counter at 0).
--   A correct OTP clears the counter. Additive — existing rows backfill to 0.
-- ═══════════════════════════════════════════════════════════════════════════

ALTER TABLE otp_tokens
    ADD COLUMN IF NOT EXISTS failed_attempts INT NOT NULL DEFAULT 0;
