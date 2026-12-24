-- V13: Tax regime declarations & payslip tax transparency
-- Adds tax_declarations table and extends payslips with regime + annual tax fields

-- ── tax_declarations table ────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS tax_declarations (
    id                      BIGSERIAL PRIMARY KEY,
    employee_id             VARCHAR(50)    NOT NULL,
    financial_year          VARCHAR(10)    NOT NULL,  -- e.g. "2025-26"
    regime                  VARCHAR(20)    NOT NULL DEFAULT 'NEW_REGIME',

    -- Old-regime investment declarations
    section_80c             NUMERIC(12,2)  NOT NULL DEFAULT 0,  -- cap ₹1.5L
    section_80d             NUMERIC(12,2)  NOT NULL DEFAULT 0,  -- cap ₹25K
    hra_rent_paid           NUMERIC(12,2)  NOT NULL DEFAULT 0,  -- monthly rent paid
    is_metro_city           BOOLEAN        NOT NULL DEFAULT FALSE,
    nps_80ccd               NUMERIC(12,2)  NOT NULL DEFAULT 0,  -- cap ₹50K
    home_loan_interest_24b  NUMERIC(12,2)  NOT NULL DEFAULT 0,  -- cap ₹2L
    section_80e             NUMERIC(12,2)  NOT NULL DEFAULT 0,  -- no cap (edu loan)
    other_deductions        NUMERIC(12,2)  NOT NULL DEFAULT 0,

    -- New-regime specific
    employer_nps_80ccd2     NUMERIC(12,2)  NOT NULL DEFAULT 0,  -- employer NPS contrib

    declared_at             TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT uq_tax_decl UNIQUE (employee_id, financial_year)
);

-- ── payslips: add tax transparency columns ────────────────────────────────────
ALTER TABLE payslips
    ADD COLUMN IF NOT EXISTS tax_regime              VARCHAR(20),
    ADD COLUMN IF NOT EXISTS annual_taxable_income   NUMERIC(14,2),
    ADD COLUMN IF NOT EXISTS annual_tax              NUMERIC(14,2);

-- ── employees: ensure tax_regime column exists ────────────────────────────────
ALTER TABLE employees
    ADD COLUMN IF NOT EXISTS tax_regime VARCHAR(20);
