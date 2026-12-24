-- ══════════════════════════════════════════════════════════════════
-- V8__cleanup_employee_duplicate_fields.sql
-- Migrate data from old columns to canonical columns, then drop old
-- ══════════════════════════════════════════════════════════════════

-- Step 1: Copy data from old columns to canonical columns (where canonical is null)
UPDATE employees SET date_of_birth   = dob              WHERE date_of_birth IS NULL AND dob IS NOT NULL;
UPDATE employees SET aadhaar_number  = aadhar_number    WHERE aadhaar_number IS NULL AND aadhar_number IS NOT NULL;
UPDATE employees SET pan_number      = pan              WHERE pan_number IS NULL AND pan IS NOT NULL;
UPDATE employees SET bank_account_number = bank_account WHERE bank_account_number IS NULL AND bank_account IS NOT NULL;
UPDATE employees SET ifsc_code       = ifsc             WHERE ifsc_code IS NULL AND ifsc IS NOT NULL;

-- Step 2: Drop old duplicate columns
ALTER TABLE employees DROP COLUMN IF EXISTS dob;
ALTER TABLE employees DROP COLUMN IF EXISTS aadhar_number;
ALTER TABLE employees DROP COLUMN IF EXISTS pan;
ALTER TABLE employees DROP COLUMN IF EXISTS bank_account;
ALTER TABLE employees DROP COLUMN IF EXISTS ifsc;
ALTER TABLE employees DROP COLUMN IF EXISTS account_number;
ALTER TABLE employees DROP COLUMN IF EXISTS bank_account_number_old;
