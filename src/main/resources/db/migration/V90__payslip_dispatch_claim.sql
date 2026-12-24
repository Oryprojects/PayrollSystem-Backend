-- V90: a database-backed claim for payslip email sends.
--
-- The "is this payslip already being mailed?" guard used to be an in-memory map in PayslipDispatchService, so a restart
-- forgot it and a second server could not see it - two HR users (or two nodes) could mail the same payslip twice.
-- The dispatch log row itself is the claim: status PENDING + queued_at says "queued at that time"; a claim is one atomic
-- UPDATE that succeeds only if the row is not PENDING (or its PENDING is older than the stale window).

ALTER TABLE payslip_dispatch_log ADD COLUMN IF NOT EXISTS queued_at TIMESTAMP;

-- One log row per employee per run, so two nodes can never both insert "the" row. (V66 removed the duplicates it knew
-- of; do it again here so the index below cannot fail on an old one.)
DELETE FROM payslip_dispatch_log a
USING payslip_dispatch_log b
WHERE a.id < b.id
  AND a.run_id IS NOT NULL
  AND a.run_id = b.run_id
  AND a.employee_id = b.employee_id;

CREATE UNIQUE INDEX IF NOT EXISTS uq_payslip_dispatch_run_employee
    ON payslip_dispatch_log (run_id, employee_id)
    WHERE run_id IS NOT NULL;
