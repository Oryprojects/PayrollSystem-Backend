-- DataSeeder used to invent "Locked" payslips for every month up to last month, including a month
-- whose payroll run had not been processed yet (e.g. September while its run was still DRAFT).
-- They appeared on Team Payslips with no attendance behind them, and generate-payslips skips
-- Locked rows, so a real run would never have refreshed them. Remove only those orphans: payslips
-- for months AFTER the newest PAID run that have no payroll run PAID. Idempotent.
DELETE FROM payslips p
WHERE p.status = 'Locked'
  AND to_date(p.month || ' ' || p.year, 'FMMonth YYYY') >
      (SELECT date_trunc('month', MAX(r.cycle_end))::date FROM payroll_runs r WHERE r.status = 'PAID')
  AND NOT EXISTS (SELECT 1 FROM payroll_runs r2
                  WHERE r2.month = p.month AND r2.year = p.year AND r2.status = 'PAID');
