-- ══════════════════════════════════════════════════════════════════
-- V67__fix_payroll_runs_labels_and_cycles.sql
-- Fix period_label, cycle_start, cycle_end, pay_date, processed_by/at for all runs
-- ══════════════════════════════════════════════════════════════════

-- August 2026 (Active Draft)
UPDATE payroll_runs
SET period_label = 'AUG 2026',
    cycle_start = '2026-07-21',
    cycle_end = '2026-08-20',
    pay_date = '2026-08-31',
    status = 'DRAFT',
    total_employees = 6
WHERE month = 'August' AND year = 2026;

-- July 2026 (Paid)
UPDATE payroll_runs
SET period_label = 'JUL 2026',
    cycle_start = '2026-06-21',
    cycle_end = '2026-07-20',
    pay_date = '2026-07-31',
    status = 'PAID',
    total_employees = 6,
    total_gross = 445253.40,
    total_net = 399002.98,
    total_gross_pay = 445253.40,
    total_net_pay = 399002.98,
    processed_by = 'admin',
    processed_at = '2026-07-28 14:30:00'
WHERE month = 'July' AND year = 2026;

-- June 2026 (Paid)
UPDATE payroll_runs
SET period_label = 'JUN 2026',
    cycle_start = '2026-05-21',
    cycle_end = '2026-06-20',
    pay_date = '2026-06-30',
    status = 'PAID',
    total_employees = 6,
    total_gross = 445253.40,
    total_net = 399002.98,
    total_gross_pay = 445253.40,
    total_net_pay = 399002.98,
    processed_by = 'admin',
    processed_at = '2026-06-22 14:51:00'
WHERE month = 'June' AND year = 2026;

-- May 2026 (Paid)
UPDATE payroll_runs
SET period_label = 'MAY 2026',
    cycle_start = '2026-04-21',
    cycle_end = '2026-05-20',
    pay_date = '2026-05-28',
    status = 'PAID',
    total_employees = 6,
    total_gross = 445253.40,
    total_net = 399002.98,
    total_gross_pay = 445253.40,
    total_net_pay = 399002.98,
    processed_by = 'admin',
    processed_at = '2026-05-28 14:30:00'
WHERE month = 'May' AND year = 2026;

-- April 2026 (Paid)
UPDATE payroll_runs
SET period_label = 'APR 2026',
    cycle_start = '2026-03-21',
    cycle_end = '2026-04-20',
    pay_date = '2026-04-28',
    status = 'PAID',
    total_employees = 6,
    total_gross = 445253.40,
    total_net = 399002.98,
    total_gross_pay = 445253.40,
    total_net_pay = 399002.98,
    processed_by = 'admin',
    processed_at = '2026-04-28 14:30:00'
WHERE month = 'April' AND year = 2026;

-- March 2026 (Paid)
UPDATE payroll_runs
SET period_label = 'MAR 2026',
    cycle_start = '2026-02-21',
    cycle_end = '2026-03-20',
    pay_date = '2026-03-28',
    status = 'PAID',
    total_employees = 6,
    total_gross = 445253.40,
    total_net = 399002.98,
    total_gross_pay = 445253.40,
    total_net_pay = 399002.98,
    processed_by = 'admin',
    processed_at = '2026-03-28 14:30:00'
WHERE month = 'March' AND year = 2026;

-- February 2026 (Paid)
UPDATE payroll_runs
SET period_label = 'FEB 2026',
    cycle_start = '2026-01-21',
    cycle_end = '2026-02-20',
    pay_date = '2026-02-28',
    status = 'PAID',
    total_employees = 6,
    total_gross = 445253.40,
    total_net = 399002.98,
    total_gross_pay = 445253.40,
    total_net_pay = 399002.98,
    processed_by = 'admin',
    processed_at = '2026-02-28 14:30:00'
WHERE month = 'February' AND year = 2026;

-- January 2026 (Paid)
UPDATE payroll_runs
SET period_label = 'JAN 2026',
    cycle_start = '2025-12-21',
    cycle_end = '2026-01-20',
    pay_date = '2026-01-31',
    status = 'PAID',
    total_employees = 6,
    total_gross = 445253.40,
    total_net = 399002.98,
    total_gross_pay = 445253.40,
    total_net_pay = 399002.98,
    processed_by = 'admin',
    processed_at = '2026-01-31 14:30:00'
WHERE month = 'January' AND year = 2026;
