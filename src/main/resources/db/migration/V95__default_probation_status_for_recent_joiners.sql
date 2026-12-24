-- V95__default_probation_status_for_recent_joiners.sql
-- Status shown on the Employees screen is meant to follow the join date: someone who joined within the company
-- probation length (Settings, default 6 months) is on Probation, not Active. New employees now get this default at
-- creation (EmployeeService.defaultStatusOnCreate); this aligns the rows created before that.
-- Only rows that are Active, not removed, and have NO probation end date recorded are touched, so anything HR set
-- deliberately (an explicit end date, Notice Period, On Leave, ...) is left alone. EmployeeStatusScheduler flips them
-- back to Active once the end date passes.
UPDATE employees e
   SET status = 'Probation',
       probation_end_date = e.join_date + make_interval(months => COALESCE((SELECT probation_months FROM company_settings LIMIT 1), 6))
 WHERE e.status = 'Active'
   AND COALESCE(e.is_deleted, false) = false
   AND e.probation_end_date IS NULL
   AND e.join_date IS NOT NULL
   AND e.join_date + make_interval(months => COALESCE((SELECT probation_months FROM company_settings LIMIT 1), 6)) >= CURRENT_DATE;
