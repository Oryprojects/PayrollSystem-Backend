-- V16: PayrollRun FSM columns + payroll_audit_log wizard schema
-- All statements are idempotent (IF NOT EXISTS guards).

-- ── payroll_runs: add wizard columns ─────────────────────────────────────────
ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS status       VARCHAR(50) DEFAULT 'DRAFT';

ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS locked_at    TIMESTAMP;

ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS finalized_at TIMESTAMP;

ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS period_label VARCHAR(20);

ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS cycle_start  DATE;

ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS cycle_end    DATE;

ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS pay_date     DATE;

ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS created_by   UUID;

ALTER TABLE payroll_runs
    ADD COLUMN IF NOT EXISTS updated_at   TIMESTAMP;

-- Backfill: map old string statuses to new enum names
UPDATE payroll_runs SET status = 'FINALIZED'        WHERE status = 'LOCKED';
UPDATE payroll_runs SET status = 'PAYROLL_COMPUTED'  WHERE status = 'PROCESSED';
UPDATE payroll_runs SET status = 'DRAFT'
    WHERE status IS NULL OR status NOT IN (
        'DRAFT','ATTENDANCE_SYNCED','UNDER_REVIEW','PENDING_APPROVAL','APPROVED',
        'PAYROLL_RUNNING','PAYROLL_COMPUTED','PAYSLIPS_GENERATING',
        'PAYSLIPS_READY','DISPATCHING','FINALIZED'
    );

-- ── payroll_audit_log: create if not exists, then add missing columns ─────────
CREATE TABLE IF NOT EXISTS payroll_audit_log (
    id           BIGSERIAL    PRIMARY KEY,
    run_id       UUID,
    from_status  VARCHAR(50),
    to_status    VARCHAR(50),
    actor_id     UUID,
    notes        TEXT,
    cycle_id     BIGINT,
    action       VARCHAR(255) NOT NULL DEFAULT 'UNKNOWN',
    performed_by VARCHAR(255) NOT NULL DEFAULT 'system',
    performed_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    remarks      VARCHAR(500)
);

ALTER TABLE payroll_audit_log ADD COLUMN IF NOT EXISTS run_id      UUID;
ALTER TABLE payroll_audit_log ADD COLUMN IF NOT EXISTS from_status VARCHAR(50);
ALTER TABLE payroll_audit_log ADD COLUMN IF NOT EXISTS to_status   VARCHAR(50);
ALTER TABLE payroll_audit_log ADD COLUMN IF NOT EXISTS actor_id    UUID;
ALTER TABLE payroll_audit_log ADD COLUMN IF NOT EXISTS notes       TEXT;

-- ── Indexes ───────────────────────────────────────────────────────────────────
CREATE INDEX IF NOT EXISTS idx_payroll_runs_status
    ON payroll_runs (status);

CREATE UNIQUE INDEX IF NOT EXISTS idx_payroll_runs_period
    ON payroll_runs (cycle_start, cycle_end)
    WHERE cycle_start IS NOT NULL AND cycle_end IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_audit_log_run_id
    ON payroll_audit_log (run_id);
