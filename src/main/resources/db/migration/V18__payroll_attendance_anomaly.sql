-- V18: Add anomaly tracking to payroll_attendance_records
ALTER TABLE payroll_attendance_records
    ADD COLUMN IF NOT EXISTS anomaly        BOOLEAN DEFAULT FALSE;

ALTER TABLE payroll_attendance_records
    ADD COLUMN IF NOT EXISTS anomaly_reason TEXT;
