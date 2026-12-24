-- ══════════════════════════════════════════════════════════════════
-- V10__fix_system_account_roles.sql
-- Permanent fix: ensure all 4 system accounts always have
-- the correct role in the database, regardless of past corruption.
-- Passwords are managed by DataSeeder (BCrypt) at runtime.
-- ══════════════════════════════════════════════════════════════════

-- Fix admin role
UPDATE users SET role = 'ADMIN', is_verified = TRUE
WHERE LOWER(email) = 'admin@oryfolks.com' AND role != 'ADMIN';

-- Fix hr role
UPDATE users SET role = 'HR', is_verified = TRUE
WHERE LOWER(email) = 'hr@oryfolks.com' AND role != 'HR';

-- Fix manager role
UPDATE users SET role = 'MANAGER', is_verified = TRUE
WHERE LOWER(email) = 'manager@oryfolks.com' AND role != 'MANAGER';

-- Fix employee role
UPDATE users SET role = 'EMPLOYEE', is_verified = TRUE
WHERE LOWER(email) = 'employee@oryfolks.com' AND role != 'EMPLOYEE';

-- Also fix by username in case email differs
UPDATE users SET role = 'ADMIN', is_verified = TRUE
WHERE LOWER(username) = 'admin' AND role != 'ADMIN';

UPDATE users SET role = 'HR', is_verified = TRUE
WHERE LOWER(username) = 'hr' AND role != 'HR';

UPDATE users SET role = 'MANAGER', is_verified = TRUE
WHERE LOWER(username) = 'manager' AND role != 'MANAGER';

UPDATE users SET role = 'EMPLOYEE', is_verified = TRUE
WHERE LOWER(username) = 'employee' AND role != 'EMPLOYEE';
