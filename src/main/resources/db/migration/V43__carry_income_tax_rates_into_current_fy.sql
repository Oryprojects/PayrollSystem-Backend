-- ─────────────────────────────────────────────────────────────────────────────
-- Carry the FY 2025-26 income-tax rates forward into FY 2026-27.
--
-- V42 seeded 2025-26 only. On any date from 1 Apr 2026 the current financial year
-- is 2026-27, which had no rows — so the engine found no ladder and silently fell
-- back to its hardcoded literals. The rates were identical, so nothing computed
-- wrong, but an admin editing the Taxes page would have been editing a year the
-- engine was not reading.
--
-- Rates are unchanged: until a new Finance Act is announced, the current year runs
-- on the previous year's numbers. That is also what the service now does at read
-- time (see IncomeTaxConfigService.effectiveYear) — this migration just makes the
-- current year concrete so it is directly editable rather than inherited.
-- ─────────────────────────────────────────────────────────────────────────────

INSERT INTO income_tax_slabs (regime, financial_year, min_income, max_income, rate_percent, is_active)
SELECT s.regime, '2026-27', s.min_income, s.max_income, s.rate_percent, TRUE
  FROM income_tax_slabs s
 WHERE s.financial_year = '2025-26'
   AND s.is_active = TRUE
   AND NOT EXISTS (
        SELECT 1 FROM income_tax_slabs x
         WHERE x.financial_year = '2026-27' AND x.regime = s.regime
   );

INSERT INTO income_tax_config
    (regime, financial_year, standard_deduction, rebate_max, rebate_ceiling,
     rebate_basis, marginal_relief, cess_percent, is_default_regime, updated_by)
SELECT c.regime, '2026-27', c.standard_deduction, c.rebate_max, c.rebate_ceiling,
       c.rebate_basis, c.marginal_relief, c.cess_percent, c.is_default_regime,
       'migration V43 (carried from 2025-26)'
  FROM income_tax_config c
 WHERE c.financial_year = '2025-26'
   AND NOT EXISTS (
        SELECT 1 FROM income_tax_config x
         WHERE x.financial_year = '2026-27' AND x.regime = c.regime
   );
