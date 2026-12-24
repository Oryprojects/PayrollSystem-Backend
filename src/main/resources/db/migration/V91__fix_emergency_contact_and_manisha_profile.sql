-- V91__fix_emergency_contact_and_manisha_profile.sql
-- Fix emergency_contact column which historically held IFSC codes due to an older misaligned bulk upload,
-- and repair the shifted columns in Manisha Bathala's (EMP-2026-001) employee profile.

-- 1. For any employee whose emergency_contact is empty, an IFSC code (11 chars matching IFSC regex or equal to ifsc_code),
--    or a dash '-', populate emergency_contact from emergency_contact_phone if available.
UPDATE employees
SET emergency_contact = emergency_contact_phone
WHERE emergency_contact_phone IS NOT NULL
  AND TRIM(emergency_contact_phone) <> ''
  AND (
    emergency_contact IS NULL
    OR TRIM(emergency_contact) = ''
    OR TRIM(emergency_contact) = '-'
    OR emergency_contact ~ '^[A-Z]{4}0[A-Z0-9]{6}$'
    OR (ifsc_code IS NOT NULL AND emergency_contact = ifsc_code)
  );

-- 2. Clear out any remaining emergency_contact values that are still IFSC codes where phone is not available
UPDATE employees
SET emergency_contact = NULL
WHERE emergency_contact ~ '^[A-Z]{4}0[A-Z0-9]{6}$'
   OR (ifsc_code IS NOT NULL AND emergency_contact = ifsc_code);

-- 3. Fully repair Manisha Bathala (EMP-2026-001) profile fields shifted during legacy bulk upload
UPDATE employees
SET aadhaar_number = '786789012346',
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

-- 4. Ensure known real employees and demo employees have their canonical emergency contact set
UPDATE employees
SET emergency_contact = '9849099001',
    emergency_contact_name = 'Sita Ramana',
    emergency_contact_phone = '9849099001',
    relationship = 'Spouse'
WHERE employee_id = 'EMP-2024-001';

UPDATE employees
SET emergency_contact = '9848099002',
    emergency_contact_name = 'Radha Prasad',
    emergency_contact_phone = '9848099002',
    relationship = 'Spouse'
WHERE employee_id = 'EMP-2024-002';

UPDATE employees
SET emergency_contact = '9000099003',
    emergency_contact_name = 'Anjaneyulu Kumar',
    emergency_contact_phone = '9000099003',
    relationship = 'Father'
WHERE employee_id = 'EMP-2024-003';

UPDATE employees
SET emergency_contact = '7416099004',
    emergency_contact_name = 'Kavitha Dharshini',
    emergency_contact_phone = '7416099004',
    relationship = 'Mother'
WHERE employee_id = 'EMP-2024-004';

UPDATE employees
SET emergency_contact = '9701099005',
    emergency_contact_name = 'Ayesha Kareem',
    emergency_contact_phone = '9701099005',
    relationship = 'Spouse'
WHERE employee_id = 'EMP-2024-005';

UPDATE employees
SET emergency_contact = '9876500001',
    emergency_contact_name = 'Ramesh Sharma',
    emergency_contact_phone = '9876500001',
    relationship = 'Father'
WHERE employee_id = 'EMP-DEMO';

UPDATE employees
SET emergency_contact = '9800000002',
    emergency_contact_name = 'Admin Contact',
    emergency_contact_phone = '9800000002',
    relationship = 'Spouse'
WHERE employee_id = 'EMP-DEMO-ADMIN';

UPDATE employees
SET emergency_contact = '9800000012',
    emergency_contact_name = 'HR Contact',
    emergency_contact_phone = '9800000012',
    relationship = 'Parent'
WHERE employee_id = 'EMP-DEMO-HR';

UPDATE employees
SET emergency_contact = '9800000014',
    emergency_contact_name = 'HR2 Contact',
    emergency_contact_phone = '9800000014',
    relationship = 'Parent'
WHERE employee_id = 'EMP-DEMO-HR2';

UPDATE employees
SET emergency_contact = '9800000022',
    emergency_contact_name = 'Manager Contact',
    emergency_contact_phone = '9800000022',
    relationship = 'Spouse'
WHERE employee_id = 'EMP-DEMO-MGR';

UPDATE employees
SET emergency_contact = '9800000024',
    emergency_contact_name = 'Manager2 Contact',
    emergency_contact_phone = '9800000024',
    relationship = 'Spouse'
WHERE employee_id = 'EMP-DEMO-MGR2';

UPDATE employees
SET emergency_contact = '9000000002',
    emergency_contact_name = 'Demo Emergency Contact',
    emergency_contact_phone = '9000000002',
    relationship = 'Friend'
WHERE employee_id = 'EMP-DEMO-LOGIN';
