-- V39: Fix attendance_audit_log FK cascade + update employee records to new names/emails
-- ──────────────────────────────────────────────────────────────────────────────────────

-- 1. Fix attendance_audit_log.run_id FK: change to ON DELETE CASCADE so deleting a
--    payroll run automatically removes its audit trail rows (avoids FK violation).
ALTER TABLE attendance_audit_log
    DROP CONSTRAINT IF EXISTS attendance_audit_log_run_id_fkey;

ALTER TABLE attendance_audit_log
    ADD CONSTRAINT attendance_audit_log_run_id_fkey
        FOREIGN KEY (run_id) REFERENCES payroll_runs(id) ON DELETE CASCADE;

-- 2. Update employee records to reflect the latest real employee data.
--    Matched by employee_id (stable key); email + name updated to new values.
UPDATE employees SET
    name              = 'Siva Kumar Chundru',
    email             = 'c.siva@oryfolks.com',
    department        = 'Engineering',
    designation       = 'Senior Software Engineer',
    role              = 'Senior Software Engineer',
    status            = 'Active'
WHERE employee_id = 'EMP-2024-001'
  AND (name = 'Venkata Ramana' OR email = 'venkata.ramana@oryfolks.com');

UPDATE employees SET
    name              = 'Rahul Ravula',
    email             = 'r.rahul@oryfolks.com',
    department        = 'Human Resources',
    designation       = 'HR Manager',
    role              = 'HR Manager',
    status            = 'Active'
WHERE employee_id = 'EMP-2024-002'
  AND (name = 'Lakshmi Prasad' OR email = 'lakshmi.prasad@oryfolks.com');

UPDATE employees SET
    name              = 'Raviteja Chinnipireddy',
    email             = 'c.raviteja@oryfolks.com',
    department        = 'Finance',
    designation       = 'Finance Lead',
    role              = 'Finance Lead',
    status            = 'Active'
WHERE employee_id = 'EMP-2024-003'
  AND (name = 'Suresh Kumar' OR email = 'suresh.kumar@oryfolks.com');

UPDATE employees SET
    name              = 'Thanusree Challagundla',
    email             = 'c.thanusree@oryfolks.com',
    department        = 'Engineering',
    designation       = 'QA Engineer',
    role              = 'QA Engineer',
    status            = 'Active'
WHERE employee_id = 'EMP-2024-004'
  AND (name = 'Priya Dharshini' OR email = 'priya.dharshini@oryfolks.com');

UPDATE employees SET
    name              = 'Neelakant Chandrasekhar Ullagaddi',
    email             = 'u.neelakant@oryfolks.com',
    department        = 'Sales',
    designation       = 'Sales Manager',
    role              = 'Sales Manager',
    status            = 'Active'
WHERE employee_id = 'EMP-2024-005'
  AND (name = 'Mohammed Kareem' OR email = 'mohammed.kareem@oryfolks.com');

-- 3. Update attendance_records.employee_name to match the new names (display only field).
UPDATE attendance_records SET employee_name = 'Siva Kumar Chundru'
WHERE employee_id = 'EMP-2024-001' AND (employee_name = 'Venkata Ramana' OR employee_name IS NULL);

UPDATE attendance_records SET employee_name = 'Rahul Ravula'
WHERE employee_id = 'EMP-2024-002' AND (employee_name = 'Lakshmi Prasad' OR employee_name IS NULL);

UPDATE attendance_records SET employee_name = 'Raviteja Chinnipireddy'
WHERE employee_id = 'EMP-2024-003' AND (employee_name = 'Suresh Kumar' OR employee_name IS NULL);

UPDATE attendance_records SET employee_name = 'Thanusree Challagundla'
WHERE employee_id = 'EMP-2024-004' AND (employee_name = 'Priya Dharshini' OR employee_name IS NULL);

UPDATE attendance_records SET employee_name = 'Neelakant Chandrasekhar Ullagaddi'
WHERE employee_id = 'EMP-2024-005' AND (employee_name = 'Mohammed Kareem' OR employee_name IS NULL);

-- 4. Update payroll_attendance_records.employee_name for the same reason.
UPDATE payroll_attendance_records SET employee_name = 'Siva Kumar Chundru'
WHERE employee_id = 'EMP-2024-001' AND (employee_name = 'Venkata Ramana' OR employee_name IS NULL);

UPDATE payroll_attendance_records SET employee_name = 'Rahul Ravula'
WHERE employee_id = 'EMP-2024-002' AND (employee_name = 'Lakshmi Prasad' OR employee_name IS NULL);

UPDATE payroll_attendance_records SET employee_name = 'Raviteja Chinnipireddy'
WHERE employee_id = 'EMP-2024-003' AND (employee_name = 'Suresh Kumar' OR employee_name IS NULL);

UPDATE payroll_attendance_records SET employee_name = 'Thanusree Challagundla'
WHERE employee_id = 'EMP-2024-004' AND (employee_name = 'Priya Dharshini' OR employee_name IS NULL);

UPDATE payroll_attendance_records SET employee_name = 'Neelakant Chandrasekhar Ullagaddi'
WHERE employee_id = 'EMP-2024-005' AND (employee_name = 'Mohammed Kareem' OR employee_name IS NULL);

-- 5. Update user login emails/usernames to match new employee emails.
--    The DataSeeder may have already created the new user accounts (c.siva, r.rahul, etc.)
--    on a previous boot. If so, delete the stale old accounts; otherwise rename them.

-- EMP-2024-001
DELETE FROM users WHERE (email = 'venkata.ramana@oryfolks.com' OR username = 'venkata.ramana')
  AND EXISTS (SELECT 1 FROM users WHERE username = 'c.siva');
UPDATE users SET email = 'c.siva@oryfolks.com', username = 'c.siva'
WHERE (email = 'venkata.ramana@oryfolks.com' OR username = 'venkata.ramana')
  AND NOT EXISTS (SELECT 1 FROM users WHERE username = 'c.siva');

-- EMP-2024-002
DELETE FROM users WHERE (email = 'lakshmi.prasad@oryfolks.com' OR username = 'lakshmi.prasad')
  AND EXISTS (SELECT 1 FROM users WHERE username = 'r.rahul');
UPDATE users SET email = 'r.rahul@oryfolks.com', username = 'r.rahul'
WHERE (email = 'lakshmi.prasad@oryfolks.com' OR username = 'lakshmi.prasad')
  AND NOT EXISTS (SELECT 1 FROM users WHERE username = 'r.rahul');

-- EMP-2024-003
DELETE FROM users WHERE (email = 'suresh.kumar@oryfolks.com' OR username = 'suresh.kumar')
  AND EXISTS (SELECT 1 FROM users WHERE username = 'c.raviteja');
UPDATE users SET email = 'c.raviteja@oryfolks.com', username = 'c.raviteja'
WHERE (email = 'suresh.kumar@oryfolks.com' OR username = 'suresh.kumar')
  AND NOT EXISTS (SELECT 1 FROM users WHERE username = 'c.raviteja');

-- EMP-2024-004
DELETE FROM users WHERE (email = 'priya.dharshini@oryfolks.com' OR username = 'priya.dharshini')
  AND EXISTS (SELECT 1 FROM users WHERE username = 'c.thanusree');
UPDATE users SET email = 'c.thanusree@oryfolks.com', username = 'c.thanusree'
WHERE (email = 'priya.dharshini@oryfolks.com' OR username = 'priya.dharshini')
  AND NOT EXISTS (SELECT 1 FROM users WHERE username = 'c.thanusree');

-- EMP-2024-005
DELETE FROM users WHERE (email = 'mohammed.kareem@oryfolks.com' OR username = 'mohammed.kareem')
  AND EXISTS (SELECT 1 FROM users WHERE username = 'u.neelakant');
UPDATE users SET email = 'u.neelakant@oryfolks.com', username = 'u.neelakant'
WHERE (email = 'mohammed.kareem@oryfolks.com' OR username = 'mohammed.kareem')
  AND NOT EXISTS (SELECT 1 FROM users WHERE username = 'u.neelakant');

