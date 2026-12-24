-- ═══════════════════════════════════════════════════════════════════════════
-- V29: add department to payroll_attendance_records
--   The per-run attendance snapshot did not carry the employee's department, so the
--   Stage 2 "Review & Lock" Dept column always rendered "—". Add the column and
--   backfill it from the employee master so existing runs show real departments.
--   Going forward, all three sync paths (HRMS, day-wise Excel, header Excel) set it.
-- ═══════════════════════════════════════════════════════════════════════════

-- ── 1. Add the column (idempotent) ──────────────────────────────────────────
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS department VARCHAR(255);

-- ── 2. Backfill from the employee master (join on employee_id) ───────────────
UPDATE payroll_attendance_records par
   SET department = e.department
  FROM employees e
 WHERE e.employee_id = par.employee_id
   AND par.department IS NULL;
