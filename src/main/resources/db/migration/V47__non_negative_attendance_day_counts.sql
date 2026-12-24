-- CALC-UI-001: the Attendance table accepted and saved negative LOP values
-- (e.g. -1), which inflated derived pay days (month days - lop_days) past the
-- calendar month. Service-layer validation now rejects negatives; these CHECK
-- constraints are the database backstop so no future write path can regress.

-- Clamp any rows that slipped in while the bug was live, otherwise adding the
-- constraints would fail.
UPDATE payroll_attendance_records SET lop_days     = 0 WHERE lop_days     < 0;
UPDATE payroll_attendance_records SET present_days = 0 WHERE present_days < 0;
UPDATE payroll_attendance_records SET absent_days  = 0 WHERE absent_days  < 0;

ALTER TABLE payroll_attendance_records
    ADD CONSTRAINT chk_par_lop_days_non_negative
    CHECK (lop_days IS NULL OR lop_days >= 0);

ALTER TABLE payroll_attendance_records
    ADD CONSTRAINT chk_par_present_days_non_negative
    CHECK (present_days IS NULL OR present_days >= 0);

ALTER TABLE payroll_attendance_records
    ADD CONSTRAINT chk_par_absent_days_non_negative
    CHECK (absent_days IS NULL OR absent_days >= 0);
