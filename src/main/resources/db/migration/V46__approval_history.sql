-- V46: one append-only ledger for every approve/reject decision, in every domain.
--
-- Before this, a "decision" was whatever survived on the live row: loans kept only a
-- status plus a rejection reason glued onto the EMPLOYEE's own request text, profile
-- updates kept a single `remarks` column that the next decision overwrote, attendance
-- periods kept nothing at all, and resetting a rejected payroll department deliberately
-- erased its rejection reason. The two "history" endpoints re-derived the past by
-- re-scanning those live rows, so a decision vanished the moment the row moved on.
--
-- approval_history is written once per decision and never updated or deleted. The live
-- rows stay as they are (they answer "what is the state now?"); this answers "who
-- decided what, when, and why?" — and keeps answering it after the state changes again.
--
-- Reason is captured on APPROVALS too, not just rejections: "approved because the
-- manager confirmed the LOP offline" is exactly the note an audit asks for later.

CREATE TABLE IF NOT EXISTS approval_history (
    id                  BIGSERIAL    PRIMARY KEY,

    -- What kind of thing was decided, and which one.
    domain              VARCHAR(40)  NOT NULL,
    entity_id           VARCHAR(64)  NOT NULL,
    entity_label        VARCHAR(255),

    -- Who the decision was ABOUT (nullable: a payroll department has no single employee).
    subject_employee_id VARCHAR(50),
    subject_name        VARCHAR(150),

    -- The decision itself.
    decision            VARCHAR(20)  NOT NULL,
    reason              TEXT,
    detail              TEXT,

    -- Who decided, in what capacity, and when.
    decided_by          VARCHAR(150) NOT NULL,
    decided_by_role     VARCHAR(30),
    decided_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT chk_approval_history_domain CHECK (domain IN (
        'PROFILE_UPDATE', 'LOAN', 'PAYROLL_DEPARTMENT',
        'ATTENDANCE_REVIEW', 'ATTENDANCE_PERIOD', 'ATTENDANCE_RECORD'
    )),
    CONSTRAINT chk_approval_history_decision CHECK (decision IN (
        'APPROVED', 'REJECTED', 'RESET'
    )),
    -- A rejection without a reason is the thing this whole table exists to prevent.
    -- Enforced here as well as in the service so no future code path can slip past it.
    CONSTRAINT chk_approval_history_reject_reason CHECK (
        decision <> 'REJECTED' OR (reason IS NOT NULL AND TRIM(reason) <> '')
    )
);

CREATE INDEX IF NOT EXISTS idx_approval_history_domain_time
    ON approval_history (domain, decided_at DESC);
CREATE INDEX IF NOT EXISTS idx_approval_history_entity
    ON approval_history (domain, entity_id);
CREATE INDEX IF NOT EXISTS idx_approval_history_decided_by
    ON approval_history (decided_by);
CREATE INDEX IF NOT EXISTS idx_approval_history_subject
    ON approval_history (subject_employee_id);

-- ─────────────────────────────────────────────────────────────────────────────
-- Loans get their own rejection_reason column.
--
-- rejectLoan() used to append "Rejection reason: X" onto loan_advances.reason —
-- which is the EMPLOYEE's stated reason for asking. That destroys the request text
-- and makes the two indistinguishable on re-read. Split them.
-- ─────────────────────────────────────────────────────────────────────────────
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS rejection_reason TEXT;

-- Pull any previously-glued rejection reason back out into its own column and
-- restore the employee's original text.
UPDATE loan_advances
   SET rejection_reason = TRIM(SPLIT_PART(reason, 'Rejection reason: ', 2)),
       reason           = NULLIF(TRIM(TRAILING ' |' FROM SPLIT_PART(reason, ' | Rejection reason: ', 1)), '')
 WHERE reason LIKE '%Rejection reason: %';

-- ─────────────────────────────────────────────────────────────────────────────
-- Backfill: decisions already made must not disappear when the history endpoints
-- switch over to reading this table. Anything whose reason was never captured is
-- labelled honestly rather than left blank (the CHECK above would reject it anyway).
-- ─────────────────────────────────────────────────────────────────────────────
DO $$
DECLARE
    unrecorded CONSTANT TEXT := 'Reason not recorded — decision predates the approval history ledger (V46)';
BEGIN

-- Profile update requests -----------------------------------------------------
INSERT INTO approval_history (
    domain, entity_id, entity_label, subject_employee_id, subject_name,
    decision, reason, detail, decided_by, decided_by_role, decided_at)
SELECT
    'PROFILE_UPDATE',
    p.id::TEXT,
    COALESCE(p.field_display_name, p.field_name),
    p.employee_id,
    p.employee_name,
    CASE WHEN UPPER(p.status) = 'APPROVED' THEN 'APPROVED' ELSE 'REJECTED' END,
    CASE
        WHEN UPPER(p.status) = 'APPROVED' THEN NULLIF(TRIM(COALESCE(p.remarks, '')), '')
        ELSE COALESCE(NULLIF(TRIM(COALESCE(p.remarks, '')), ''), unrecorded)
    END,
    COALESCE(p.field_display_name, p.field_name)
        || ': ''' || COALESCE(p.current_value, '') || ''' -> ''' || COALESCE(p.requested_value, '') || '''',
    COALESCE(NULLIF(TRIM(COALESCE(p.reviewed_by, '')), ''), 'unknown'),
    'ADMIN',
    COALESCE(p.reviewed_at, p.requested_at, CURRENT_TIMESTAMP)
FROM profile_update_requests p
WHERE UPPER(p.status) IN ('APPROVED', 'REJECTED');

-- Loans -----------------------------------------------------------------------
-- ACTIVE and CLOSED both mean "was approved at some point"; CLOSED just also means
-- it has since been repaid, which is not a second decision.
INSERT INTO approval_history (
    domain, entity_id, entity_label, subject_employee_id, subject_name,
    decision, reason, detail, decided_by, decided_by_role, decided_at)
SELECT
    'LOAN',
    l.id::TEXT,
    COALESCE(l.loan_type, 'Salary Advance'),
    l.employee_id,
    l.employee_name,
    CASE WHEN UPPER(l.status) = 'REJECTED' THEN 'REJECTED' ELSE 'APPROVED' END,
    CASE
        WHEN UPPER(l.status) = 'REJECTED'
            THEN COALESCE(NULLIF(TRIM(COALESCE(l.rejection_reason, '')), ''), unrecorded)
        ELSE NULL
    END,
    COALESCE(l.loan_type, 'Salary Advance')
        || ' of ' || COALESCE(l.loan_amount::TEXT, '?')
        || ' (EMI ' || COALESCE(l.monthly_emi::TEXT, '?') || '/month)'
        || CASE WHEN UPPER(l.status) = 'CLOSED' THEN ' — since fully repaid' ELSE '' END,
    COALESCE(NULLIF(TRIM(COALESCE(l.approved_by, '')), ''), 'unknown'),
    'ADMIN',
    COALESCE(
        CASE WHEN UPPER(l.status) = 'REJECTED' THEN l.rejected_at END,
        l.start_date::TIMESTAMP,
        l.created_at,
        CURRENT_TIMESTAMP)
FROM loan_advances l
WHERE UPPER(l.status) IN ('ACTIVE', 'CLOSED', 'REJECTED');

-- Payroll department sign-offs ------------------------------------------------
INSERT INTO approval_history (
    domain, entity_id, entity_label, subject_employee_id, subject_name,
    decision, reason, detail, decided_by, decided_by_role, decided_at)
SELECT
    'PAYROLL_DEPARTMENT',
    a.run_id::TEXT,
    COALESCE(r.period_label, r.month || ' ' || r.year, 'deleted run'),
    NULL,
    NULL,
    UPPER(a.status),
    CASE
        WHEN UPPER(a.status) = 'REJECTED'
            THEN COALESCE(NULLIF(TRIM(COALESCE(a.rejection_reason, '')), ''), unrecorded)
        ELSE NULL
    END,
    'Department: ' || COALESCE(a.department_name, 'General'),
    COALESCE(
        NULLIF(TRIM(COALESCE(
            CASE WHEN UPPER(a.status) = 'REJECTED' THEN a.rejected_by ELSE a.approved_by END, '')), ''),
        'unknown'),
    'MANAGER',
    COALESCE(
        CASE WHEN UPPER(a.status) = 'REJECTED' THEN a.rejected_at ELSE a.approved_at END,
        a.created_at,
        CURRENT_TIMESTAMP)
FROM payroll_approvals a
LEFT JOIN payroll_runs r ON r.id = a.run_id
WHERE UPPER(a.status) IN ('APPROVED', 'REJECTED');

-- HR attendance-review decisions ----------------------------------------------
-- These only ever existed as FSM transitions out of ATTENDANCE_REVIEW. performed_by
-- on those rows is the actor's ROLE, not their name, and the person plus any reason
-- live inside the free-text note — so the note is carried across verbatim as `detail`
-- rather than parsed into fields it was never structured enough to fill.
INSERT INTO approval_history (
    domain, entity_id, entity_label, subject_employee_id, subject_name,
    decision, reason, detail, decided_by, decided_by_role, decided_at)
SELECT
    'ATTENDANCE_REVIEW',
    pal.run_id::TEXT,
    COALESCE(r.period_label, r.month || ' ' || r.year, 'deleted run'),
    NULL,
    NULL,
    CASE WHEN pal.to_status = 'ATTENDANCE_LOCKED' THEN 'APPROVED' ELSE 'REJECTED' END,
    CASE
        WHEN pal.to_status = 'DRAFT'
            THEN COALESCE(NULLIF(TRIM(COALESCE(pal.notes, '')), ''), unrecorded)
        ELSE NULL
    END,
    pal.notes,
    COALESCE(NULLIF(TRIM(COALESCE(pal.performed_by, '')), ''), 'unknown'),
    'HR',
    COALESCE(pal.performed_at, CURRENT_TIMESTAMP)
FROM payroll_audit_log pal
LEFT JOIN payroll_runs r ON r.id = pal.run_id
WHERE pal.from_status = 'ATTENDANCE_REVIEW'
  AND pal.to_status IN ('ATTENDANCE_LOCKED', 'DRAFT');

END $$;
