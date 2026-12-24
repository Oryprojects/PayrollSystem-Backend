-- V94__align_intern_employment_type.sql
-- BuG-003: DataSeeder wrote employment_type = 'Full-Time' onto every seeded employee on every start, so the employee
-- seeded with the designation "Intern" (EMP-2026-001) was Full-Time to payroll and kept paying PF. The seeder no longer
-- overwrites the type, and payroll also treats a designation of Intern as an intern (EmployeeStatuses.isIntern); this aligns
-- the stored type with the designation so the Employees screen, its filters and the exports say the same thing.
-- Only rows still carrying the seeder's default ('Full-Time') or no type are touched; \m..\M match the word "intern" on its
-- own, so a designation such as "Internal Auditor" is left alone.
UPDATE employees
   SET employment_type = 'Intern'
 WHERE (employment_type IS NULL OR TRIM(employment_type) = '' OR employment_type = 'Full-Time')
   AND designation ~* '\mintern(ship)?s?\M';
