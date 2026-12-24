-- ══════════════════════════════════════════════════════════════════
-- V9__employee_id_nullable.sql
-- Drop the NOT NULL constraint from employee_id so the backend can
-- auto-generate it after the initial insert.
-- ══════════════════════════════════════════════════════════════════

ALTER TABLE employees ALTER COLUMN employee_id DROP NOT NULL;
