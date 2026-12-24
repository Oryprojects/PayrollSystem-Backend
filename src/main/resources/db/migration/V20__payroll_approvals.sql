-- Step 4: Department-level manager approvals
CREATE TABLE IF NOT EXISTS payroll_approvals (
    id                UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id            UUID         NOT NULL REFERENCES payroll_runs(id),
    department_id     UUID,
    department_name   VARCHAR(255),
    status            VARCHAR(20)  DEFAULT 'PENDING',
    approved_by       VARCHAR(255),
    approved_at       TIMESTAMP,
    rejection_reason  TEXT,
    created_at        TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(run_id, department_name)
);

CREATE INDEX IF NOT EXISTS idx_payroll_approvals_run_id ON payroll_approvals(run_id);
