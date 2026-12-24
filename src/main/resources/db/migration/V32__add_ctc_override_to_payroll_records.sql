-- ═══════════════════════════════════════════════════════════════════════════
-- V32: one-run CTC override on payroll_records
--   Optional per-record monthly CTC override for the in-review correction engine.
--   NULL (the default) means "use the employee master CTC" — existing behaviour is
--   unchanged. Purely additive scaffolding: the column is stored here; the compute
--   engine starts reading it in a later step.
-- ═══════════════════════════════════════════════════════════════════════════

ALTER TABLE payroll_records
    ADD COLUMN IF NOT EXISTS ctc_override_monthly NUMERIC(14,2);
