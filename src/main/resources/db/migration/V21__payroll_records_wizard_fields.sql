-- payroll_records was historically created by Hibernate auto-DDL, never by Flyway, so on a
-- CLEAN database every statement below failed ("relation does not exist"). Create the base
-- table idempotently first (columns/types match the PayrollRecord entity; money NUMERIC(15,2)
-- per CLAUDE.md §6.4). The ALTERs below then become no-ops on a fresh DB and still patch
-- older hand-created tables. validate-on-migrate=false → no checksum drift on existing DBs.
CREATE TABLE IF NOT EXISTS payroll_records (
    id                     BIGSERIAL PRIMARY KEY,
    run_id                 UUID REFERENCES payroll_runs(id),
    cycle_id               BIGINT,
    employee_id            VARCHAR(255) NOT NULL,
    month                  VARCHAR(255) NOT NULL,
    year                   INTEGER NOT NULL,
    pay_date               DATE,
    cycle_days             INTEGER,
    present_days           DOUBLE PRECISION,
    lop_days               DOUBLE PRECISION,
    basic                  NUMERIC(15,2),
    hra                    NUMERIC(15,2),
    da                     NUMERIC(15,2),
    conveyance             NUMERIC(15,2),
    medical                NUMERIC(15,2),
    special_allowance      NUMERIC(15,2),
    performance_allowance  NUMERIC(15,2),
    arrears                NUMERIC(15,2),
    bonus                  NUMERIC(15,2),
    gross_earnings         NUMERIC(15,2),
    pf                     NUMERIC(15,2),
    professional_tax       NUMERIC(15,2),
    tds                    NUMERIC(15,2),
    esi                    NUMERIC(15,2),
    health_insurance       NUMERIC(15,2),
    lop_amount             NUMERIC(15,2),
    loan_emi               NUMERIC(15,2),
    total_deductions       NUMERIC(15,2),
    net_pay                NUMERIC(15,2),
    net_gross_after_lop    NUMERIC(15,2),
    lop_formula_key        VARCHAR(100),
    computation_status     VARCHAR(20),
    failure_reason         TEXT,
    computed_at            TIMESTAMP,
    status                 VARCHAR(20),
    created_at             TIMESTAMP,
    modified_by            VARCHAR(255),
    modified_at            TIMESTAMP
);

-- Make cycle_id nullable so wizard-created records (no legacy cycleId) can be saved
ALTER TABLE payroll_records ALTER COLUMN cycle_id DROP NOT NULL;

-- Add wizard-specific columns
ALTER TABLE payroll_records ADD COLUMN IF NOT EXISTS run_id UUID REFERENCES payroll_runs(id);
ALTER TABLE payroll_records ADD COLUMN IF NOT EXISTS lop_formula_key VARCHAR(100);
ALTER TABLE payroll_records ADD COLUMN IF NOT EXISTS net_gross_after_lop NUMERIC(12,2);
ALTER TABLE payroll_records ADD COLUMN IF NOT EXISTS computation_status VARCHAR(20) DEFAULT 'COMPUTED';
ALTER TABLE payroll_records ADD COLUMN IF NOT EXISTS failure_reason TEXT;
ALTER TABLE payroll_records ADD COLUMN IF NOT EXISTS computed_at TIMESTAMP;

-- Index for fast run-scoped lookups
CREATE INDEX IF NOT EXISTS idx_payroll_records_run_id ON payroll_records(run_id);
