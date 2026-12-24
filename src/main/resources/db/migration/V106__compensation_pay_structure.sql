-- V106: the company's pay structure for compensation, and what each request is for.
--
-- Until now a request was a "bonus", a "raise" or a "payment", checked against two global figures: an amount above which HR had
-- to approve (V104), and "two a year". Neither says what an IT company actually pays. Two changes replace them:
--
--   1. EVERY request goes to HR, whatever its size, so there is no approval amount any more. The columns that held it (and the
--      two global yearly limits) are dropped.
--   2. Each kind of pay is a PAY TYPE with its own least and most amount and its own number of times a year: an annual
--      increment is once a year, a festival bonus once a year, a spot award up to four times, a quarterly performance allowance
--      four times. The table below is that structure, seeded with a starting structure for an IT company that Admin can change in
--      Settings (every change needs a reason and tells HR). A request names its pay type; its amount is checked against that
--      type's range and its yearly count against that type's limit.
--
-- basis says what min_value and max_value are measured in:
--   RUPEES          rupees
--   PERCENT_OF_CTC  percent of the person's annual CTC (for an increment: the percentage rise on the current CTC)
--   MONTHS_OF_PAY   months of the person's monthly pay (annual CTC / 12): used for the salary of a skipped month
-- manual = false marks a type the system creates itself (the arrears a back-dated raise owes), which nobody proposes or edits.
-- max_per_year = 0 means no yearly limit. The year is the financial year (April to March) of the pay month the request is for.

CREATE TABLE IF NOT EXISTS compensation_pay_types (
    code          VARCHAR(40)   PRIMARY KEY,
    kind          VARCHAR(30)   NOT NULL,
    label         VARCHAR(120)  NOT NULL,
    basis         VARCHAR(20)   NOT NULL,
    min_value     NUMERIC(15,2) NOT NULL,
    max_value     NUMERIC(15,2) NOT NULL,
    max_per_year  INTEGER       NOT NULL,
    manual        BOOLEAN       NOT NULL DEFAULT TRUE,
    sort_order    INTEGER       NOT NULL,
    note          VARCHAR(300),
    CONSTRAINT chk_pay_type_kind  CHECK (kind IN ('INCREMENT', 'BONUS', 'PERFORMANCE_ALLOWANCE', 'ARREARS')),
    CONSTRAINT chk_pay_type_basis CHECK (basis IN ('RUPEES', 'PERCENT_OF_CTC', 'MONTHS_OF_PAY')),
    CONSTRAINT chk_pay_type_range CHECK (min_value >= 0 AND max_value >= min_value),
    CONSTRAINT chk_pay_type_limit CHECK (max_per_year BETWEEN 0 AND 12)
);

-- The starting structure for an IT company. Nothing here is the company's own decision until Admin reviews it in Settings.
INSERT INTO compensation_pay_types (code, kind, label, basis, min_value, max_value, max_per_year, manual, sort_order, note) VALUES
 ('ANNUAL_INCREMENT', 'INCREMENT', 'Annual increment (appraisal)', 'PERCENT_OF_CTC', 3, 20, 1, TRUE, 10,
  'Once a year at the appraisal. Most IT companies give 5 to 12%, the best performers up to 20%; under 3% is not worth a revision.'),
 ('PROMOTION_INCREMENT', 'INCREMENT', 'Promotion or role-change increment', 'PERCENT_OF_CTC', 8, 30, 1, TRUE, 20,
  'When someone is promoted or moves to a bigger role. Together with the annual increment that is at most two raises a year.'),
 ('PERFORMANCE_BONUS', 'BONUS', 'Annual performance bonus (variable pay)', 'PERCENT_OF_CTC', 5, 20, 1, TRUE, 30,
  'Once a year, after the appraisal, as a share of the annual CTC.'),
 ('FESTIVAL_BONUS', 'BONUS', 'Festival bonus (Diwali)', 'RUPEES', 2000, 25000, 1, TRUE, 40,
  'Once a year, around Diwali.'),
 ('SPOT_AWARD', 'BONUS', 'Spot award (recognition)', 'RUPEES', 1000, 10000, 4, TRUE, 50,
  'For good work noticed on the spot. Up to four a year.'),
 ('REFERRAL_BONUS', 'BONUS', 'Referral bonus', 'RUPEES', 5000, 50000, 6, TRUE, 60,
  'When someone the employee referred has joined and stayed. Up to six a year.'),
 ('RETENTION_BONUS', 'BONUS', 'Joining or retention bonus', 'PERCENT_OF_CTC', 5, 25, 1, TRUE, 70,
  'To bring someone in or to keep someone the company cannot afford to lose. Once a year.'),
 ('QUARTERLY_PERFORMANCE_ALLOWANCE', 'PERFORMANCE_ALLOWANCE', 'Quarterly performance allowance', 'RUPEES', 1500, 15000, 4, TRUE, 80,
  'Paid each quarter, so four times a year.'),
 ('ARREARS_INCREMENT', 'ARREARS', 'Arrears: raise difference for past months', 'RUPEES', 0, 10000000, 0, FALSE, 90,
  'Worked out by the system when a raise starts in a month that is already paid. Nobody enters it.'),
 ('ARREARS_SKIPPED_SALARY', 'ARREARS', 'Arrears: salary of a skipped month', 'MONTHS_OF_PAY', 0.25, 1, 12, TRUE, 100,
  'For a month whose salary was not paid at all (for example because of financial difficulty). Up to one full month of pay, for a month OFPS holds no payroll for.')
ON CONFLICT (code) DO NOTHING;

-- Each request names its pay type. relates_from / relates_to are the first and last pay month (cycle starts) an arrears request is
-- about, so the screens and the tax note can say which financial year the money belongs to; null for everything else.
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS pay_type     VARCHAR(40);
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS relates_from DATE;
ALTER TABLE compensation_requests ADD COLUMN IF NOT EXISTS relates_to   DATE;

-- Requests made before pay types existed get the type that fits their kind best.
UPDATE compensation_requests SET pay_type = CASE
        WHEN kind = 'INCREMENT'             THEN 'ANNUAL_INCREMENT'
        WHEN kind = 'BONUS'                 THEN 'PERFORMANCE_BONUS'
        WHEN kind = 'PERFORMANCE_ALLOWANCE' THEN 'QUARTERLY_PERFORMANCE_ALLOWANCE'
        WHEN kind = 'ARREARS' AND source = 'INCREMENT' THEN 'ARREARS_INCREMENT'
        ELSE 'ARREARS_SKIPPED_SALARY' END
    WHERE pay_type IS NULL;

CREATE INDEX IF NOT EXISTS idx_comp_req_pay_type ON compensation_requests (employee_id, pay_type, status);

-- No approval amount and no two global yearly limits any more (V104): every request goes to HR, and each pay type has its own limit.
-- The last-change columns of V105 stay: they now record who last changed the pay structure, when, and why.
ALTER TABLE company_settings DROP COLUMN IF EXISTS compensation_approval_threshold;
ALTER TABLE company_settings DROP COLUMN IF EXISTS compensation_max_bonuses_per_year;
ALTER TABLE company_settings DROP COLUMN IF EXISTS compensation_max_raises_per_year;
