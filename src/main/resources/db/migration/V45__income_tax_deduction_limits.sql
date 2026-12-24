-- ─────────────────────────────────────────────────────────────────────────────
-- Old-Regime deduction limits become editable configuration.
--
-- These caps were Java literals in TaxCalculationService:
--     Math.min(declaration.getSection80c(), 1_50_000)
--     Math.min(declaration.getSection80d(),   25_000)   … and so on
-- and were ALSO hardcoded a second time in the Taxes page for display. They are
-- Finance Act figures the engine actually applies, so a change to the 80C limit
-- meant a code change and a deploy — the exact thing this feature exists to stop.
--
-- Same shape as income_tax_slabs: keyed by financial year so a closed year keeps
-- the limits it was actually run under, and carried forward into the current year
-- so it is directly editable rather than inherited.
--
-- Seeded with values identical to the literals they replace, so no computed tax
-- moves: IncomeTaxDeductionLimitParityTest pins that.
--
-- limit_amount NULL means "no cap" (80E interest on an education loan is
-- uncapped) — deliberately distinct from 0, which would mean "nothing is allowed".
-- ─────────────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS income_tax_deductions (
    id              BIGSERIAL PRIMARY KEY,
    financial_year  VARCHAR(10)   NOT NULL,
    section         VARCHAR(20)   NOT NULL,
    label           VARCHAR(120)  NOT NULL,
    limit_amount    NUMERIC(15,2),
    description     TEXT,
    display_order   INT           NOT NULL DEFAULT 0,
    is_active       BOOLEAN       NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(120),
    updated_at      TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_income_tax_deductions_fy_section
    ON income_tax_deductions(financial_year, section);

-- FY 2025-26 — the values TaxCalculationService currently hardcodes.
INSERT INTO income_tax_deductions
    (financial_year, section, label, limit_amount, description, display_order)
VALUES
    ('2025-26', '80C',       'Investments & savings',      150000.00,
     'PPF, ELSS, LIC, PF, tuition fees, NSC', 1),
    ('2025-26', '80D',       'Health insurance premium',    25000.00,
     'Medical insurance for self and family (higher limits apply for senior citizens)', 2),
    ('2025-26', '80CCD1B',   'NPS additional contribution', 50000.00,
     'National Pension System, over and above the 80C limit', 3),
    ('2025-26', '24B',       'Home loan interest',         200000.00,
     'Interest on a home loan for a self-occupied property', 4),
    ('2025-26', '80E',       'Education loan interest',          NULL,
     'Interest on an education loan — no upper limit, available for 8 years', 5)
ON CONFLICT (financial_year, section) DO NOTHING;

-- Carry into the current financial year, exactly as V43 did for the slab ladder.
INSERT INTO income_tax_deductions
    (financial_year, section, label, limit_amount, description, display_order, updated_by)
SELECT '2026-27', d.section, d.label, d.limit_amount, d.description, d.display_order,
       'migration V45 (carried from 2025-26)'
  FROM income_tax_deductions d
 WHERE d.financial_year = '2025-26'
   AND NOT EXISTS (
        SELECT 1 FROM income_tax_deductions x
         WHERE x.financial_year = '2026-27' AND x.section = d.section
   );
