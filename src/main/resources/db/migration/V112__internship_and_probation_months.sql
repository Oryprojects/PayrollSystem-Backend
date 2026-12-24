-- How long an internship runs, and the probation that follows when the intern is made Full-Time.
--
-- employees: an intern has internship_months (1, 2, 3, 6, 9 or 12) and the day it ends; they are kept after a move to Full-Time, as
-- history. probation_months is the probation of a Full-Time employee: 0 means not applicable. All three are null on a person
-- from before this, which the screens show as "not recorded"; nothing is guessed for them.
ALTER TABLE employees ADD COLUMN IF NOT EXISTS internship_months   INTEGER;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS internship_end_date DATE;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS probation_months    INTEGER;

-- compensation_requests: a move to Full-Time (V110) now also starts the probation, so the request carries the length chosen and what
-- the employee's status and probation were before it (to put back if HR reverses the move, and to price the months before it
-- as the intern they were).
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS probation_months     INTEGER;
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS old_status           VARCHAR(30);
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS old_probation_end_date DATE;
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS old_probation_months INTEGER;
