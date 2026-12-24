-- Fix bug found 2026-08-21: the Settings > Attendance tab's Work Days chips and
-- Half-Day Cutoff dropdown write workDays/halfDayCutoff into the shared settings PUT
-- payload, but company_settings had no matching columns and CompanySettings (bound
-- directly as the request body) had no such fields — Jackson's default
-- fail-on-unknown-properties meant saving Settings after touching either control threw
-- an UnrecognizedPropertyException, failing the ENTIRE settings save (one shared PUT
-- for all tabs), not just the Attendance tab.
--
-- Note: neither column is read by any computation yet (LopCalculator/PayPeriodCalculator
-- hardcode Mon-Fri per REDESIGN.md §3.4, a deliberate fixed rule) — these persist the
-- admin's input honestly, same as several other Settings fields that are UI-editable but
-- not yet wired into payroll math. Wiring "custom working days" into LOP/attendance
-- calculation would be a real product decision, not made here.

ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS work_days VARCHAR(100);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS half_day_cutoff VARCHAR(5);
