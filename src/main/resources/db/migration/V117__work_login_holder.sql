-- Work logins (owner, 2026-12-10). An Admin, HR or Manager login belongs to a position (admin@, hr@, manager@ ...) and is handed
-- on when the person in that position changes; each person sees their own payslips, profile, tax and documents only in their
-- personal login. held_by_employee_id names the person holding a work login now. The app uses it to stop that person deciding
-- on their own pay, never to show anyone's own data.
ALTER TABLE users ADD COLUMN IF NOT EXISTS held_by_employee_id VARCHAR(64);

-- Until now a work login's person was found by e-mail; keep exactly that, so nobody's rights change on the day this runs.
UPDATE users u
SET held_by_employee_id = e.employee_id
FROM employees e
WHERE u.held_by_employee_id IS NULL
  AND u.role IN ('ADMIN', 'HR', 'MANAGER')
  AND e.email IS NOT NULL
  AND lower(trim(e.email)) = lower(trim(u.email))
  AND coalesce(e.is_deleted, false) = false;
