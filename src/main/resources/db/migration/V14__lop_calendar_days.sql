-- ═══════════════════════════════════════════════════════════════════════
-- V14: Standardize LOP formula to CALENDAR_DAYS across all tables
-- Removes WORKING_DAYS formula.
-- New formula (system-wide): LOP = Gross ÷ Total Calendar Days in Month × LOP Days
-- ═══════════════════════════════════════════════════════════════════════

-- 1. Update DEFAULT constraint on company_settings
ALTER TABLE company_settings
    ALTER COLUMN lop_calculation_method SET DEFAULT 'CALENDAR_DAYS';

-- 2. Migrate all existing company_settings rows
UPDATE company_settings
SET lop_calculation_method = 'CALENDAR_DAYS'
WHERE lop_calculation_method IS NULL
   OR lop_calculation_method IN ('WORKING_DAYS', 'FIXED_30');

-- 3. Migrate payslips.lop_calculation_method (column added by JPA auto-DDL — guard with IF EXISTS)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'payslips' AND column_name = 'lop_calculation_method'
    ) THEN
        UPDATE payslips
        SET lop_calculation_method = 'CALENDAR_DAYS'
        WHERE lop_calculation_method IS NULL
           OR lop_calculation_method IN ('WORKING_DAYS', 'FIXED_30');
    END IF;
END $$;

-- 4. Migrate company_payroll_settings.lop_formula (added by JPA auto-DDL — guard with IF EXISTS)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_name = 'company_payroll_settings'
    ) THEN
        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_name = 'company_payroll_settings' AND column_name = 'lop_formula'
        ) THEN
            UPDATE company_payroll_settings
            SET lop_formula = 'CALENDAR_DAYS'
            WHERE lop_formula IS NULL
               OR lop_formula IN ('WORKING_DAYS', 'FIXED_30');

            ALTER TABLE company_payroll_settings
                ALTER COLUMN lop_formula SET DEFAULT 'CALENDAR_DAYS';
        END IF;
    END IF;
END $$;
