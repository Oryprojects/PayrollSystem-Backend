-- ══════════════════════════════════════════════════════════════════════════════
-- V12__approvals_schema_fix.sql
-- Fix profile_update_requests column names to match Java model.
-- Add employee_name + reason columns for richer display.
-- ══════════════════════════════════════════════════════════════════════════════

-- Rename legacy columns to match the Java model @Column annotations
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name='profile_update_requests' AND column_name='old_value') THEN
        ALTER TABLE profile_update_requests RENAME COLUMN old_value TO current_value;
    END IF;

    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name='profile_update_requests' AND column_name='new_value') THEN
        ALTER TABLE profile_update_requests RENAME COLUMN new_value TO requested_value;
    END IF;

    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name='profile_update_requests' AND column_name='review_notes') THEN
        ALTER TABLE profile_update_requests RENAME COLUMN review_notes TO remarks;
    END IF;
END $$;

-- Add employee_name so we can display name without a JOIN
ALTER TABLE profile_update_requests
    ADD COLUMN IF NOT EXISTS employee_name VARCHAR(255);

-- Add field_display_name for human-readable label (e.g. "Phone Number" vs "phone")
ALTER TABLE profile_update_requests
    ADD COLUMN IF NOT EXISTS field_display_name VARCHAR(255);

-- Ensure reason column exists (for employee's explanation)
ALTER TABLE profile_update_requests
    ADD COLUMN IF NOT EXISTS reason TEXT;

-- Normalise status default to 'Pending' (sentence-case, consistent with Java model)
ALTER TABLE profile_update_requests
    ALTER COLUMN status SET DEFAULT 'Pending';

-- Add loan_type to loan_advances if missing (used in approval display)
ALTER TABLE loan_advances
    ADD COLUMN IF NOT EXISTS loan_type VARCHAR(50) DEFAULT 'Salary Advance';

-- Add missing columns to payroll_runs
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS initiated_by VARCHAR(255);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS approved_by VARCHAR(255);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP;

-- Index for fast pending-count queries
CREATE INDEX IF NOT EXISTS idx_loan_advances_status ON loan_advances(status);
CREATE INDEX IF NOT EXISTS idx_payroll_runs_status ON payroll_runs(status);
