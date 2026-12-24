-- ══════════════════════════════════════════════════════════════════
-- V75__remove_loan_advance_feature.sql
-- Removes the employee Loan/Salary-Advance feature end-to-end, per an
-- explicit product decision to drop it entirely (not hide it behind a
-- flag). The Java side (LoanController, LoanAdvanceRepository, LoanAdvance,
-- LoanCommitService, the loan-EMI-withheld-at-payment logic in
-- PayrollService/PayrollComputationService/BankFileService/
-- PayrollPayslipBatchService, the admin Approvals "Loans" tab, dashboard
-- pending-loan counts, the AI chat assistant's per-employee loan context,
-- and the CompanySettings.loanManagementEnabled feature flag) was removed
-- in the same change that added this migration.
--
-- ⚠️ NOT APPLIED as part of this change. The live database has real,
-- currently-ACTIVE loan data (e.g. employee EMP-2024-005 has an
-- outstanding balance), so dropping loan_advances is destructive. This
-- file only exists on disk until a human explicitly decides to run it
-- (`./mvnw flyway:migrate` or on next app boot with Flyway enabled).
--
-- Do NOT touch anything related to Section 24(b) home-loan-interest or
-- Section 80E education-loan-interest tax deductions (TaxDeclaration,
-- InvestmentProofDocument's HOME_LOAN_24B proof type, TaxCalculationService)
-- — those are an unrelated, still-live tax-declaration concept that merely
-- shares the substring "loan".
-- ══════════════════════════════════════════════════════════════════

-- ── 1. Drop the feature's own table ─────────────────────────────────
-- No other table has a foreign key into loan_advances (verified against
-- every migration that touches it: V2 create, V12/V24 column adds, V41
-- name-sync, V46 rejection_reason + history backfill, V64 cleanup — all
-- either create/alter loan_advances itself or SELECT/UPDATE/DELETE FROM
-- it, none reference it FROM another table), so a plain DROP is safe.
DROP TABLE IF EXISTS loan_advances;

-- ── 2. Drop the loan-EMI columns fed by the feature ─────────────────
ALTER TABLE payroll_records   DROP COLUMN IF EXISTS loan_emi;
ALTER TABLE payslips          DROP COLUMN IF EXISTS loan_deduction;
ALTER TABLE company_settings  DROP COLUMN IF EXISTS loan_management_enabled;

-- ── 3. Retire the LOAN domain from approval_history going forward ───
-- The ledger is append-only by contract (CLAUDE.md §5) — existing LOAN
-- decision rows are historical fact and are deliberately NOT deleted or
-- rewritten here. Instead the new CHECK is added NOT VALID: Postgres
-- skips validating pre-existing rows against it (so old LOAN rows are
-- left exactly as they are) but still enforces it for every INSERT/UPDATE
-- from this point on, so no new LOAN-domain row can ever be written again.
-- (Application code additionally never queries for domain = 'LOAN' any
-- more — see ApprovalHistoryRepository — so old LOAN rows are simply
-- invisible to every current read path, not merely blocked from growing.)
ALTER TABLE approval_history
    DROP CONSTRAINT IF EXISTS chk_approval_history_domain;
ALTER TABLE approval_history
    ADD CONSTRAINT chk_approval_history_domain CHECK (domain IN (
        'PROFILE_UPDATE', 'PAYROLL_DEPARTMENT',
        'ATTENDANCE_REVIEW', 'ATTENDANCE_PERIOD', 'ATTENDANCE_RECORD',
        'INVESTMENT_PROOF', 'EMPLOYEE_DOCUMENT', 'TAX_REGIME_CHANGE',
        'SALARY_STRUCTURE_CHANGE'
    )) NOT VALID;
