-- An intern's probation runs alongside the internship, from the date of joining (owner's rule, 23-Dec-2026). When the
-- internship ends the app moves them to Full-Time by itself, on the role and Monthly Gross entered for them here.
-- Both are optional: an intern without them is moved by the manager's proposal and HR's approval, as before.
ALTER TABLE employees ADD COLUMN IF NOT EXISTS full_time_designation   VARCHAR(150);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS full_time_monthly_gross NUMERIC(15, 2);
