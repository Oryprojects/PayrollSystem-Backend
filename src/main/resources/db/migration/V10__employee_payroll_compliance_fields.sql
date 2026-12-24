-- ═══════════════════════════════════════════════════════════════════════
-- V10: Add payroll-compliance fields to employees table
-- ═══════════════════════════════════════════════════════════════════════

-- PERSONAL
ALTER TABLE employees ADD COLUMN IF NOT EXISTS marital_status VARCHAR(20);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS nationality    VARCHAR(30) DEFAULT 'Indian';

-- EMPLOYMENT
ALTER TABLE employees ADD COLUMN IF NOT EXISTS probation_end_date DATE;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS work_state          VARCHAR(50);

-- COMPENSATION
ALTER TABLE employees ADD COLUMN IF NOT EXISTS annual_ctc     NUMERIC(12, 2);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS tax_regime     VARCHAR(10) DEFAULT 'New';
ALTER TABLE employees ADD COLUMN IF NOT EXISTS variable_pay_pct NUMERIC(5, 2);

-- STATUTORY IDs
ALTER TABLE employees ADD COLUMN IF NOT EXISTS uan         VARCHAR(20);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS esi_number  VARCHAR(30);

-- BANK
ALTER TABLE employees ADD COLUMN IF NOT EXISTS account_type VARCHAR(20) DEFAULT 'Savings';

-- EMERGENCY
ALTER TABLE employees ADD COLUMN IF NOT EXISTS emergency_contact_name  VARCHAR(100);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS emergency_contact_phone VARCHAR(15);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS relationship            VARCHAR(30);

-- ═══════════════════════════════════════════════════════════════════════
-- Populate existing 5 employees with values from Excel v3 template
-- ═══════════════════════════════════════════════════════════════════════

-- EMP001 Venkata Ramana
UPDATE employees SET
    marital_status = 'Married',
    nationality = 'Indian',
    probation_end_date = '2023-10-01',
    work_state = 'Andhra Pradesh',
    annual_ctc = 266400,
    tax_regime = 'New',
    variable_pay_pct = 10,
    uan = '100234560001',
    account_type = 'Savings',
    emergency_contact_name = 'Sunitha Ramana',
    emergency_contact_phone = '9876543901',
    relationship = 'Spouse'
WHERE employee_id = 'EMP001';

-- EMP002 Lakshmi Prasad
UPDATE employees SET
    marital_status = 'Married',
    nationality = 'Indian',
    probation_end_date = '2023-12-15',
    work_state = 'Andhra Pradesh',
    annual_ctc = 300000,
    tax_regime = 'Old',
    variable_pay_pct = 8,
    uan = '100234560002',
    account_type = 'Savings',
    emergency_contact_name = 'Ravi Prasad',
    emergency_contact_phone = '9876543902',
    relationship = 'Spouse'
WHERE employee_id = 'EMP002';

-- EMP003 Suresh Kumar
UPDATE employees SET
    marital_status = 'Married',
    nationality = 'Indian',
    probation_end_date = '2022-07-01',
    work_state = 'Andhra Pradesh',
    annual_ctc = 540000,
    tax_regime = 'Old',
    variable_pay_pct = 20,
    uan = '100234560003',
    account_type = 'Savings',
    emergency_contact_name = 'Anita Kumar',
    emergency_contact_phone = '9876543903',
    relationship = 'Spouse'
WHERE employee_id = 'EMP003';

-- EMP004 Priya Dharshini (probation status, ESI applicable - gross <= 21k)
UPDATE employees SET
    marital_status = 'Single',
    nationality = 'Indian',
    probation_end_date = '2025-03-01',
    work_state = 'Andhra Pradesh',
    annual_ctc = 240000,
    tax_regime = 'New',
    variable_pay_pct = 5,
    uan = '100234560004',
    esi_number = '1234567890',
    account_type = 'Savings',
    emergency_contact_name = 'Rajeshwari Dharshini',
    emergency_contact_phone = '9876543904',
    relationship = 'Parent'
WHERE employee_id = 'EMP004';

-- EMP005 Mohammed Kareem
UPDATE employees SET
    marital_status = 'Married',
    nationality = 'Indian',
    probation_end_date = '2024-05-01',
    work_state = 'Andhra Pradesh',
    annual_ctc = 360000,
    tax_regime = 'New',
    variable_pay_pct = 12,
    uan = '100234560005',
    account_type = 'Savings',
    emergency_contact_name = 'Ayesha Kareem',
    emergency_contact_phone = '9876543905',
    relationship = 'Spouse'
WHERE employee_id = 'EMP005';
