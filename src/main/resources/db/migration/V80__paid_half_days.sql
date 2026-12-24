-- Half-days come in two kinds: "HL" (other half LOP, counted in half_days) and "HP" (other half paid leave).
--  * paid_half_days: how many HP half-days there were (existing rows had no HP code -> 0).
--  * absent_days holds PAID LEAVE (HRMS "A" = allocated paid leave) = full A days + 0.5 per HP, so it must be
--    fractional. Widening INTEGER -> double precision keeps every existing value exactly.
ALTER TABLE payroll_attendance_records
    ADD COLUMN IF NOT EXISTS paid_half_days INTEGER NOT NULL DEFAULT 0;

ALTER TABLE payroll_attendance_records
    ALTER COLUMN absent_days TYPE double precision USING absent_days::double precision;
