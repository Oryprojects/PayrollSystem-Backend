-- ══════════════════════════════════════════════════════════════════
-- V25__payroll_cycle_period_start_day.sql
-- Adds period_start_day to company_payroll_settings for the configurable
-- 21→20 rolling pay cycle (period start = period_start_day of M-1,
-- attendance cutoff = attendance_cutoff_day of M). Idempotent; matches the
-- CompanyPayrollSettings entity so ddl-auto=validate stays clean.
-- ══════════════════════════════════════════════════════════════════

ALTER TABLE company_payroll_settings ADD COLUMN IF NOT EXISTS period_start_day INTEGER;
