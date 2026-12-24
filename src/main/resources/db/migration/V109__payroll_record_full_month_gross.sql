-- V109: the whole month's gross each payroll record was worked out on.
--
-- gross_earnings holds what the month earned, which for someone who joined or left part-way through it is only that share.
-- Working out the arrears of a raise, or whether a raise can still be reversed, needs the monthly pay the record was computed
-- on, and that cannot be read back from the share. NULL on records computed before this column: they are not back-filled,
-- because whether an old record was pro-rated cannot be told from its figures.

ALTER TABLE payroll_records
    ADD COLUMN IF NOT EXISTS full_month_gross NUMERIC(14,2);
