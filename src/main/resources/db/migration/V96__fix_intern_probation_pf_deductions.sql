-- V96__fix_intern_probation_pf_deductions.sql
-- For an intern in probation period, PF is not applicable (pf_for_interns = false, pf_during_probation = false).
-- Historical PAID runs (August and September 2026) had PF deducted for EMP-2026-001 (Manisha Bathala).
-- Zero out PF and employer PF, restore net pay and total deductions in payroll_records, payslips, and payroll_runs.

UPDATE payslips p
SET pf = 0,
    pf_employee = 0,
    pf_employer = 0,
    total_deductions = GREATEST(0, COALESCE(p.total_deductions, 0) - COALESCE(p.pf, 0)),
    net_pay = COALESCE(p.net_pay, 0) + COALESCE(p.pf, 0),
    net_salary = COALESCE(p.net_salary, 0) + COALESCE(p.pf, 0)
FROM employees e
WHERE e.employee_id = p.employee_id
  AND COALESCE(p.pf, 0) > 0
  AND (
    ((e.employment_type = 'Intern' OR e.designation ~* '\mintern(ship)?s?\M')
     AND (SELECT COALESCE(pf_for_interns, false) FROM company_settings LIMIT 1) = false)
    OR
    ((e.status = 'Probation' OR (e.probation_end_date IS NOT NULL AND e.probation_end_date >= make_date(p.year, 
        CASE p.month
            WHEN 'January' THEN 1 WHEN 'February' THEN 2 WHEN 'March' THEN 3
            WHEN 'April' THEN 4 WHEN 'May' THEN 5 WHEN 'June' THEN 6
            WHEN 'July' THEN 7 WHEN 'August' THEN 8 WHEN 'September' THEN 9
            WHEN 'October' THEN 10 WHEN 'November' THEN 11 WHEN 'December' THEN 12
            ELSE 1 END, 1)))
     AND (SELECT COALESCE(pf_during_probation, false) FROM company_settings LIMIT 1) = false)
  );

UPDATE payroll_records r
SET pf = 0,
    employer_pf = 0,
    total_deductions = GREATEST(0, COALESCE(r.total_deductions, 0) - COALESCE(r.pf, 0)),
    net_pay = COALESCE(r.net_pay, 0) + COALESCE(r.pf, 0)
FROM employees e
WHERE e.employee_id = r.employee_id
  AND COALESCE(r.pf, 0) > 0
  AND (
    ((e.employment_type = 'Intern' OR e.designation ~* '\mintern(ship)?s?\M')
     AND (SELECT COALESCE(pf_for_interns, false) FROM company_settings LIMIT 1) = false)
    OR
    ((e.status = 'Probation' OR (e.probation_end_date IS NOT NULL AND e.probation_end_date >= make_date(r.year, 
        CASE r.month
            WHEN 'January' THEN 1 WHEN 'February' THEN 2 WHEN 'March' THEN 3
            WHEN 'April' THEN 4 WHEN 'May' THEN 5 WHEN 'June' THEN 6
            WHEN 'July' THEN 7 WHEN 'August' THEN 8 WHEN 'September' THEN 9
            WHEN 'October' THEN 10 WHEN 'November' THEN 11 WHEN 'December' THEN 12
            ELSE 1 END, 1)))
     AND (SELECT COALESCE(pf_during_probation, false) FROM company_settings LIMIT 1) = false)
  );

UPDATE payroll_runs run
SET total_deductions = agg.ded, total_net = agg.net, total_net_pay = agg.net
FROM (
    SELECT run_id, SUM(total_deductions) AS ded, SUM(net_pay) AS net
    FROM payroll_records
    GROUP BY run_id
) agg
WHERE run.id = agg.run_id
  AND (run.total_deductions <> agg.ded OR run.total_net_pay <> agg.net);
