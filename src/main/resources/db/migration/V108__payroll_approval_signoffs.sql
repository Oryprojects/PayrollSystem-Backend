-- V108: each manager approves their own people.
--
-- Payroll is approved per department (V20), but a department can hold people who report to different managers. One manager's
-- approval then signed off pay they could not even see. This table records each manager's approval of their own reports; the
-- department turns APPROVED only when every manager with someone in it has one. The department row itself is unchanged.
--
-- The rows go with the approval they belong to: a fresh submit, a run reset and a run deletion all remove payroll_approvals rows.

CREATE TABLE IF NOT EXISTS payroll_approval_signoffs (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    approval_id   UUID         NOT NULL REFERENCES payroll_approvals(id) ON DELETE CASCADE,
    manager_email VARCHAR(255) NOT NULL,
    signed_by     VARCHAR(255) NOT NULL,
    signed_at     TIMESTAMP    NOT NULL,
    UNIQUE (approval_id, manager_email)
);
