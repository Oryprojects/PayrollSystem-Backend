-- ══════════════════════════════════════════════════════════════════
-- V70__recompute_payroll_run_totals_from_payslips.sql
-- V66/V67 hardcoded the SAME total_gross_pay/total_net_pay/total_deductions
-- (445253.40 / 399002.98 / 46250.42) on every PAID run from Jan-Jul 2026,
-- even though the underlying payslips (the real source of truth, and the
-- ones V69 just corrected) have LOP — and therefore net pay — that varies
-- month to month per employee. A monthly payroll summary that never
-- changes despite real attendance variation is itself wrong data.
--
-- Recompute each PAID Jan-Jul 2026 run's totals as the actual sum across
-- its 6 payslips, now that V69 has fixed gross_salary to match each
-- payslip's own earnings breakdown.
-- ══════════════════════════════════════════════════════════════════

UPDATE payroll_runs pr
SET total_gross = agg.gross_sum,
    total_net = agg.net_sum,
    total_deductions = agg.deductions_sum,
    total_gross_pay = agg.gross_sum,
    total_net_pay = agg.net_sum
FROM (
    SELECT month, year,
           SUM(gross_salary)     AS gross_sum,
           SUM(net_salary)       AS net_sum,
           SUM(total_deductions) AS deductions_sum
    FROM payslips
    WHERE employee_id IN ('EMP-2024-001','EMP-2024-002','EMP-2024-003','EMP-2024-004','EMP-2024-005','EMP-DEMO')
      AND year = 2026
      AND month IN ('January','February','March','April','May','June','July')
    GROUP BY month, year
) agg
WHERE pr.month = agg.month AND pr.year = agg.year;
