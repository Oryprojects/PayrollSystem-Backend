-- Found 2026-09-11: a half-day ("HL") attendance code is meant to split exactly
-- 0.5 into present days and 0.5 into LOP days. present_days/lop_days were INTEGER,
-- so the application code had to round the 0.5 away somewhere — one sync path
-- rounded BOTH sides up independently (double-crediting a lone half-day as a full
-- present day AND a full LOP day, overcharging the employee's pay by an extra
-- half-day's deduction); another path integer-divided halfDays/2 and credited
-- nothing at all to present. Widen both columns to fractional so a half-day LOP
-- is stored and paid as exactly 0.5, never rounded or dropped.

ALTER TABLE payroll_attendance_records
    ALTER COLUMN present_days TYPE double precision USING present_days::double precision;

ALTER TABLE payroll_attendance_records
    ALTER COLUMN lop_days TYPE double precision USING lop_days::double precision;

ALTER TABLE payslips
    ALTER COLUMN lop_days TYPE double precision USING lop_days::double precision;
