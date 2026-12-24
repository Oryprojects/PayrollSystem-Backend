-- The pay cycle can be chosen (21st to 20th, 26th to 25th, or last working day to last working day). A choice takes effect from a
-- pay month, so that months already paid keep the dates they had (owner, 2026-12-15). No row means the 21st to the 20th.
CREATE TABLE IF NOT EXISTS pay_cycle_changes (
    from_month  DATE         PRIMARY KEY,
    rule        VARCHAR(30)  NOT NULL,
    changed_by  VARCHAR(255),
    changed_at  TIMESTAMP
);

-- Working days HR has after the attendance cutoff to finish the review: 2, 1 or none.
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS hr_review_days INTEGER DEFAULT 2;
