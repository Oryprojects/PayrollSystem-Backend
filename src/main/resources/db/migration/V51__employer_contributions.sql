-- V51: employer PF/ESI contribution columns on payroll_records.
--
-- The employer's PF share was always computed in memory (PayrollService.computeCoreFromCtc
-- -> CoreComputation.employerPf) but never persisted or shown anywhere — testing raised it
-- as "missing" even though the Settings statutory tab references it, because nothing
-- downstream (payroll_records, payslips, the PDF) ever carried the value through. Employer
-- ESI didn't exist as a computed figure at all. Both are informational only: tracked for
-- reporting/transparency on the payslip, never subtracted from gross or net pay.

ALTER TABLE payroll_records ADD COLUMN IF NOT EXISTS employer_pf  NUMERIC(15,2) DEFAULT 0;
ALTER TABLE payroll_records ADD COLUMN IF NOT EXISTS employer_esi NUMERIC(15,2) DEFAULT 0;

-- payslips.pf_employer / esi_employer already exist (V3__payroll_module.sql) but have never
-- been read or written by any Java code — no new columns needed there, just wiring.
