-- V54: per-employee notification preferences. Categories mirror the existing
-- ADMIN-only, company-wide toggles on company_settings (payRunCompletionAlerts,
-- approvalRequests, etc) — those remain the master on/off switch; a preference row
-- here is a per-employee opt-OUT layered on top. A MISSING row means enabled — this
-- table is never backfilled, so absence must not silently mute everyone.

CREATE TABLE IF NOT EXISTS notification_preferences (
    id            BIGSERIAL     PRIMARY KEY,
    employee_id   VARCHAR(50)   NOT NULL,
    category      VARCHAR(40)   NOT NULL,
    enabled       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by    VARCHAR(150),
    updated_by    VARCHAR(150),
    version       INTEGER       NOT NULL DEFAULT 0,
    deleted_at    TIMESTAMP,
    CONSTRAINT uq_notification_pref UNIQUE (employee_id, category),
    CONSTRAINT chk_notification_pref_category CHECK (category IN (
        'PAY_RUN_COMPLETION','APPROVAL_REQUESTS','TAX_FILING_REMINDERS',
        'ATTENDANCE_SYNCED','ATTENDANCE_APPROVED','PAYSLIP_GENERATED',
        'SYNC_FAILURE','PAYROLL_PROCESSED','DAILY_REMINDERS','GENERAL'
    ))
);

CREATE INDEX IF NOT EXISTS idx_notification_pref_employee
    ON notification_preferences (employee_id);
