-- Fresher onboarding: admin-provisioned accounts carry a temporary password and
-- must be changed on first login. The flag is set when the account is created by
-- the admin (welcome-credentials mail) and cleared on the first password change.
ALTER TABLE users ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN DEFAULT FALSE;
