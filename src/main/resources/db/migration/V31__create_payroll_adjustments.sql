-- ═══════════════════════════════════════════════════════════════════════════
-- V31: pay adjustments (manager bonus / incentive / arrears)
--   Per-employee, per-run pay adjustments layered on top of the CTC-computed
--   register. Each row is an amount of a given type with a reason + who/when
--   trail. Purely additive scaffolding — no existing table or column changes.
--   The compute engine reads these in a later step; for now it just stores them.
-- ═══════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS payroll_adjustments (
    id           BIGSERIAL     PRIMARY KEY,
    run_id       UUID          NOT NULL,
    employee_id  VARCHAR(50)   NOT NULL,
    type         VARCHAR(20)   NOT NULL,
    amount       NUMERIC(14,2) NOT NULL,
    reason       TEXT,
    created_by   VARCHAR(255),
    created_at   TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_payroll_adjustments_type   CHECK (type IN ('BONUS','INCENTIVE','ARREARS')),
    CONSTRAINT chk_payroll_adjustments_amount CHECK (amount > 0)
);

CREATE INDEX IF NOT EXISTS idx_payroll_adjustments_run_emp
    ON payroll_adjustments (run_id, employee_id);
