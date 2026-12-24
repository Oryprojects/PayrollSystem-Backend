-- V103: reversing an approved raise.
--
-- HR approved a raise by mistake (wrong person, wrong figure, wrong month) and there was no way back: approving changes the
-- employee's CTC at once and a request that is APPROVED could only be left alone. A raise can now be REVOKED by HR/Admin, with a
-- reason, as long as nothing has been paid on it (the service checks that; see SalaryIncrementService.reversalBlock).
--
-- A revoked request stays in the table as it was, with who reversed it, when and why, and stops counting towards the yearly limit.
-- The reversal itself is a new salary_revisions row (source INCREMENT_REVERSAL), so the employee's history shows both the raise and
-- its reversal instead of one disappearing. salary_revisions.source has no CHECK constraint, so that needs no change here.

ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS revoked_by    VARCHAR(150);
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS revoked_at    TIMESTAMP;
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS revoke_reason TEXT;

ALTER TABLE compensation_requests DROP CONSTRAINT IF EXISTS chk_comp_req_status;
ALTER TABLE compensation_requests ADD CONSTRAINT chk_comp_req_status
    CHECK (status IN ('PENDING', 'APPROVED', 'APPLIED', 'REJECTED', 'CANCELLED', 'REVOKED'));

-- Reversing something HR approved without saying why is what the approval ledger exists to prevent, as for a rejection (V102).
ALTER TABLE compensation_requests DROP CONSTRAINT IF EXISTS chk_comp_req_revoke_reason;
ALTER TABLE compensation_requests ADD CONSTRAINT chk_comp_req_revoke_reason
    CHECK (status <> 'REVOKED' OR (revoke_reason IS NOT NULL AND TRIM(revoke_reason) <> ''));

-- The decision goes in the approval ledger as REVOKED, with a mandatory reason like REJECTED. Re-declared NOT VALID exactly as V75
-- and V102 did for the domain list, so rows written before this are left as they are while every new row is checked.
ALTER TABLE approval_history DROP CONSTRAINT IF EXISTS chk_approval_history_decision;
ALTER TABLE approval_history ADD CONSTRAINT chk_approval_history_decision
    CHECK (decision IN ('APPROVED', 'REJECTED', 'RESET', 'REVOKED')) NOT VALID;

ALTER TABLE approval_history DROP CONSTRAINT IF EXISTS chk_approval_history_reject_reason;
ALTER TABLE approval_history ADD CONSTRAINT chk_approval_history_reject_reason
    CHECK (decision NOT IN ('REJECTED', 'REVOKED') OR (reason IS NOT NULL AND TRIM(reason) <> '')) NOT VALID;
