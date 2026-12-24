-- ─────────────────────────────────────────────────────────────────────────────
-- Income tax becomes editable configuration instead of Java literals.
--
-- Rates change with every Finance Act, so an admin must be able to enter the new
-- year's numbers without a code change. Today they are hardcoded in
-- TaxCalculationService AND, separately, re-implemented in the Taxes page — two
-- copies that already disagree about §87A (the page applies the rebate against
-- GROSS income and omits marginal relief; the engine uses TAXABLE income and
-- applies relief). Between ~₹12L and ~₹14L gross the two differ by as much as
-- ₹62,400 on the same salary.
--
-- Seeded values below reproduce the ENGINE's current behaviour exactly, because
-- the engine is the reading that matches the Finance Act and is the one already
-- pinned by TaxCalculationCharacterizationTest. Pointing the engine at these rows
-- must therefore change no computed figure — that identity is the safety gate.
--
-- Keyed by (regime, financial_year) so a closed year keeps the rates it was
-- actually run under: reissuing an old payslip must never restate it under this
-- year's rules.
-- ─────────────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS income_tax_slabs (
    id              BIGSERIAL PRIMARY KEY,
    regime          VARCHAR(12)   NOT NULL,          -- NEW | OLD
    financial_year  VARCHAR(10)   NOT NULL,          -- '2025-26'
    min_income      NUMERIC(15,2) NOT NULL,
    max_income      NUMERIC(15,2),                   -- NULL = highest band, no upper limit
    rate_percent    NUMERIC(5,2)  NOT NULL,
    is_active       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_income_tax_slabs_lookup
    ON income_tax_slabs (regime, financial_year, is_active, min_income);

-- The scalars that sit outside the slab ladder. One row per regime per year.
CREATE TABLE IF NOT EXISTS income_tax_config (
    id                  BIGSERIAL PRIMARY KEY,
    regime              VARCHAR(12)   NOT NULL,
    financial_year      VARCHAR(10)   NOT NULL,
    standard_deduction  NUMERIC(15,2) NOT NULL,
    rebate_max          NUMERIC(15,2) NOT NULL,      -- §87A maximum rebate
    rebate_ceiling      NUMERIC(15,2) NOT NULL,      -- income at/below which it applies
    -- Against WHAT the ceiling is measured. This exists as a column precisely
    -- because the engine and the page silently disagreed on it; storing it makes
    -- the question have exactly one visible answer.
    rebate_basis        VARCHAR(10)   NOT NULL DEFAULT 'TAXABLE',   -- TAXABLE | GROSS
    marginal_relief     BOOLEAN       NOT NULL DEFAULT FALSE,
    cess_percent        NUMERIC(5,2)  NOT NULL DEFAULT 4.00,
    is_default_regime   BOOLEAN       NOT NULL DEFAULT FALSE,
    updated_by          VARCHAR(255),
    updated_at          TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_income_tax_config UNIQUE (regime, financial_year)
);

-- ── FY 2025-26 · NEW regime (statutory default) ──────────────────────────────
INSERT INTO income_tax_slabs (regime, financial_year, min_income, max_income, rate_percent)
SELECT * FROM (VALUES
    ('NEW','2025-26',        0::numeric,  400000::numeric,  0::numeric),
    ('NEW','2025-26',   400001::numeric,  800000::numeric,  5::numeric),
    ('NEW','2025-26',   800001::numeric, 1200000::numeric, 10::numeric),
    ('NEW','2025-26',  1200001::numeric, 1600000::numeric, 15::numeric),
    ('NEW','2025-26',  1600001::numeric, 2000000::numeric, 20::numeric),
    ('NEW','2025-26',  2000001::numeric, 2400000::numeric, 25::numeric),
    ('NEW','2025-26',  2400001::numeric,            NULL, 30::numeric)
) AS v(regime, financial_year, min_income, max_income, rate_percent)
WHERE NOT EXISTS (
    SELECT 1 FROM income_tax_slabs WHERE regime = 'NEW' AND financial_year = '2025-26'
);

-- ── FY 2025-26 · OLD regime (opt-in) ─────────────────────────────────────────
INSERT INTO income_tax_slabs (regime, financial_year, min_income, max_income, rate_percent)
SELECT * FROM (VALUES
    ('OLD','2025-26',       0::numeric,  250000::numeric,  0::numeric),
    ('OLD','2025-26',  250001::numeric,  500000::numeric,  5::numeric),
    ('OLD','2025-26',  500001::numeric, 1000000::numeric, 20::numeric),
    ('OLD','2025-26', 1000001::numeric,            NULL, 30::numeric)
) AS v(regime, financial_year, min_income, max_income, rate_percent)
WHERE NOT EXISTS (
    SELECT 1 FROM income_tax_slabs WHERE regime = 'OLD' AND financial_year = '2025-26'
);

-- New regime: ₹75,000 standard deduction, §87A up to ₹60,000 where TAXABLE income
-- ≤ ₹12,00,000, with marginal relief above that. Default regime for everyone.
INSERT INTO income_tax_config
    (regime, financial_year, standard_deduction, rebate_max, rebate_ceiling,
     rebate_basis, marginal_relief, cess_percent, is_default_regime, updated_by)
SELECT 'NEW','2025-26', 75000, 60000, 1200000, 'TAXABLE', TRUE, 4.00, TRUE, 'migration V42'
WHERE NOT EXISTS (
    SELECT 1 FROM income_tax_config WHERE regime = 'NEW' AND financial_year = '2025-26'
);

-- Old regime: ₹50,000 standard deduction, §87A ₹12,500 where taxable ≤ ₹5,00,000,
-- no marginal relief.
INSERT INTO income_tax_config
    (regime, financial_year, standard_deduction, rebate_max, rebate_ceiling,
     rebate_basis, marginal_relief, cess_percent, is_default_regime, updated_by)
SELECT 'OLD','2025-26', 50000, 12500, 500000, 'TAXABLE', FALSE, 4.00, FALSE, 'migration V42'
WHERE NOT EXISTS (
    SELECT 1 FROM income_tax_config WHERE regime = 'OLD' AND financial_year = '2025-26'
);
