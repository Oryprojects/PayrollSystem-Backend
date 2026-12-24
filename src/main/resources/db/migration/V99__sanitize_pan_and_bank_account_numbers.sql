-- V99__sanitize_pan_and_bank_account_numbers.sql
-- Enforce standard Indian PAN format structure (10 characters: ABCDE1234F)
-- and bank account number restriction (9 to 18 digits, numbers only).

-- 1. Sanitize PAN number: uppercase, remove non-alphanumeric, and truncate to 10 characters if overflowed
UPDATE employees
SET pan_number = SUBSTRING(UPPER(REGEXP_REPLACE(pan_number, '[^A-Za-z0-9]', '', 'g')) FROM 1 FOR 10)
WHERE pan_number IS NOT NULL AND LENGTH(pan_number) > 10;

-- Clean any remaining invalid characters in PAN
UPDATE employees
SET pan_number = UPPER(REGEXP_REPLACE(pan_number, '[^A-Za-z0-9]', '', 'g'))
WHERE pan_number IS NOT NULL AND pan_number ~ '[^A-Za-z0-9]';

-- 2. Sanitize bank account number: numbers only, truncate to 18 digits if overflowed
UPDATE employees
SET bank_account_number = SUBSTRING(REGEXP_REPLACE(bank_account_number, '[^0-9]', '', 'g') FROM 1 FOR 18)
WHERE bank_account_number IS NOT NULL AND (bank_account_number ~ '[^0-9]' OR LENGTH(bank_account_number) > 18);
