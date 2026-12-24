-- DataSeeder also invented "Locked" payslips for employees a PAID run never paid (demo logins, late
-- joiners) inside months that PAID runs cover. They inflate Team Payslips / the employee's own history
-- while the run's Payroll Summary, attendance and bank file know nothing about them.
-- Remove only: status 'Locked' (seeded; real runs end with PAID-run records), month covered by a PAID run,
-- and the employee has no payroll_records row for that month. Idempotent.
DELETE FROM payslips p
WHERE p.status = 'Locked'
  AND EXISTS (SELECT 1 FROM payroll_runs r
              WHERE r.month = p.month AND r.year = p.year AND r.status = 'PAID')
  AND NOT EXISTS (SELECT 1 FROM payroll_records rec
                  WHERE rec.employee_id = p.employee_id AND rec.month = p.month AND rec.year = p.year);
