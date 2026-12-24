-- V110: a manager can move an intern to Full-Time, with HR's approval.
--
-- It is a compensation request like a raise (kind INCREMENT), so HR decides it in the same place and the employee record changes
-- only on approval. A raise only needed the two CTCs; a conversion also changes the role, the employment type and the Monthly
-- Gross, whose proportion to CTC is not the intern's, so the request keeps the before and after of each. old/new_monthly_gross
-- are filled for ordinary raises too from now on, so an earlier month is priced on exactly what was in force then.

ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS old_monthly_gross   NUMERIC(15,2);
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS new_monthly_gross   NUMERIC(15,2);
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS old_designation     VARCHAR(150);
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS new_designation     VARCHAR(150);
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS old_employment_type VARCHAR(30);

-- Its own pay type, so it never counts against the yearly annual or promotion raise. manual = false: it is not offered in the
-- raise form and nobody edits its range; it has none (the manager proposes the pay, HR decides it).
INSERT INTO compensation_pay_types (code, kind, label, basis, min_value, max_value, max_per_year, manual, sort_order, note) VALUES
 ('INTERN_CONVERSION', 'INCREMENT', 'Intern to Full-Time', 'PERCENT_OF_CTC', 0, 100, 0, FALSE, 25,
  'An intern moved to Full-Time on performance, with the new role and pay. Proposed from the manager''s Compensation page.')
ON CONFLICT (code) DO NOTHING;
