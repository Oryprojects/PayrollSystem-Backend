-- ══════════════════════════════════════════════════════════════════
-- V73__dedupe_payroll_records_and_add_unique_constraint.sql
-- Root cause of the "Bank File (NEFT) total net pay is wrong" report
-- (2026-08-26): payroll_records had NO unique constraint on
-- (run_id, employee_id). V66__jan_to_jul_payroll_and_august_draft.sql
-- looked up June 2026's payroll_runs row and, not knowing real
-- payroll_records already existed for it (from an earlier real app
-- computation on 2026-06-22), blindly INSERTed 6 more synthetic
-- "seed" rows for the same run_id/employee_id pairs. Its
-- `ON CONFLICT DO NOTHING` was a no-op with no constraint to conflict
-- against, so both sets of rows survived -- 12 payroll_records for
-- June's 6 employees instead of 6.
--
-- Every endpoint that sums payroll_records for a run (BankFileService
-- bank-file export, PayrollComputationService.getComputationSummary,
-- the payroll-register) therefore double-counted June: e.g. total
-- payable showed ~₹7,68,976.24 instead of the correct ~₹3,84,488.12,
-- and the bank-file/preview grids showed 12 rows instead of 6. The
-- payroll_runs.total_net_pay column itself was NOT affected -- V71
-- re-derives that from the (never-duplicated) payslips table -- so
-- only run-scoped views that read payroll_records directly were wrong.
--
-- Fix: keep one row per (run_id, employee_id) -- preferring the row
-- with created_at populated (the real app-computed row) over the
-- created_at-less migration-seeded one -- then add the constraint so
-- this class of bug can't recur, from any future seed/backfill script.
-- ══════════════════════════════════════════════════════════════════

DELETE FROM payroll_records pr
USING (
    SELECT id,
           ROW_NUMBER() OVER (
               PARTITION BY run_id, employee_id
               ORDER BY (created_at IS NULL) ASC, id ASC
           ) AS rn
    FROM payroll_records
    WHERE run_id IS NOT NULL
) ranked
WHERE pr.id = ranked.id AND ranked.rn > 1;

ALTER TABLE payroll_records
    ADD CONSTRAINT uq_payroll_records_run_employee UNIQUE (run_id, employee_id);
