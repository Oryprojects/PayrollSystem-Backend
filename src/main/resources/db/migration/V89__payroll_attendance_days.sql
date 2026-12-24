-- V89: day-by-day attendance, kept as it was received.
--
-- payroll_attendance_records holds one row of monthly TOTALS per employee per pay run, so an employee could be told
-- "2 LOP days" but never WHICH days - and the test "the LOP day is a working day, not a weekend or holiday" could not
-- be checked from the screen. The day-wise sheet HR uploads (and the HRMS day statuses) carry the date of every day;
-- this table keeps them: one row per employee per day of the cycle, with the same codes the sheet uses.
--
-- Only REAL day-level input is ever written here - never an allocation worked out from totals (the legacy
-- attendance_records table is filled both ways, so it cannot answer "which day"). Months synced before this
-- migration simply have no rows; the employee screen says so instead of guessing.

CREATE TABLE IF NOT EXISTS payroll_attendance_days (
    id           BIGSERIAL    PRIMARY KEY,
    run_id       UUID         NOT NULL REFERENCES payroll_runs (id) ON DELETE CASCADE,
    employee_id  VARCHAR(50)  NOT NULL,
    day          DATE         NOT NULL,
    code         VARCHAR(3)   NOT NULL,
    CONSTRAINT chk_payroll_attendance_days_code CHECK (code IN ('P', 'A', 'HL', 'HP', 'LOP', 'WO', 'PH')),
    CONSTRAINT uq_payroll_attendance_days UNIQUE (run_id, employee_id, day)
);

CREATE INDEX IF NOT EXISTS idx_payroll_attendance_days_employee
    ON payroll_attendance_days (employee_id, day);
