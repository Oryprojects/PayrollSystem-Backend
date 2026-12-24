-- Management decision 2026-07-22: retire the WORKING_DAYS and FIXED_30 LOP
-- divisor options. CALENDAR_DAYS is the only approved formula going forward —
-- backfill any stragglers, then lock the column with a CHECK constraint so it
-- can never drift back to a retired value.

UPDATE company_settings
   SET lop_formula = 'CALENDAR_DAYS'
 WHERE lop_formula IS NULL
    OR lop_formula <> 'CALENDAR_DAYS';

ALTER TABLE company_settings
    ALTER COLUMN lop_formula SET DEFAULT 'CALENDAR_DAYS';

ALTER TABLE company_settings
    ADD CONSTRAINT chk_company_settings_lop_formula_calendar_only
    CHECK (lop_formula = 'CALENDAR_DAYS');
