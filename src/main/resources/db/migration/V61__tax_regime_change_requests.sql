-- V61: Tax Regime Change Requests — employee-initiated, HR-approved.
--
-- Employee self-service can no longer flip employees.tax_regime directly (see the
-- TaxDeclarationController self-service block added alongside this migration). This
-- table is the request an employee files instead; HR reviews it in a queue and only
-- on approval does the regime actually change (same mechanics as the existing
-- HR/Admin regime-override path). One request cycle per employee per financial year
-- while a request is pending — a second request can't be filed until the first is
-- decided or cancelled.

CREATE TABLE IF NOT EXISTS tax_regime_change_requests (
    id                 BIGSERIAL     PRIMARY KEY,
    employee_id        VARCHAR(50)   NOT NULL,
    financial_year     VARCHAR(10)   NOT NULL,
    current_regime     VARCHAR(20)   NOT NULL,
    requested_regime   VARCHAR(20)   NOT NULL,
    reason             TEXT          NOT NULL,
    status             VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    reviewed_by        VARCHAR(150),
    reviewed_at        TIMESTAMP,
    review_note        TEXT,
    created_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by         VARCHAR(150),
    updated_by         VARCHAR(150),
    version            INTEGER       NOT NULL DEFAULT 0,
    deleted_at         TIMESTAMP,
    CONSTRAINT chk_regime_change_status CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED')),
    CONSTRAINT chk_regime_change_current_regime CHECK (current_regime IN ('OLD_REGIME','NEW_REGIME')),
    CONSTRAINT chk_regime_change_requested_regime CHECK (requested_regime IN ('OLD_REGIME','NEW_REGIME'))
);

CREATE INDEX IF NOT EXISTS idx_regime_change_employee
    ON tax_regime_change_requests (employee_id, financial_year);
CREATE INDEX IF NOT EXISTS idx_regime_change_status
    ON tax_regime_change_requests (status);

-- At most one PENDING request per employee per FY (service also checks this, but a
-- DB constraint means it holds even under a race between two concurrent submits).
CREATE UNIQUE INDEX IF NOT EXISTS uq_regime_change_pending
    ON tax_regime_change_requests (employee_id, financial_year)
    WHERE status = 'PENDING';

ALTER TABLE approval_history
    DROP CONSTRAINT IF EXISTS chk_approval_history_domain;
ALTER TABLE approval_history
    ADD CONSTRAINT chk_approval_history_domain CHECK (domain IN (
        'PROFILE_UPDATE', 'LOAN', 'PAYROLL_DEPARTMENT',
        'ATTENDANCE_REVIEW', 'ATTENDANCE_PERIOD', 'ATTENDANCE_RECORD',
        'INVESTMENT_PROOF', 'EMPLOYEE_DOCUMENT', 'TAX_REGIME_CHANGE'
    ));
