-- V92__fix_employee_salary_and_sanitize_numbers.sql
-- 1. Fix Manisha Bathala's (EMP-2026-001) salary which was corrupted to 1082026 due to legacy join date shift
UPDATE employees
SET salary = 15000.00,
    annual_ctc = 180000.00,
    aadhaar_number = '786789012346',
    pan_number = 'GHRPB7890G',
    pf_number = 'AP/NLR/0011228/006',
    uan = '100200300406',
    bank_name = 'HDFC Bank',
    bank_account_number = '50100234567806',
    ifsc_code = 'HDFC0001234',
    account_type = 'Savings',
    emergency_contact = '9701099006',
    emergency_contact_name = 'Lakshmi Bathala',
    emergency_contact_phone = '9701099006',
    relationship = 'Mother',
    gender = 'Female',
    status = 'Active',
    work_state = 'Andhra Pradesh',
    work_location = 'Nellore'
WHERE employee_id = 'EMP-2026-001';

-- 2. Sanitize Aadhaar numbers: remove any whitespace or internal spaces
UPDATE employees
SET aadhaar_number = REGEXP_REPLACE(aadhaar_number, '\s+', '', 'g')
WHERE aadhaar_number LIKE '% %';

-- 3. Sanitize Bank Account numbers: remove any whitespace or internal spaces
UPDATE employees
SET bank_account_number = REGEXP_REPLACE(bank_account_number, '\s+', '', 'g')
WHERE bank_account_number LIKE '% %';

-- 4. Restrict Emergency Contact numbers: strip non-digits (remove any alphabets, symbols, spaces)
UPDATE employees
SET emergency_contact_phone = REGEXP_REPLACE(emergency_contact_phone, '[^0-9]', '', 'g')
WHERE emergency_contact_phone IS NOT NULL AND emergency_contact_phone ~ '[^0-9]';

UPDATE employees
SET emergency_contact = REGEXP_REPLACE(emergency_contact, '[^0-9]', '', 'g')
WHERE emergency_contact IS NOT NULL AND emergency_contact ~ '[^0-9]';

-- 5. If emergency_contact is empty or invalid after stripping, populate from emergency_contact_phone
UPDATE employees
SET emergency_contact = emergency_contact_phone
WHERE emergency_contact_phone IS NOT NULL
  AND emergency_contact_phone ~ '^[6-9][0-9]{9}$'
  AND (emergency_contact IS NULL OR TRIM(emergency_contact) = '' OR LENGTH(emergency_contact) < 10);

-- 6. Clean up work_location where an email address was mistakenly stored
UPDATE employees
SET work_location = 'Nellore'
WHERE work_location LIKE '%@%';
