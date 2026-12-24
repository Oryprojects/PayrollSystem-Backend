-- V56: HR verification workflow for investment proof documents (V52).
--
-- Until now a proof could only ever be DRAFT or SUBMITTED, and nothing ever moved it
-- out of DRAFT — there was no HR review step to hook into (see the old comment on
-- TaxDeclarationController.getInvestmentProofs). This adds the APPROVED/REJECTED
-- states and the reviewer columns, and registers INVESTMENT_PROOF as an
-- approval_history domain so every approve/reject is recorded on the ledger like
-- every other approval flow (CLAUDE.md §5).

ALTER TABLE investment_proof_documents
    ADD COLUMN IF NOT EXISTS reviewed_by  VARCHAR(150),
    ADD COLUMN IF NOT EXISTS reviewed_at  TIMESTAMP,
    ADD COLUMN IF NOT EXISTS review_note  TEXT;

ALTER TABLE investment_proof_documents
    DROP CONSTRAINT IF EXISTS chk_investment_proof_status;
ALTER TABLE investment_proof_documents
    ADD CONSTRAINT chk_investment_proof_status
    CHECK (status IN ('DRAFT', 'SUBMITTED', 'APPROVED', 'REJECTED'));

ALTER TABLE approval_history
    DROP CONSTRAINT IF EXISTS chk_approval_history_domain;
ALTER TABLE approval_history
    ADD CONSTRAINT chk_approval_history_domain CHECK (domain IN (
        'PROFILE_UPDATE', 'LOAN', 'PAYROLL_DEPARTMENT',
        'ATTENDANCE_REVIEW', 'ATTENDANCE_PERIOD', 'ATTENDANCE_RECORD',
        'INVESTMENT_PROOF'
    ));
