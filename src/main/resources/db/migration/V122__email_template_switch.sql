-- Every automated e-mail can be reworded in Settings (owner, 2026-12-15); the ones that did not exist before can also be switched
-- on or off. NULL means "as built in": off for the new notices, always on for the ones that were already sent.
ALTER TABLE email_templates ADD COLUMN IF NOT EXISTS enabled BOOLEAN;
