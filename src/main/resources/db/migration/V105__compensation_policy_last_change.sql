-- V105: who last changed the company's compensation figures (V104), when, and why.
--
-- The figures decide how much of a manager's payments reaches HR, so a change to them is something HR should be able to see and
-- ask about, not only find in the audit log. Setting the figures now needs a reason, and the last change is kept here so that HR's
-- queue and the Settings card can say "last changed by X on Y: reason" without searching the audit log, which holds every action
-- in the system. The audit log still has every change, in full.
--
-- NULL = the figures have never been changed from Settings.
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS compensation_policy_changed_by     VARCHAR(100);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS compensation_policy_changed_at     TIMESTAMP;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS compensation_policy_change_reason  VARCHAR(500);
