-- When a run is marked PAID the Admin now records the day the money went out and the bank's reference for it (the NEFT batch /
-- UTR number). Both are optional at the database level: runs paid before this have neither.
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS payment_date DATE;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS payment_reference VARCHAR(60);
