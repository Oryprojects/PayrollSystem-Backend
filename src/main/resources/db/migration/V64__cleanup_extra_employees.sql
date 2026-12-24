-- ══════════════════════════════════════════════════════════════════════════════
-- V64__cleanup_extra_employees.sql
--
-- Permanently removes the 4 manually-added employees (EMP007, EMP008, EMP009,
-- EMP010) and all their associated data:
--   • attendance_records, payroll_attendance_records
--   • payslips, payroll_records (including those locked in the July-2026 run)
--   • tax_declarations, loan_advances
--   • payslip_download_logs, notifications
--   • their login accounts in users table
--   • the employee row itself
--
-- EMP-DEMO-LOGIN (id=1, employee@oryfolks.com) is intentionally kept.
-- The 6 canonical employees (EMP-2024-001..005 and EMP-DEMO) are untouched.
--
-- After this migration the HR Payroll Records panel will show only the 6
-- canonical employees for every pay period.
-- ══════════════════════════════════════════════════════════════════════════════

DO $$
DECLARE
    extra_employee_ids  TEXT[] := ARRAY['EMP007', 'EMP008', 'EMP009', 'EMP010'];
    extra_db_ids        BIGINT[] := ARRAY[7, 8, 9, 10];
    extra_emails        TEXT[] := ARRAY[
        'p.shridhar@oryfolks.com',
        'saikrishna@oryfolks.com',
        'k.lohith@oryfolks.com',
        'ravi.shankar@oryfolks.com'
    ];
BEGIN

    -- 1. Clean attendance records
    DELETE FROM attendance_records
    WHERE employee_id = ANY(extra_employee_ids);

    -- 2. Clean payroll attendance records
    DELETE FROM payroll_attendance_records
    WHERE employee_id = ANY(extra_employee_ids);

    -- 3. Clean payslips (including any locked in the July-2026 run)
    DELETE FROM payslips
    WHERE employee_id = ANY(extra_employee_ids);

    -- 4. Clean payroll_records (the computed register rows)
    DELETE FROM payroll_records
    WHERE employee_id = ANY(extra_employee_ids);

    -- 5. Clean tax declarations
    DELETE FROM tax_declarations
    WHERE employee_id = ANY(extra_employee_ids);

    -- 6. Clean loans / advances
    DELETE FROM loan_advances
    WHERE employee_id = ANY(extra_employee_ids);

    -- 7. Clean payslip download logs
    DELETE FROM payslip_download_logs
    WHERE employee_id = ANY(extra_employee_ids);

    -- 8. Clean notifications (addressed by email)
    DELETE FROM notifications
    WHERE recipient_id = ANY(extra_emails);

    -- 9. Clean payroll adjustments
    DELETE FROM payroll_adjustments
    WHERE employee_id = ANY(extra_employee_ids);

    -- 10. Clean attendance_periods employee-level records (if any)
    -- attendance_periods is at the period level (no employee_id FK), safe to skip.

    -- 11. Remove login accounts for the deleted employees
    DELETE FROM users
    WHERE email = ANY(extra_emails);

    -- 12. Remove from allowed_emails (cleanup any whitelisted entries)
    DELETE FROM allowed_emails
    WHERE email = ANY(extra_emails);

    -- 13. Delete the employee rows
    DELETE FROM employees
    WHERE id = ANY(extra_db_ids);

    RAISE NOTICE '[V64] Cleanup complete: removed employees EMP007, EMP008, EMP009, EMP010 and all associated data.';

END $$;

-- Update the July-2026 payroll run totals to reflect only the 6 remaining employees.
-- The run header (total_gross_pay, total_net_pay, total_employees) was stamped when
-- it was processed for 11 employees; recompute from the surviving payroll_records rows.
UPDATE payroll_runs pr
SET
    total_employees = (
        SELECT COUNT(*)
        FROM payroll_records rec
        WHERE rec.run_id = pr.id
    ),
    total_gross_pay = (
        SELECT COALESCE(SUM(rec.gross_earnings), 0)
        FROM payroll_records rec
        WHERE rec.run_id = pr.id
    ),
    total_net_pay = (
        SELECT COALESCE(SUM(rec.net_pay), 0)
        FROM payroll_records rec
        WHERE rec.run_id = pr.id
    ),
    total_deductions = (
        SELECT COALESCE(SUM(rec.total_deductions), 0)
        FROM payroll_records rec
        WHERE rec.run_id = pr.id
    ),
    updated_at = NOW()
WHERE pr.id IN (
    -- Only update runs that had data for the deleted employees (i.e., were impacted)
    SELECT DISTINCT run_id FROM payroll_records
    WHERE employee_id = ANY(ARRAY['EMP007', 'EMP008', 'EMP009', 'EMP010'])
);
