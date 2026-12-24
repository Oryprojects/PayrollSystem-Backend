-- V36: capture WHO and WHEN rejected a department on a payroll run.
--   rejectByManager() nulls approved_by/approved_at on rejection (it genuinely wasn't
--   approved), so the approval-history feed (ApprovalsController.getApprovalHistory) had
--   no actor or timestamp to display/sort a rejection by (QA bug RUN-016: rejection showed
--   with no visible decision time). Both are cleared by resetDepartmentToPending alongside
--   rejection_reason.
ALTER TABLE payroll_approvals ADD COLUMN rejected_at TIMESTAMP;
ALTER TABLE payroll_approvals ADD COLUMN rejected_by VARCHAR(255);
