-- First name and last name (surname) beside the full name. A new employee's ID is made from their initials.
-- Records made before this keep their name as the first name. Their last name is the surname initial their Employee ID
-- was made from (OF-IT-<surname><first name>-serial); one letter is not printed in the full name, which stays as it was.
ALTER TABLE employees ADD COLUMN IF NOT EXISTS first_name VARCHAR(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS last_name VARCHAR(255);

UPDATE employees SET first_name = name WHERE first_name IS NULL AND name IS NOT NULL;

UPDATE employees SET last_name = SUBSTRING(employee_id FROM 7 FOR 1)
 WHERE last_name IS NULL AND employee_id LIKE 'OF-IT-__-%';
