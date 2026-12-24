-- V57: Employee Document Verification — HR-verified KYC/onboarding documents
-- (PAN, Aadhaar, bank proof, address proof, certificates, relieving letter, photo).
-- Same shape as investment_proof_documents (V52 + V56's review columns) minus the
-- financial-year scoping, which doesn't apply to KYC documents.

CREATE TABLE IF NOT EXISTS employee_documents (
    id                 BIGSERIAL     PRIMARY KEY,
    employee_id        VARCHAR(50)   NOT NULL,
    document_type      VARCHAR(30)   NOT NULL,
    original_filename  VARCHAR(255)  NOT NULL,
    stored_path        VARCHAR(500)  NOT NULL,
    content_type       VARCHAR(100)  NOT NULL,
    file_size_bytes    BIGINT        NOT NULL,
    status             VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    notes              TEXT,
    reviewed_by        VARCHAR(150),
    reviewed_at        TIMESTAMP,
    review_note        TEXT,
    created_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by         VARCHAR(150),
    updated_by         VARCHAR(150),
    version            INTEGER       NOT NULL DEFAULT 0,
    deleted_at         TIMESTAMP,
    CONSTRAINT chk_employee_document_type CHECK (document_type IN
        ('PAN_CARD','AADHAAR_CARD','BANK_PROOF','ADDRESS_PROOF',
         'EDUCATIONAL_CERTIFICATE','RELIEVING_LETTER','PHOTOGRAPH','OTHER')),
    CONSTRAINT chk_employee_document_status CHECK (status IN ('DRAFT','SUBMITTED','APPROVED','REJECTED'))
);

CREATE INDEX IF NOT EXISTS idx_employee_document_emp_type
    ON employee_documents (employee_id, document_type);

ALTER TABLE approval_history
    DROP CONSTRAINT IF EXISTS chk_approval_history_domain;
ALTER TABLE approval_history
    ADD CONSTRAINT chk_approval_history_domain CHECK (domain IN (
        'PROFILE_UPDATE', 'LOAN', 'PAYROLL_DEPARTMENT',
        'ATTENDANCE_REVIEW', 'ATTENDANCE_PERIOD', 'ATTENDANCE_RECORD',
        'INVESTMENT_PROOF', 'EMPLOYEE_DOCUMENT'
    ));
