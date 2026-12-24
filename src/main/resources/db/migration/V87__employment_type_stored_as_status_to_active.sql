-- A bulk upload could store the wrong thing in employees.status: an employment type ("Intern", "Full-Time", ...) or
-- even a date (a Join Date read from the Status column, e.g. "01/08/2026" with the join date left empty).
-- Such a person is not in the currently-employed set, so they were missing from every attendance template, the
-- upload roster check and payroll runs. Repair them. Idempotent.

-- 1. A date stored as the status is the JOIN DATE read from the wrong column: use it as the join date when none is set.
--    Row by row, so one impossible date (31/02/2026) can never abort the migration; such a row just becomes Active.
DO $$
DECLARE r RECORD; d date;
BEGIN
  FOR r IN SELECT id, TRIM(status) AS s FROM employees
           WHERE deleted_at IS NULL AND COALESCE(is_deleted, false) = false
             AND TRIM(status) ~ '^[0-9]{1,2}/[0-9]{1,2}/[0-9]{4}$'
  LOOP
    BEGIN
      d := to_date(r.s, 'DD/MM/YYYY');
      IF to_char(d, 'FMDD/FMMM/YYYY') <> regexp_replace(r.s, '(^|/)0+([0-9])', '\1\2', 'g') THEN d := NULL; END IF;
    EXCEPTION WHEN others THEN
      d := NULL;
    END;
    UPDATE employees SET join_date = COALESCE(join_date, d), status = 'Active' WHERE id = r.id;
  END LOOP;
END $$;

-- 2. An employment type stored as the status: Active, with the type kept in employment_type.
UPDATE employees
SET employment_type = COALESCE(NULLIF(TRIM(employment_type), ''), INITCAP(REPLACE(TRIM(status), ' ', '-'))),
    status = 'Active'
WHERE deleted_at IS NULL
  AND COALESCE(is_deleted, false) = false
  AND LOWER(REPLACE(TRIM(status), ' ', '-')) IN ('intern', 'full-time', 'part-time', 'contract', 'consultant');
