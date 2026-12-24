-- V35: full day-type breakdown on payroll attendance records.
-- pay_days and deduction_days are DERIVED (month days − LOP / = LOP) and are
-- not stored — the entity exposes them as computed JSON fields.
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS total_month_days INT;
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS week_off_days INT;
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS public_holiday_days INT;
