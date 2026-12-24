-- PF policy flag: when TRUE, cap PF-eligible wages at the statutory ₹15,000 base
-- (= ₹1,800/month employee share). Default FALSE = PF on full (Basic + DA).
ALTER TABLE company_settings
    ADD COLUMN IF NOT EXISTS pf_apply_statutory_ceiling BOOLEAN NOT NULL DEFAULT FALSE;
