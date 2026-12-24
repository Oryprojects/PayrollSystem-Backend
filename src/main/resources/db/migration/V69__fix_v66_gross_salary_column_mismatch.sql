-- ══════════════════════════════════════════════════════════════════
-- V69__fix_v66_gross_salary_column_mismatch.sql
-- V66 upserted Jan-Jul 2026 payroll data for the 6 canonical employees.
-- Its ON CONFLICT DO UPDATE only touched (employee_name, gross_salary,
-- net_pay, status) — but the Payslip JPA entity's netSalary/pf fields map
-- to the net_salary/pf columns, not the legacy net_pay/pf_employee
-- columns V66 wrote to (V3__payroll_module.sql created both; only the
-- net_salary/pf pair was ever wired to Java). So V66's net_pay write was
-- silently invisible to the app, while its gross_salary write DID land
-- (grossSalary maps straight to that column) — for any Jan-Jul 2026 row
-- that already existed from DataSeeder's real-engine backfill.
--
-- Net effect: for these rows, gross_salary now holds V66's flat
-- per-employee constant (e.g. 76660.80) while basic_salary + hra +
-- conveyance + medical + special_allowance (and net_salary /
-- total_deductions, untouched by V66) still reflect the real engine's
-- number (e.g. 80000.00) — a payslip whose own earnings lines don't sum
-- to its displayed Gross Total. Confirmed live via
-- GET /api/manager/team/payslips/EMP-2024-005: Jul 2026 showed
-- Gross ₹76,660.80 next to Basic+HRA+Conv+Medical+Special = ₹80,000.00
-- and a correct Net Take-Home of ₹78,000.00 (= 80000 - 2000 deductions).
--
-- Fix: recompute gross_salary from the row's own earnings components,
-- restoring internal consistency. Scoped to exactly the rows V66 could
-- have touched (the 6 canonical employees, Jan-Jul 2026) and only where
-- they actually disagree.
-- ══════════════════════════════════════════════════════════════════

UPDATE payslips
SET gross_salary = basic_salary + hra + COALESCE(da, 0) + conveyance + medical + special_allowance
                    + COALESCE(performance_allowance, 0) + COALESCE(arrears, 0) + COALESCE(bonus, 0)
WHERE employee_id IN ('EMP-2024-001','EMP-2024-002','EMP-2024-003','EMP-2024-004','EMP-2024-005','EMP-DEMO')
  AND year = 2026
  AND month IN ('January','February','March','April','May','June','July')
  AND gross_salary <> (basic_salary + hra + COALESCE(da, 0) + conveyance + medical + special_allowance
                        + COALESCE(performance_allowance, 0) + COALESCE(arrears, 0) + COALESCE(bonus, 0));
