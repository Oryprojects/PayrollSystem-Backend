-- Companion to V47: the historical payslip Excel import (PayrollImportController)
-- validated nothing, so a negative LOP/working-days cell in an uploaded sheet was
-- saved onto an employee-visible "Locked" payslip. The controller now rejects such
-- rows; these CHECKs are the database backstop for every payslip write path.

UPDATE payslips SET lop_days     = 0 WHERE lop_days     < 0;
UPDATE payslips SET working_days = 0 WHERE working_days < 0;

ALTER TABLE payslips
    ADD CONSTRAINT chk_payslips_lop_days_non_negative
    CHECK (lop_days IS NULL OR lop_days >= 0);

ALTER TABLE payslips
    ADD CONSTRAINT chk_payslips_working_days_non_negative
    CHECK (working_days IS NULL OR working_days >= 0);
