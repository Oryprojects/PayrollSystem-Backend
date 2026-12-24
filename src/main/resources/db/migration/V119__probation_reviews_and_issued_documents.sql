-- Probation is now ended by a review (the Reporting Manager's form, then HR), no longer by the end date passing.
ALTER TABLE employees ADD COLUMN IF NOT EXISTS probation_pending BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE employees SET probation_pending = TRUE WHERE status = 'Probation';

CREATE TABLE IF NOT EXISTS probation_reviews (
    id                 BIGSERIAL     PRIMARY KEY,
    employee_ref       BIGINT        NOT NULL,
    probation_end      DATE          NOT NULL,
    status             VARCHAR(20)   NOT NULL,
    rating_quality     INTEGER,
    rating_punctuality INTEGER,
    rating_teamwork    INTEGER,
    comments           VARCHAR(2000),
    recommendation     VARCHAR(20),
    extend_months      INTEGER,
    submitted_by       VARCHAR(255),
    submitted_at       TIMESTAMP,
    decided_by         VARCHAR(255),
    decided_at         TIMESTAMP,
    hr_note            VARCHAR(1000),
    last_working_day   DATE,
    opened_at          TIMESTAMP     NOT NULL,
    CONSTRAINT uq_probation_review UNIQUE (employee_ref, probation_end)
);

-- Documents HR issues to a person (Form 16, letters). Kept in the database: the server runs two instances, so a file
-- written to one instance's disk is not there for the other.
ALTER TABLE employee_documents ADD COLUMN IF NOT EXISTS content BYTEA;
ALTER TABLE employee_documents DROP CONSTRAINT IF EXISTS chk_employee_document_type;
ALTER TABLE employee_documents ADD CONSTRAINT chk_employee_document_type CHECK (document_type IN
    ('PAN_CARD','AADHAAR_CARD','BANK_PROOF','ADDRESS_PROOF','EDUCATIONAL_CERTIFICATE','RELIEVING_LETTER',
     'PHOTOGRAPH','OTHER','FORM_16','SETTLEMENT_LETTER','EXPERIENCE_LETTER'));
ALTER TABLE employee_documents DROP CONSTRAINT IF EXISTS chk_employee_document_status;
ALTER TABLE employee_documents ADD CONSTRAINT chk_employee_document_status CHECK (status IN
    ('DRAFT','SUBMITTED','APPROVED','REJECTED','ISSUED'));
