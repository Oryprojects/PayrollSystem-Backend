-- V17: payroll_attendance_records — per-employee attendance summary per payroll cycle

CREATE TABLE IF NOT EXISTS payroll_attendance_records (
    id                  BIGSERIAL PRIMARY KEY,
    run_id              UUID         NOT NULL,
    employee_id         VARCHAR(50)  NOT NULL,
    employee_name       VARCHAR(255),
    total_working_days  INT,
    present_days        INT,
    absent_days         INT,
    half_days           INT,
    wfh_days            INT,
    leave_days          INT,
    lop_days            INT,
    sync_source         VARCHAR(30),
    notes               VARCHAR(500),
    synced_at           TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_payroll_att_run_id
    ON payroll_attendance_records (run_id);

CREATE INDEX IF NOT EXISTS idx_payroll_att_emp_id
    ON payroll_attendance_records (employee_id);

CREATE UNIQUE INDEX IF NOT EXISTS idx_payroll_att_run_emp
    ON payroll_attendance_records (run_id, employee_id);
