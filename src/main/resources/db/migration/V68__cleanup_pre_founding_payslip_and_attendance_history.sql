-- ══════════════════════════════════════════════════════════════════
-- V68__cleanup_pre_founding_payslip_and_attendance_history.sql
-- Ory Folks was founded 2025-04-30. Employee join dates for the six
-- canonical employees (EMP-2024-001..005, EMP-DEMO) were corrected via
-- the real employee-update API to fall after that date. DataSeeder's
-- historical backfill (seedHistoricalPayrollForRealEmployees) had
-- previously generated payslip + sparse-absence attendance rows going
-- back to the OLD (wrong) join dates in 2021-2024, using the real
-- PayrollService engine against fabricated pre-founding employment.
-- Those rows are now provably impossible (dated before the employee's
-- corrected join date, several before the company existed at all) and
-- are removed here rather than left to silently disagree with the
-- Payslip history panel / admin data. DataSeeder's backfill is
-- idempotent per (employeeId, month, year) and additive-only — it never
-- deletes — so this cleanup has to happen once, in a migration.
-- ══════════════════════════════════════════════════════════════════

WITH stale_payslips AS (
    SELECT p.id
    FROM payslips p
    JOIN employees e ON e.employee_id = p.employee_id
    WHERE p.employee_id IN ('EMP-2024-001','EMP-2024-002','EMP-2024-003','EMP-2024-004','EMP-2024-005','EMP-DEMO')
      AND make_date(p.year, CASE p.month
            WHEN 'January' THEN 1 WHEN 'February' THEN 2 WHEN 'March' THEN 3 WHEN 'April' THEN 4
            WHEN 'May' THEN 5 WHEN 'June' THEN 6 WHEN 'July' THEN 7 WHEN 'August' THEN 8
            WHEN 'September' THEN 9 WHEN 'October' THEN 10 WHEN 'November' THEN 11 WHEN 'December' THEN 12
          END, 1) < date_trunc('month', e.join_date)::date
)
DELETE FROM payslips WHERE id IN (SELECT id FROM stale_payslips);

WITH stale_attendance AS (
    SELECT ar.id
    FROM attendance_records ar
    JOIN employees e ON e.employee_id = ar.employee_id
    WHERE ar.employee_id IN ('EMP-2024-001','EMP-2024-002','EMP-2024-003','EMP-2024-004','EMP-2024-005','EMP-DEMO')
      AND ar.attendance_date < e.join_date
)
DELETE FROM attendance_records WHERE id IN (SELECT id FROM stale_attendance);
