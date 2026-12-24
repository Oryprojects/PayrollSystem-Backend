-- ═══════════════════════════════════════════════════════════════════════════
-- V30: add ATTENDANCE_REVIEW state to the payroll-run FSM
--   New state sits between DRAFT and ATTENDANCE_LOCKED (HR review of synced
--   attendance before it is locked). The payroll_runs.status CHECK constraint
--   from V28 must admit the 9th value or any INSERT/UPDATE into it would fail.
--   No data remap — existing rows keep their current (already-valid) status.
-- ═══════════════════════════════════════════════════════════════════════════

-- ── Re-enforce the status value set with ATTENDANCE_REVIEW added ─────────────
ALTER TABLE payroll_runs DROP CONSTRAINT IF EXISTS chk_payroll_runs_status;
ALTER TABLE payroll_runs ADD CONSTRAINT chk_payroll_runs_status CHECK (status IN (
    'DRAFT','ATTENDANCE_REVIEW','ATTENDANCE_LOCKED','PROCESSING','COMPUTED',
    'MANAGER_REVIEW','APPROVED','PAYMENT_INITIATED','PAID'));
