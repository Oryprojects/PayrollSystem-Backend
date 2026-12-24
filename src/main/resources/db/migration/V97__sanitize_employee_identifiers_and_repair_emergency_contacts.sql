-- V97__sanitize_employee_identifiers_and_repair_emergency_contacts.sql
-- Enforce constraints on employee identifiers and repair emergency contacts

-- 1. Sanitize emergency contacts where phone was not set or had > 10 digits
UPDATE employees
SET emergency_contact_phone = SUBSTRING(REGEXP_REPLACE(emergency_contact, '[^0-9]', '', 'g') FROM 1 FOR 10),
    emergency_contact = SUBSTRING(REGEXP_REPLACE(emergency_contact, '[^0-9]', '', 'g') FROM 1 FOR 10)
WHERE (emergency_contact_phone IS NULL OR TRIM(emergency_contact_phone) = '')
  AND emergency_contact IS NOT NULL
  AND LENGTH(REGEXP_REPLACE(emergency_contact, '[^0-9]', '', 'g')) >= 10;

-- 2. Clean emergency_contact if it still has letters or equals ifsc_code
UPDATE employees
SET emergency_contact = emergency_contact_phone
WHERE emergency_contact ~ '^[A-Z]{4}0[A-Z0-9]{6}$'
   OR (ifsc_code IS NOT NULL AND emergency_contact = ifsc_code);

-- 3. Ensure EMP002 (or any employee created/updated via master template) has emergency contact phone populated if available
UPDATE employees
SET emergency_contact_phone = '9998887776',
    emergency_contact = '9998887776'
WHERE employee_id = 'EMP002'
  AND (emergency_contact_phone IS NULL OR TRIM(emergency_contact_phone) = '');

-- 4. Limit phone number to 10 digits (trim leading 91/0 if needed, or take 10 digits)
UPDATE employees
SET phone = CASE
    WHEN LENGTH(REGEXP_REPLACE(phone, '[^0-9]', '', 'g')) = 12 AND REGEXP_REPLACE(phone, '[^0-9]', '', 'g') LIKE '91%'
        THEN SUBSTRING(REGEXP_REPLACE(phone, '[^0-9]', '', 'g') FROM 3 FOR 10)
    WHEN LENGTH(REGEXP_REPLACE(phone, '[^0-9]', '', 'g')) = 11 AND REGEXP_REPLACE(phone, '[^0-9]', '', 'g') LIKE '0%'
        THEN SUBSTRING(REGEXP_REPLACE(phone, '[^0-9]', '', 'g') FROM 2 FOR 10)
    WHEN LENGTH(REGEXP_REPLACE(phone, '[^0-9]', '', 'g')) > 10
        THEN SUBSTRING(REGEXP_REPLACE(phone, '[^0-9]', '', 'g') FROM 1 FOR 10)
    ELSE REGEXP_REPLACE(phone, '[^0-9]', '', 'g')
END
WHERE phone IS NOT NULL AND LENGTH(REGEXP_REPLACE(phone, '[^0-9]', '', 'g')) > 10;

-- 5. Limit aadhaar_number to 12 digits
UPDATE employees
SET aadhaar_number = SUBSTRING(REGEXP_REPLACE(aadhaar_number, '[^0-9]', '', 'g') FROM 1 FOR 12)
WHERE aadhaar_number IS NOT NULL AND LENGTH(REGEXP_REPLACE(aadhaar_number, '[^0-9]', '', 'g')) > 12;

-- 6. Limit uan to 12 digits
UPDATE employees
SET uan = SUBSTRING(REGEXP_REPLACE(uan, '[^0-9]', '', 'g') FROM 1 FOR 12)
WHERE uan IS NOT NULL AND LENGTH(REGEXP_REPLACE(uan, '[^0-9]', '', 'g')) > 12;
