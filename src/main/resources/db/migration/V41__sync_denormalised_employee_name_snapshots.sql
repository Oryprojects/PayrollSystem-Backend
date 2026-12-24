-- ─────────────────────────────────────────────────────────────────────────────
-- Sync every denormalised employee_name snapshot back to the employees master.
--
-- Several tables keep a COPY of the employee's name alongside the employee_id
-- string (there are no foreign keys to employees anywhere in this schema), so a
-- rename in the employees table leaves those copies showing the OLD name forever.
-- After the 2026-07-27 renames the Approvals feed still read "Arjun Sharma" and
-- the loan list still showed the pre-rename names, while pages that resolve the
-- name live (profile updates) already showed the new one — the same employee
-- appearing under two different names depending on which screen you opened.
--
-- V39 fixed this for attendance_records and payroll_attendance_records ONLY, and
-- only for the five EMP-2024-* employees, by hardcoding old -> new pairs. It
-- missed payslips, loan_advances and profile_update_requests entirely, and it
-- missed EMP-DEMO altogether.
--
-- This migration takes the general approach instead: copy the CURRENT name from
-- employees wherever the snapshot disagrees, keyed on employee_id. That fixes
-- every table for every employee at once and is self-correcting — re-running it
-- after any future rename converges again, and it is a no-op on an environment
-- whose snapshots already match (so it is safe on a fresh/other database).
--
-- Note on payslips: a payslip is an issued statutory document, so there is a fair
-- argument its name should stay frozen at issue time. It is included here
-- deliberately — these are pre-production test cycles and a payslip PDF carrying
-- a stale name is worse than losing that historical nuance. Revisit before real
-- payslips are issued to real employees.
--
-- Audit/prose columns (payroll_audit_log.notes, audit_log details, notification
-- message bodies, loan reason text) are intentionally NOT rewritten: an audit
-- trail records what was said at the time and must not be edited after the fact.
-- ─────────────────────────────────────────────────────────────────────────────

-- 1. Payslips — surfaced on the payslip PDF, ESS list and the admin preview grid.
UPDATE payslips p
   SET employee_name = e.name
  FROM employees e
 WHERE p.employee_id = e.employee_id
   AND e.name IS NOT NULL
   AND p.employee_name IS DISTINCT FROM e.name;

-- 2. Loans/advances — surfaced in the admin Approvals queue and history.
UPDATE loan_advances l
   SET employee_name = e.name
  FROM employees e
 WHERE l.employee_id = e.employee_id
   AND e.name IS NOT NULL
   AND l.employee_name IS DISTINCT FROM e.name;

-- 3. Profile update requests — surfaced in the admin Approvals queue and history.
UPDATE profile_update_requests r
   SET employee_name = e.name
  FROM employees e
 WHERE r.employee_id = e.employee_id
   AND e.name IS NOT NULL
   AND r.employee_name IS DISTINCT FROM e.name;

-- 4. Attendance records — V39 covered EMP-2024-*; this also catches EMP-DEMO and
--    any employee renamed later.
UPDATE attendance_records a
   SET employee_name = e.name
  FROM employees e
 WHERE a.employee_id = e.employee_id
   AND e.name IS NOT NULL
   AND a.employee_name IS DISTINCT FROM e.name;

-- 5. Per-run attendance snapshot — drives the wizard's attendance table and the
--    "Employee Data Sync Check" mismatch report, which flagged all six rows as
--    "Name differs (master=… synced=…)" after the rename.
UPDATE payroll_attendance_records pa
   SET employee_name = e.name
  FROM employees e
 WHERE pa.employee_id = e.employee_id
   AND e.name IS NOT NULL
   AND pa.employee_name IS DISTINCT FROM e.name;
