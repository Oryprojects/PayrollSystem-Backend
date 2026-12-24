-- Raise eligibility policy (2026-12-13). All three settings start at the company's current practice: no raise during
-- probation, and appraisals fall due on each person's own anniversary.
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS raise_during_probation BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS appraisal_model VARCHAR(20) NOT NULL DEFAULT 'ANNIVERSARY';
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS appraisal_month INTEGER NOT NULL DEFAULT 4;

-- HR's one-off exception for one person on probation; cleared when a raise is approved under it.
ALTER TABLE employees ADD COLUMN IF NOT EXISTS raise_exception_reason VARCHAR(500);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS raise_exception_by VARCHAR(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS raise_exception_at TIMESTAMP;
