-- ─────────────────────────────────────────────────────────────────────────────
-- Carry the AP professional-tax ladder forward into FY 2026-27.
--
-- pt_slabs has always been keyed by financial_year, but PtSlabService read a
-- hardcoded '2025-26', so the column was decorative: the Taxes page could offer a
-- year selector that PT quietly ignored. The service now resolves the year properly
-- and falls back to the newest configured earlier year (PtSlabService.effectiveYear),
-- mirroring what V43 did for income tax.
--
-- This migration makes the current year concrete so it is directly editable rather
-- than inherited. Rates are unchanged — AP has not revised its PT slabs — so no
-- payslip figure moves: FY 2026-27 resolves to these rows instead of falling back to
-- the 2025-26 rows, and the two ladders are identical.
--
-- Idempotent: skipped entirely if 2026-27 already has a ladder.
-- ─────────────────────────────────────────────────────────────────────────────

INSERT INTO pt_slabs
    (min_salary, max_salary, monthly_pt, state_code, financial_year, is_active)
SELECT p.min_salary, p.max_salary, p.monthly_pt, p.state_code, '2026-27', TRUE
  FROM pt_slabs p
 WHERE p.financial_year = '2025-26'
   AND p.is_active = TRUE
   AND NOT EXISTS (
        SELECT 1 FROM pt_slabs x
         WHERE x.financial_year = '2026-27'
           AND x.state_code = p.state_code
           AND x.is_active = TRUE
   );
