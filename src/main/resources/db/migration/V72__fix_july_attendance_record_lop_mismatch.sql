-- ══════════════════════════════════════════════════════════════════
-- V72__fix_july_attendance_record_lop_mismatch.sql
-- The Admin Dashboard's "Attendance by Dept" chart reads
-- payroll_attendance_records (the actual Excel-uploaded attendance sync),
-- which is a SEPARATE table from payroll_records/payslips. V71 gave the
-- 6 canonical employees realistic, varying LOP days in their payslips, but
-- never touched this table -- so for July 2026 the two disagreed: this
-- table said Finance (Raviteja) and Sales (Neelakant) had 0 LOP days,
-- while their July payslips (post-V71) show 1 LOP day each. Flagged by the
-- user 2026-08-26: the chart showed no LOP bar at all for Finance/Sales.
--
-- present_days is recomputed as total_working_days (21, unchanged) minus
-- the new lop_days, preserving the existing invariant in this table
-- (present + lop == total_working_days for every row).
--
-- Scoped to July only, run_id a9106ea0-f4a4-4a26-94ac-98ae70ac16bc (the run
-- currently surfaced by the dashboard). June already has its own distinct,
-- internally-consistent Excel-uploaded attendance and was deliberately left
-- alone -- its chart wasn't reported as broken.
-- ══════════════════════════════════════════════════════════════════

UPDATE payroll_attendance_records SET present_days = 20, lop_days = 1
WHERE run_id = 'a9106ea0-f4a4-4a26-94ac-98ae70ac16bc' AND employee_id = 'EMP-2024-001'; -- Siva Kumar Chundru, Engineering

UPDATE payroll_attendance_records SET present_days = 19, lop_days = 2
WHERE run_id = 'a9106ea0-f4a4-4a26-94ac-98ae70ac16bc' AND employee_id = 'EMP-2024-002'; -- Rahul Ravula, Human Resources

UPDATE payroll_attendance_records SET present_days = 20, lop_days = 1
WHERE run_id = 'a9106ea0-f4a4-4a26-94ac-98ae70ac16bc' AND employee_id = 'EMP-2024-003'; -- Raviteja Chinnipireddy, Finance

UPDATE payroll_attendance_records SET present_days = 21, lop_days = 0
WHERE run_id = 'a9106ea0-f4a4-4a26-94ac-98ae70ac16bc' AND employee_id = 'EMP-2024-004'; -- Thanusree Challagundla, Engineering

UPDATE payroll_attendance_records SET present_days = 20, lop_days = 1
WHERE run_id = 'a9106ea0-f4a4-4a26-94ac-98ae70ac16bc' AND employee_id = 'EMP-2024-005'; -- Neelakant Chandrasekhar Ullagaddi, Sales

UPDATE payroll_attendance_records SET present_days = 19, lop_days = 2
WHERE run_id = 'a9106ea0-f4a4-4a26-94ac-98ae70ac16bc' AND employee_id = 'EMP-DEMO'; -- Thanusha Pamuru, Engineering
