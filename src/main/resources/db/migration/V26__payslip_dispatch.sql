-- ══════════════════════════════════════════════════════════════════
-- V26__payslip_dispatch.sql
-- Payslip auto-dispatch (change-set 7). Idempotent; columns match the entities so
-- ddl-auto=validate stays clean.
--   • payslip_dispatch_log.run_id           — associate a dispatch attempt with its run
--   • company_payroll_settings.auto_dispatch_enabled    — salary-day auto-send toggle
--   • company_payroll_settings.payslip_password_scheme  — per-employee PDF password scheme
-- ══════════════════════════════════════════════════════════════════

ALTER TABLE payslip_dispatch_log      ADD COLUMN IF NOT EXISTS run_id UUID;
ALTER TABLE company_payroll_settings  ADD COLUMN IF NOT EXISTS auto_dispatch_enabled BOOLEAN;
ALTER TABLE company_payroll_settings  ADD COLUMN IF NOT EXISTS payslip_password_scheme VARCHAR(40);

CREATE INDEX IF NOT EXISTS idx_payslip_dispatch_run ON payslip_dispatch_log (run_id);
