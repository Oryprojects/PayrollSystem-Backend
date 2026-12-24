-- 2026-09-04: EMP-2026-002 ("Rahul Ravula", r.rahul67@oryfolks.com) is a duplicate/
-- test record, not a second real employee who happens to share a name with
-- EMP-2024-002 (the real HR Manager Rahul Ravula, r.rahul@oryfolks.com). Evidence:
-- phone (9849011223) and emergency-contact phone (9849099001) are byte-for-byte
-- copies of EMP-2024-001 (Siva Kumar Chundru)'s; bankName is literally "Nellore" (a
-- city, not a bank); emergencyContactName is "RQDQ"; dateOfBirth (2008-09-02) makes
-- him exactly 18 on his stated join date; annualCtc (Rs.38,00,000) is ~4x the next
-- highest salary in the company for a designation with an otherwise-blank PF number,
-- blood group, and address. Confirmed with the product owner (session of 2026-09-04)
-- before soft-deleting.
--
-- His join date (2026-09-02) is also after every one of the 8 payroll cycles being
-- re-validated this pass (through AUG 2026, cycle ending 2026-08-20) -- but the
-- now-fixed ActiveRoster cycle-window check (see V76 and
-- common.ActiveRoster.employedDuringCycle) already keeps him out of any of those
-- re-runs on date grounds alone. This migration additionally removes him from the
-- live/current roster the same way an admin clicking Delete would (soft delete only,
-- per CLAUDE.md Sec.9 -- never hard-delete employee data), since he should not appear
-- in today's Employee Directory or any future payroll cycle either.
UPDATE employees
SET is_deleted = TRUE,
    deleted_at = NOW(),
    deleted_by = 'system-migration-V77'
WHERE employee_id = 'EMP-2026-002'
  AND (is_deleted IS NULL OR is_deleted = FALSE);
