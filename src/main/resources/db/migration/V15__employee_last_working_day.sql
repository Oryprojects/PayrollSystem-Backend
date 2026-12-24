-- ═══════════════════════════════════════════════════════════════════════
-- V15: Add last_working_day to employees for mid-cycle termination pro-rata
-- When set, PayrollService pro-rates the employee's salary to their last
-- actual working day instead of paying for the full 26→25 cycle.
-- ═══════════════════════════════════════════════════════════════════════

ALTER TABLE employees ADD COLUMN IF NOT EXISTS last_working_day DATE;

COMMENT ON COLUMN employees.last_working_day IS
  'Set on resignation/termination. PayrollService uses this for mid-cycle pro-rata.
   NULL = still active (paid for full cycle). Not null = paid up to this date only.';
