-- V62: Salary Structure Change Requests — Admin-initiated, Admin-approved.
--
-- The five fixed-split earning components (BASIC/HRA/CONV/MEDICAL/SPECIAL, CLAUDE.md
-- §6.1) cannot be edited directly by anyone, including Admin — SalaryComponentService
-- rejects any percentage change to them unconditionally (see the 2026-07-29 drift
-- incident documented there and in SalaryStructureTab.jsx). This table is the request
-- an Admin files instead, for a second Admin to review; the percentage only actually
-- changes when the request is approved here, via SalaryComponentService's dedicated
-- approved-change path — the direct PUT /settings/salary-components/{id} endpoint
-- stays locked exactly as before this migration.

CREATE TABLE IF NOT EXISTS salary_structure_change_requests (
    id                     BIGSERIAL     PRIMARY KEY,
    component_code         VARCHAR(50)   NOT NULL,
    current_percentage     NUMERIC(5,2)  NOT NULL,
    requested_percentage   NUMERIC(5,2)  NOT NULL,
    reason                 TEXT          NOT NULL,
    effective_from         DATE          NOT NULL,
    status                 VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    reviewed_by            VARCHAR(150),
    reviewed_at            TIMESTAMP,
    review_note            TEXT,
    created_at             TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at             TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by             VARCHAR(150),
    updated_by             VARCHAR(150),
    version                INTEGER       NOT NULL DEFAULT 0,
    deleted_at             TIMESTAMP,
    CONSTRAINT chk_salary_structure_change_status CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED')),
    CONSTRAINT chk_salary_structure_change_component CHECK (component_code IN ('BASIC','HRA','CONV','MEDICAL','SPECIAL')),
    CONSTRAINT chk_salary_structure_change_pct CHECK (requested_percentage > 0 AND requested_percentage <= 100)
);

CREATE INDEX IF NOT EXISTS idx_salary_structure_change_status
    ON salary_structure_change_requests (status);
CREATE INDEX IF NOT EXISTS idx_salary_structure_change_component
    ON salary_structure_change_requests (component_code);

-- At most one PENDING request per component at a time (service also checks this, but
-- a DB constraint means it holds even under a race between two concurrent submits).
CREATE UNIQUE INDEX IF NOT EXISTS uq_salary_structure_change_pending
    ON salary_structure_change_requests (component_code)
    WHERE status = 'PENDING';

ALTER TABLE approval_history
    DROP CONSTRAINT IF EXISTS chk_approval_history_domain;
ALTER TABLE approval_history
    ADD CONSTRAINT chk_approval_history_domain CHECK (domain IN (
        'PROFILE_UPDATE', 'LOAN', 'PAYROLL_DEPARTMENT',
        'ATTENDANCE_REVIEW', 'ATTENDANCE_PERIOD', 'ATTENDANCE_RECORD',
        'INVESTMENT_PROOF', 'EMPLOYEE_DOCUMENT', 'TAX_REGIME_CHANGE',
        'SALARY_STRUCTURE_CHANGE'
    ));
