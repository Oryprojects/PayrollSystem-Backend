-- V58: company_holidays was created (V24) with no audit trail, no soft delete,
-- and no protection against duplicate/garbage rows — a gap for a table that
-- feeds LOP and pay-date calculations directly (LopCalculator, PayPeriodCalculator,
-- SalaryDayCalculator). Bring it in line with the standard shape used by every
-- table added since (see employee_documents, V57): created/updated/deleted_at,
-- created_by/updated_by, version, and a CHECK on the type enum.

ALTER TABLE company_holidays
    ADD COLUMN IF NOT EXISTS created_at TIMESTAMP,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP,
    ADD COLUMN IF NOT EXISTS created_by VARCHAR(150),
    ADD COLUMN IF NOT EXISTS updated_by VARCHAR(150),
    ADD COLUMN IF NOT EXISTS version    INTEGER,
    ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMP;

UPDATE company_holidays
   SET created_at = COALESCE(created_at, CURRENT_TIMESTAMP),
       updated_at = COALESCE(updated_at, CURRENT_TIMESTAMP),
       version    = COALESCE(version, 0),
       type       = COALESCE(type, 'NATIONAL');

ALTER TABLE company_holidays
    ALTER COLUMN created_at SET DEFAULT CURRENT_TIMESTAMP,
    ALTER COLUMN created_at SET NOT NULL,
    ALTER COLUMN updated_at SET DEFAULT CURRENT_TIMESTAMP,
    ALTER COLUMN updated_at SET NOT NULL,
    ALTER COLUMN version    SET DEFAULT 0,
    ALTER COLUMN version    SET NOT NULL,
    ALTER COLUMN date       SET NOT NULL,
    ALTER COLUMN name       SET NOT NULL,
    ALTER COLUMN type       SET DEFAULT 'NATIONAL',
    ALTER COLUMN type       SET NOT NULL;

ALTER TABLE company_holidays
    DROP CONSTRAINT IF EXISTS chk_company_holidays_type;
ALTER TABLE company_holidays
    ADD CONSTRAINT chk_company_holidays_type CHECK (type IN ('NATIONAL', 'REGIONAL', 'COMPANY'));

-- One holiday per calendar date among the live (non-deleted) rows — the API
-- previously had no duplicate guard at all.
DROP INDEX IF EXISTS uq_company_holidays_date_active;
CREATE UNIQUE INDEX uq_company_holidays_date_active
    ON company_holidays (date)
    WHERE deleted_at IS NULL;
