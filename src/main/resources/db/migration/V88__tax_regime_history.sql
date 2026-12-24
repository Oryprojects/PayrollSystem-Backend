-- V88: Tax regime switches are year-round - not tied to a financial year - and every switch is stamped.
--
-- Until now a switch left no structured record of WHEN it happened (only a free-text audit-log line for HR
-- overrides, and the request's own reviewed_at for approvals), and the rules around it counted in financial
-- years: one pending request per employee PER FY, and the screens said "for this financial year" / "Locked this FY".
-- The regime is a standing choice on the employee (employees.tax_regime); a switch applies from the next payroll
-- run whichever financial year it is. This table is the timestamped history of those switches.

CREATE TABLE IF NOT EXISTS tax_regime_history (
    id           BIGSERIAL    PRIMARY KEY,
    employee_id  VARCHAR(50)  NOT NULL,
    from_regime  VARCHAR(20)  NOT NULL,
    to_regime    VARCHAR(20)  NOT NULL,
    changed_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    changed_by   VARCHAR(150),
    source       VARCHAR(30)  NOT NULL,
    reason       TEXT,
    note         TEXT,
    request_id   BIGINT,
    CONSTRAINT chk_tax_regime_history_from   CHECK (from_regime IN ('OLD_REGIME','NEW_REGIME')),
    CONSTRAINT chk_tax_regime_history_to     CHECK (to_regime   IN ('OLD_REGIME','NEW_REGIME')),
    CONSTRAINT chk_tax_regime_history_source CHECK (source IN ('REQUEST_APPROVED','HR_OVERRIDE'))
);

CREATE INDEX IF NOT EXISTS idx_tax_regime_history_employee
    ON tax_regime_history (employee_id, changed_at DESC);

-- A request can produce at most one history row (also makes the backfill below safe to re-run).
CREATE UNIQUE INDEX IF NOT EXISTS uq_tax_regime_history_request
    ON tax_regime_history (request_id) WHERE request_id IS NOT NULL;

-- One pending request per EMPLOYEE (it used to be per employee per financial year). If an employee somehow has
-- pending requests in two different financial years, keep the newest and close the older ones.
UPDATE tax_regime_change_requests r
   SET status      = 'CANCELLED',
       review_note = COALESCE(r.review_note,
                              'Superseded by a newer pending request (one pending request per employee, not per financial year)'),
       updated_at  = CURRENT_TIMESTAMP
 WHERE r.status = 'PENDING'
   AND r.deleted_at IS NULL
   AND EXISTS (SELECT 1 FROM tax_regime_change_requests n
                WHERE n.employee_id = r.employee_id
                  AND n.status = 'PENDING'
                  AND n.deleted_at IS NULL
                  AND n.id > r.id);

DROP INDEX IF EXISTS uq_regime_change_pending;

CREATE UNIQUE INDEX IF NOT EXISTS uq_regime_change_pending_employee
    ON tax_regime_change_requests (employee_id)
    WHERE status = 'PENDING' AND deleted_at IS NULL;

-- Switches that were already approved show up in the history, stamped with the time HR decided them.
INSERT INTO tax_regime_history (employee_id, from_regime, to_regime, changed_at, changed_by, source, reason, note, request_id)
SELECT r.employee_id, r.current_regime, r.requested_regime,
       COALESCE(r.reviewed_at, r.updated_at, r.created_at),
       r.reviewed_by, 'REQUEST_APPROVED', r.reason, r.review_note, r.id
  FROM tax_regime_change_requests r
 WHERE r.status = 'APPROVED'
   AND r.deleted_at IS NULL
   AND NOT EXISTS (SELECT 1 FROM tax_regime_history h WHERE h.request_id = r.id)
 ORDER BY r.id;
