-- V52: Investment Proof Upload — employees attach proof documents (receipts,
-- certificates) against their tax-declaration sections (80C/80D/etc). No prior
-- file-upload/storage table exists anywhere in this schema; this is the first.
--
-- status: DRAFT (employee may delete/replace) -> SUBMITTED (locked, mirrors the
-- declaration-window lock in TaxDeclarationController). No HR verification workflow
-- exists yet for tax declarations, so this table only tracks upload + lock state.

CREATE TABLE IF NOT EXISTS investment_proof_documents (
    id                 BIGSERIAL     PRIMARY KEY,
    employee_id        VARCHAR(50)   NOT NULL,
    financial_year     VARCHAR(10)   NOT NULL,
    section            VARCHAR(20)   NOT NULL,
    original_filename  VARCHAR(255)  NOT NULL,
    stored_path        VARCHAR(500)  NOT NULL,
    content_type       VARCHAR(100)  NOT NULL,
    file_size_bytes    BIGINT        NOT NULL,
    status             VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    notes              TEXT,
    created_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by         VARCHAR(150),
    updated_by         VARCHAR(150),
    version            INTEGER       NOT NULL DEFAULT 0,
    deleted_at         TIMESTAMP,
    CONSTRAINT chk_investment_proof_section CHECK (section IN
        ('80C','80D','HRA','NPS_80CCD','HOME_LOAN_24B','80E','OTHER')),
    CONSTRAINT chk_investment_proof_status CHECK (status IN ('DRAFT','SUBMITTED'))
);

CREATE INDEX IF NOT EXISTS idx_investment_proof_emp_fy
    ON investment_proof_documents (employee_id, financial_year);
