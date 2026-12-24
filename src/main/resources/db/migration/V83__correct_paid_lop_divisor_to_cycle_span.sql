-- Seeded PAID months (Feb-Jul 2026) were stored with cycle_days = length of the pay MONTH
-- (28/31/30/31/30/31) instead of the real cycle span 21st..20th (31/28/31/30/31/30), so LOP
-- (gross / cycle_days x lop_days) used the wrong divisor. Recompute LOP, total deductions and
-- net pay on payroll_records and the matching payslips, then refresh run totals.
-- Idempotent: only rows whose stored cycle_days differs from the run's real span are touched,
-- and cycle_days is set to the span, so a second run changes nothing. TDS/PF/ESI/PT unchanged.

CREATE TEMP TABLE _lop_fix ON COMMIT DROP AS
SELECT r.id AS record_id, r.employee_id, r.month, r.year,
       r.cycle_days AS old_days,
       (run.cycle_end - run.cycle_start + 1) AS new_days,
       COALESCE(r.lop_amount, 0) AS old_lop,
       CASE WHEN COALESCE(r.lop_days, 0) > 0
            THEN ROUND((COALESCE(r.gross_earnings, 0) * r.lop_days / (run.cycle_end - run.cycle_start + 1))::numeric, 2)
            ELSE 0 END AS new_lop
FROM payroll_records r
JOIN payroll_runs run ON run.id = r.run_id
WHERE run.status = 'PAID'
  AND run.cycle_start IS NOT NULL AND run.cycle_end IS NOT NULL
  AND r.cycle_days IS NOT NULL
  AND r.cycle_days <> (run.cycle_end - run.cycle_start + 1);

UPDATE payslips p
SET lop_deduction = f.new_lop,
    lop = f.new_lop,
    total_deductions = COALESCE(p.total_deductions, 0) - f.old_lop + f.new_lop,
    net_pay = COALESCE(p.net_pay, 0) + f.old_lop - f.new_lop,
    net_salary = COALESCE(p.net_salary, 0) + f.old_lop - f.new_lop,
    calendar_days = CASE WHEN p.calendar_days = f.old_days THEN f.new_days ELSE p.calendar_days END,
    total_calendar_days_in_period = CASE WHEN p.total_calendar_days_in_period IS NOT NULL
                                         THEN f.new_days ELSE NULL END
FROM _lop_fix f
WHERE p.employee_id = f.employee_id AND p.month = f.month AND p.year = f.year
  AND p.status = 'PAID';

UPDATE payroll_records r
SET lop_amount = f.new_lop,
    total_deductions = COALESCE(r.total_deductions, 0) - f.old_lop + f.new_lop,
    net_pay = COALESCE(r.net_pay, 0) + f.old_lop - f.new_lop,
    net_gross_after_lop = COALESCE(r.gross_earnings, 0) - f.new_lop,
    cycle_days = f.new_days
FROM _lop_fix f
WHERE r.id = f.record_id;

UPDATE payroll_runs run
SET total_deductions = agg.ded, total_net = agg.net, total_net_pay = agg.net
FROM (
    SELECT run_id, SUM(total_deductions) AS ded, SUM(net_pay) AS net
    FROM payroll_records
    WHERE run_id IN (SELECT DISTINCT r.run_id FROM payroll_records r JOIN _lop_fix f ON f.record_id = r.id)
    GROUP BY run_id
) agg
WHERE run.id = agg.run_id;
