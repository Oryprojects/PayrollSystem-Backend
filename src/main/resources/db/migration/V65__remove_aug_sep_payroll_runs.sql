-- V65: Remove August and September 2026 payroll runs and associated records

-- 1. Remove payslips for August and September 2026
DELETE FROM payslips 
WHERE LOWER(month) IN ('august', 'september') AND year = 2026;

-- 2. Remove attendance_audit_log entries linked to August and September payroll runs
DELETE FROM attendance_audit_log 
WHERE run_id IN (
    SELECT id FROM payroll_runs WHERE LOWER(month) IN ('august', 'september') AND year = 2026
);

-- 3. Remove payroll_audit_log entries linked to August and September payroll runs
DELETE FROM payroll_audit_log 
WHERE run_id IN (
    SELECT id FROM payroll_runs WHERE LOWER(month) IN ('august', 'september') AND year = 2026
);

-- 4. Remove payroll_adjustments linked to August and September payroll runs
DELETE FROM payroll_adjustments 
WHERE run_id IN (
    SELECT id FROM payroll_runs WHERE LOWER(month) IN ('august', 'september') AND year = 2026
);

-- 5. Remove payroll_approvals linked to August and September payroll runs
DELETE FROM payroll_approvals 
WHERE run_id IN (
    SELECT id FROM payroll_runs WHERE LOWER(month) IN ('august', 'september') AND year = 2026
);

-- 6. Remove payroll_attendance_records linked to August and September payroll runs
DELETE FROM payroll_attendance_records 
WHERE run_id IN (
    SELECT id FROM payroll_runs WHERE LOWER(month) IN ('august', 'september') AND year = 2026
);

-- 7. Remove payroll_records linked to August and September payroll runs
DELETE FROM payroll_records 
WHERE run_id IN (
    SELECT id FROM payroll_runs WHERE LOWER(month) IN ('august', 'september') AND year = 2026
);

-- 8. Remove the payroll runs themselves
DELETE FROM payroll_runs 
WHERE LOWER(month) IN ('august', 'september') AND year = 2026;
