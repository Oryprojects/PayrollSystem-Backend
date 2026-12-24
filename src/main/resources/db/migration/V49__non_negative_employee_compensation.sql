-- Completes the CALC-UI-001 hardening series (V47 attendance, V48 payslips):
-- EmployeeService now rejects negative salary / annual CTC, and this is the
-- database backstop so no other write path can regress.
--
-- Unlike V47/V48 there is NO data clamp here: employee compensation is never
-- rewritten by a migration. Instead the constraint is added NOT VALID (new and
-- updated rows are enforced immediately; existing rows are left untouched) and
-- then validated only if the full table — including soft-deleted rows the API
-- does not show — is already clean. If a legacy row ever violated, the
-- constraint stays enforced-for-new-writes and a WARNING is raised instead of
-- failing the boot; fix the row, then run:
--   ALTER TABLE employees VALIDATE CONSTRAINT <name>;

ALTER TABLE employees
    ADD CONSTRAINT chk_employees_salary_non_negative
    CHECK (salary IS NULL OR salary >= 0) NOT VALID;

ALTER TABLE employees
    ADD CONSTRAINT chk_employees_annual_ctc_non_negative
    CHECK (annual_ctc IS NULL OR annual_ctc >= 0) NOT VALID;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM employees WHERE salary < 0) THEN
        ALTER TABLE employees VALIDATE CONSTRAINT chk_employees_salary_non_negative;
    ELSE
        RAISE WARNING 'employees.salary has negative legacy rows — constraint left NOT VALID; fix the data, then VALIDATE CONSTRAINT chk_employees_salary_non_negative';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM employees WHERE annual_ctc < 0) THEN
        ALTER TABLE employees VALIDATE CONSTRAINT chk_employees_annual_ctc_non_negative;
    ELSE
        RAISE WARNING 'employees.annual_ctc has negative legacy rows — constraint left NOT VALID; fix the data, then VALIDATE CONSTRAINT chk_employees_annual_ctc_non_negative';
    END IF;
END $$;
