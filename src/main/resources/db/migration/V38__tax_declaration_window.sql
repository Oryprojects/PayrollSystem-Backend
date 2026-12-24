-- Tax Regime Selection Workflow: admin-configurable global declaration window.
-- Employees may self-declare Old/New regime only while today falls inside
-- [tax_window_start, tax_window_end]; outside it (or once payroll has run for
-- the FY) the choice is locked and only an Admin override can change it.

ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS tax_window_start DATE;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS tax_window_end DATE;

-- Seed the current financial year's standard window (Apr 1 - Apr 25) so the
-- feature has a sensible, editable default out of the box.
UPDATE company_settings
   SET tax_window_start = COALESCE(tax_window_start,
         make_date(CASE WHEN EXTRACT(MONTH FROM CURRENT_DATE) >= 4
                        THEN EXTRACT(YEAR FROM CURRENT_DATE)::int
                        ELSE EXTRACT(YEAR FROM CURRENT_DATE)::int - 1 END, 4, 1)),
       tax_window_end   = COALESCE(tax_window_end,
         make_date(CASE WHEN EXTRACT(MONTH FROM CURRENT_DATE) >= 4
                        THEN EXTRACT(YEAR FROM CURRENT_DATE)::int
                        ELSE EXTRACT(YEAR FROM CURRENT_DATE)::int - 1 END, 4, 25));
