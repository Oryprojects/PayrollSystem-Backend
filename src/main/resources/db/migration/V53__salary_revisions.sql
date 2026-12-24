-- V53: Salary Revision History — append-only log of salary/CTC changes captured
-- going forward. No backfill of pre-existing changes: those only exist as
-- unstructured free text inside audit_log ("...salary=45000"), not as a queryable
-- before/after record, so this table starts empty by decision.

CREATE TABLE IF NOT EXISTS salary_revisions (
    id                 BIGSERIAL     PRIMARY KEY,
    employee_id        VARCHAR(50)   NOT NULL,
    old_salary         NUMERIC(15,2),
    new_salary         NUMERIC(15,2),
    old_annual_ctc     NUMERIC(15,2),
    new_annual_ctc     NUMERIC(15,2),
    reason             TEXT,
    changed_by         VARCHAR(150)  NOT NULL,
    changed_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by         VARCHAR(150),
    updated_by         VARCHAR(150),
    version            INTEGER       NOT NULL DEFAULT 0,
    deleted_at         TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_salary_revisions_employee
    ON salary_revisions (employee_id, changed_at DESC);
