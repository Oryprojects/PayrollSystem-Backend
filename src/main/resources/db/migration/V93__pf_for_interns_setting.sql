-- BuG-003: PF was deducted for interns without checking eligibility. Interns are now PF-exempt unless this
-- company-level switch is turned on (Settings > Attendance > Probation Policy).
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pf_for_interns boolean DEFAULT false;
UPDATE company_settings SET pf_for_interns = false WHERE pf_for_interns IS NULL;
