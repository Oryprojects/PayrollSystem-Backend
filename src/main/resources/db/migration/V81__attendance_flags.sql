-- V81: manager-raised attendance anomaly flags (MGR-ATT-003).
-- Until now a manager's "Flag to HR" only sent a notification and told the manager HR had been notified; nothing was stored,
-- so HR had no queue to open. One row per flag: who raised it, for whom, which period, the manager's note, and HR's resolution.

CREATE TABLE IF NOT EXISTS attendance_flags (
    id               BIGSERIAL     PRIMARY KEY,
    employee_id      VARCHAR(50)   NOT NULL,
    employee_name    VARCHAR(200),
    department       VARCHAR(150),
    period_label     VARCHAR(40)   NOT NULL,          -- as the manager chose it, e.g. 'July 2026'
    period_month     VARCHAR(20),
    period_year      INTEGER,
    manager_email    VARCHAR(150)  NOT NULL,
    manager_note     TEXT          NOT NULL,
    status           VARCHAR(20)   NOT NULL DEFAULT 'OPEN',   -- OPEN | RESOLVED
    resolved_by      VARCHAR(150),
    resolved_at      TIMESTAMP,
    resolution_note  TEXT,
    created_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by       VARCHAR(150),
    updated_by       VARCHAR(150),
    version          INTEGER       NOT NULL DEFAULT 0,
    deleted_at       TIMESTAMP,
    CONSTRAINT chk_attendance_flags_status CHECK (status IN ('OPEN', 'RESOLVED'))
);

CREATE INDEX IF NOT EXISTS idx_attendance_flags_status ON attendance_flags (status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_attendance_flags_employee ON attendance_flags (employee_id);
