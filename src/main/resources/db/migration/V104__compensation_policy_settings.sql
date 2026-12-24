-- V104: the company's own figures for compensation requests, set by Admin in Settings > Payroll.
--
--   compensation_approval_threshold       what one employee can have coming for one pay month from managers' requests, all together,
--                                         before HR has to approve (a request that takes the total above it goes to HR)
--   compensation_max_bonuses_per_year     bonuses one person can have in a financial year (0 = no limit)
--   compensation_max_raises_per_year      raises one person can have start in a financial year (0 = no limit)
--
-- NULL means Admin has not saved a figure: the built-in default applies (app.compensation.* in application.properties, or the
-- COMPENSATION_* environment variables), which is how the system has always run. So this migration changes nothing until Admin
-- saves a figure, and Settings can say which figures are still only the starting values.
--
-- The checks repeat what the service enforces (a typo like 2500000000 must not reach the table by a second route). They only
-- limit what can be WRITTEN; nothing reads a column in a way that a missing or out-of-range value could break.
ALTER TABLE company_settings
    ADD COLUMN IF NOT EXISTS compensation_approval_threshold NUMERIC(15,2)
        CHECK (compensation_approval_threshold IS NULL
               OR (compensation_approval_threshold >= 0 AND compensation_approval_threshold <= 10000000));

ALTER TABLE company_settings
    ADD COLUMN IF NOT EXISTS compensation_max_bonuses_per_year INTEGER
        CHECK (compensation_max_bonuses_per_year IS NULL
               OR compensation_max_bonuses_per_year BETWEEN 0 AND 12);

ALTER TABLE company_settings
    ADD COLUMN IF NOT EXISTS compensation_max_raises_per_year INTEGER
        CHECK (compensation_max_raises_per_year IS NULL
               OR compensation_max_raises_per_year BETWEEN 0 AND 12);
