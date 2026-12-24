-- V123: raises can be any percentage (no 3%–20% or 8%–30% cap).
--
-- A 0 least or 0 most on an INCREMENT pay type means no lower/upper percentage limit
-- (matching max_per_year = 0 meaning no yearly limit). Admin can still set bounds in
-- Settings -> Payroll if a cap is wanted later.

ALTER TABLE compensation_pay_types DROP CONSTRAINT IF EXISTS chk_pay_type_range;
ALTER TABLE compensation_pay_types
    ADD CONSTRAINT chk_pay_type_range CHECK (
        min_value >= 0 AND (max_value >= min_value OR (kind = 'INCREMENT' AND max_value = 0))
    );

UPDATE compensation_pay_types
SET min_value = 0, max_value = 0
WHERE code IN ('ANNUAL_INCREMENT', 'PROMOTION_INCREMENT') AND kind = 'INCREMENT';
