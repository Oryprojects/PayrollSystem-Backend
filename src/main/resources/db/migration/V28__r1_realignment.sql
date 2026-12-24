-- ═══════════════════════════════════════════════════════════════════════════
-- V23: R1 realignment (REDESIGN.md)
--   1. Payroll FSM: remap old 11-state values to the new 8-state enum
--      (payroll_runs.status + payroll_audit_log.from_status/to_status)
--      and enforce the new value set with a CHECK constraint.
--   2. company_settings: esi_enabled policy flag (default FALSE — ESI is zero
--      by policy) and lop_formula (admin-configurable LOP divisor).
--   3. salary_components: PF percentage applies to BASIC, not gross.
-- ═══════════════════════════════════════════════════════════════════════════

-- ── 1a. payroll_runs.status remap (REDESIGN.md §2 mapping) ───────────────────
UPDATE payroll_runs SET status = 'DRAFT'             WHERE status IN ('ATTENDANCE_SYNCED', 'UNDER_REVIEW');
UPDATE payroll_runs SET status = 'ATTENDANCE_LOCKED' WHERE status = 'PENDING_APPROVAL';
UPDATE payroll_runs SET status = 'PROCESSING'        WHERE status = 'PAYROLL_RUNNING';
UPDATE payroll_runs SET status = 'COMPUTED'          WHERE status IN ('PAYROLL_COMPUTED', 'PROCESSED');
-- APPROVED stays APPROVED
UPDATE payroll_runs SET status = 'PAYMENT_INITIATED' WHERE status IN ('PAYSLIPS_GENERATING', 'PAYSLIPS_READY', 'DISPATCHING');
UPDATE payroll_runs SET status = 'PAID'              WHERE status IN ('FINALIZED', 'LOCKED');

-- Anything unknown falls back to DRAFT (defensive)
UPDATE payroll_runs SET status = 'DRAFT'
 WHERE status IS NULL OR status NOT IN (
     'DRAFT','ATTENDANCE_LOCKED','PROCESSING','COMPUTED',
     'MANAGER_REVIEW','APPROVED','PAYMENT_INITIATED','PAID');

-- ── 1b. payroll_audit_log historical from_status / to_status remap ───────────
UPDATE payroll_audit_log SET from_status = 'DRAFT'             WHERE from_status IN ('ATTENDANCE_SYNCED', 'UNDER_REVIEW');
UPDATE payroll_audit_log SET from_status = 'ATTENDANCE_LOCKED' WHERE from_status = 'PENDING_APPROVAL';
UPDATE payroll_audit_log SET from_status = 'PROCESSING'        WHERE from_status = 'PAYROLL_RUNNING';
UPDATE payroll_audit_log SET from_status = 'COMPUTED'          WHERE from_status IN ('PAYROLL_COMPUTED', 'PROCESSED');
UPDATE payroll_audit_log SET from_status = 'PAYMENT_INITIATED' WHERE from_status IN ('PAYSLIPS_GENERATING', 'PAYSLIPS_READY', 'DISPATCHING');
UPDATE payroll_audit_log SET from_status = 'PAID'              WHERE from_status IN ('FINALIZED', 'LOCKED');

UPDATE payroll_audit_log SET to_status = 'DRAFT'             WHERE to_status IN ('ATTENDANCE_SYNCED', 'UNDER_REVIEW');
UPDATE payroll_audit_log SET to_status = 'ATTENDANCE_LOCKED' WHERE to_status = 'PENDING_APPROVAL';
UPDATE payroll_audit_log SET to_status = 'PROCESSING'        WHERE to_status = 'PAYROLL_RUNNING';
UPDATE payroll_audit_log SET to_status = 'COMPUTED'          WHERE to_status IN ('PAYROLL_COMPUTED', 'PROCESSED');
UPDATE payroll_audit_log SET to_status = 'PAYMENT_INITIATED' WHERE to_status IN ('PAYSLIPS_GENERATING', 'PAYSLIPS_READY', 'DISPATCHING');
UPDATE payroll_audit_log SET to_status = 'PAID'              WHERE to_status IN ('FINALIZED', 'LOCKED');

-- ── 1c. Enforce the new 8-value set on payroll_runs.status ───────────────────
-- (No CHECK constraint existed before — V3/V16 used a plain VARCHAR. Drop any
--  same-named constraint defensively, then add the new one.)
ALTER TABLE payroll_runs DROP CONSTRAINT IF EXISTS chk_payroll_runs_status;
ALTER TABLE payroll_runs ADD CONSTRAINT chk_payroll_runs_status CHECK (status IN (
    'DRAFT','ATTENDANCE_LOCKED','PROCESSING','COMPUTED',
    'MANAGER_REVIEW','APPROVED','PAYMENT_INITIATED','PAID'));

-- ── 2a. ESI policy flag: zero by company policy unless explicitly enabled ────
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS esi_enabled BOOLEAN DEFAULT FALSE;
UPDATE company_settings SET esi_enabled = FALSE WHERE esi_enabled IS NULL;

-- ── 2b. Admin-configurable LOP formula (single LopCalculator divisor) ────────
-- CALENDAR_DAYS (default) | WORKING_DAYS | FIXED_30
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS lop_formula VARCHAR(20) DEFAULT 'CALENDAR_DAYS';
UPDATE company_settings
   SET lop_formula = 'CALENDAR_DAYS'
 WHERE lop_formula IS NULL
    OR lop_formula NOT IN ('CALENDAR_DAYS', 'WORKING_DAYS', 'FIXED_30');

-- ── 3. PF metadata: 12% applies to BASIC (40% of gross), capped ₹1,800 ───────
-- Extend the calc_method CHECK to allow PERCENTAGE_OF_BASIC, then fix the PF row.
ALTER TABLE salary_components DROP CONSTRAINT IF EXISTS salary_components_calc_method_check;
ALTER TABLE salary_components ADD CONSTRAINT salary_components_calc_method_check
    CHECK (calc_method IN ('PERCENTAGE_OF_GROSS', 'PERCENTAGE_OF_BASIC', 'FIXED', 'STATUTORY_SLAB'));

UPDATE salary_components
   SET calc_method = 'PERCENTAGE_OF_BASIC',
       statutory_cap = 1800.00,
       updated_at = CURRENT_TIMESTAMP
 WHERE code = 'PF';

-- == 2c. PF statutory ceiling is the company-policy DEFAULT (REDESIGN.md 3.2) ==
-- PF = min(12% x Basic, Rs 1,800): the ceiling flag must be ON by default.
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pf_apply_statutory_ceiling BOOLEAN DEFAULT TRUE;
ALTER TABLE company_settings ALTER COLUMN pf_apply_statutory_ceiling SET DEFAULT TRUE;
UPDATE company_settings SET pf_apply_statutory_ceiling = TRUE
 WHERE pf_apply_statutory_ceiling IS NULL OR pf_apply_statutory_ceiling = FALSE;
