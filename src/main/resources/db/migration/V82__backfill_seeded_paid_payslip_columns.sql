-- ══════════════════════════════════════════════════════════════════
-- V82__backfill_seeded_paid_payslip_columns.sql
-- GAP-B (QA re-verification 2026-10-06). V66 seeded the Jan-May 2026 payslips as PAID but, as the V69 header
-- explains, wrote only the legacy columns (net_pay, pf_employee, esi_employee, lop_deduction, conveyance, medical).
-- The Payslip entity reads net_salary, pf, esi, lop, convenience_allowance and medical_allowance instead, so once the
-- BUG-004 fix made these payslips visible to employees they showed Net "-", a PDF with NET PAY 0.00 / "Zero Rupees
-- Only" and PF / conveyance / medical at 0.00, and the Manager's Team Payslips showed Net "-".
--
-- Fill each entity column from its legacy twin, ONLY where the entity column is NULL and the legacy value exists.
-- Never overwrites a value, so rows the real payroll engine produced are untouched and the script is idempotent.
-- Confirmed on production with a read-only query: 40 PAID rows (8 employees x Jan-May 2026) have a NULL net_salary / pf.
-- ══════════════════════════════════════════════════════════════════

UPDATE payslips SET net_salary           = net_pay        WHERE status = 'PAID' AND net_salary           IS NULL AND net_pay        IS NOT NULL;
UPDATE payslips SET pf                   = pf_employee    WHERE status = 'PAID' AND pf                   IS NULL AND pf_employee    IS NOT NULL;
UPDATE payslips SET esi                  = esi_employee   WHERE status = 'PAID' AND esi                  IS NULL AND esi_employee   IS NOT NULL;
UPDATE payslips SET lop                  = lop_deduction  WHERE status = 'PAID' AND lop                  IS NULL AND lop_deduction  IS NOT NULL;
UPDATE payslips SET convenience_allowance = conveyance    WHERE status = 'PAID' AND convenience_allowance IS NULL AND conveyance     IS NOT NULL;
UPDATE payslips SET medical_allowance    = medical        WHERE status = 'PAID' AND medical_allowance    IS NULL AND medical        IS NOT NULL;
