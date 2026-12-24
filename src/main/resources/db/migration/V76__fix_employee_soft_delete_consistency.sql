-- 2026-09-04: repair employees rows where deleted_at is populated but is_deleted was
-- never flipped to true. Found live on EMP-2024-005 (Neelakant Chandrasekhar
-- Ullagaddi) -- deleted_at showed 2026-07-14, is_deleted still read false, so every
-- "active roster" query in the app (ActiveRoster, EmployeeService's own Draft Box
-- listing) kept treating him as active for seven weeks after his real exit, and the
-- since-fixed cycle-blind roster resolution went on to pay him in the JUL/AUG 2026
-- PAID runs. Provenance of the original inconsistency wasn't tracked down (neither
-- EmployeeService.softDeleteEmployee nor .restoreEmployee, the only two application
-- code paths that touch these columns, can produce it -- both always set is_deleted
-- and deleted_at together) -- this migration only guarantees the two columns agree
-- going forward, it does not change deleted_at's value, so ActiveRoster's
-- termination-date-based cycle filtering (see ActiveRoster.employedDuringCycle)
-- keeps using the real 2026-07-14 exit date rather than resetting it.
UPDATE employees
SET is_deleted = TRUE
WHERE deleted_at IS NOT NULL
  AND (is_deleted IS NULL OR is_deleted = FALSE);

-- Also backfill last_working_day for this same employee. The column already existed
-- ("Last day physically worked -- set on resignation/termination for mid-cycle
-- pro-rata") but nothing ever wrote to it before EmployeeService.softDeleteEmployee
-- was updated (same session) to stamp it going forward -- so this row, deleted before
-- that change existed, would otherwise fall back to deleted_at's date in
-- ActiveRoster.employedDuringCycle. That fallback lands on the same conclusion here
-- (2026-07-14 and 2026-07-13 both precede every cycle from AUG 2026 onward and both
-- fall inside the JUN21-JUL20 cycle), so this is precision, not a behaviour change:
-- 07-13 is his actual last working day, 07-14 is merely when the delete was clicked.
UPDATE employees
SET last_working_day = DATE '2026-07-13'
WHERE employee_id = 'EMP-2024-005'
  AND last_working_day IS NULL;
