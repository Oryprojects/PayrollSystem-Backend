-- V107: the note under each pay type says what the pay is for, never a figure.
--
-- V106's notes carried the starting figures in words ("Up to four a year", "Once a year", "under 3% is not worth a revision").
-- Admin can change those figures, and the screens then showed a note that contradicted the table beside it: found on the real stack
-- with a spot award at 6 a year and "Up to four a year" under it. The figures are in the table and in the words the server builds from
-- it (range_text, limit_text), so they cannot disagree with themselves; the note is only for what the pay is.
-- V106 itself is left as it was: a migration that has been shipped is never edited.

UPDATE compensation_pay_types SET note = 'The yearly appraisal raise, as a percentage rise on the CTC the person has now.' WHERE code = 'ANNUAL_INCREMENT';
UPDATE compensation_pay_types SET note = 'A raise for a promotion or a move to a bigger role. It counts separately from the annual increment.' WHERE code = 'PROMOTION_INCREMENT';
UPDATE compensation_pay_types SET note = 'Variable pay after the appraisal, as a share of the annual CTC.' WHERE code = 'PERFORMANCE_BONUS';
UPDATE compensation_pay_types SET note = 'A festival bonus, usually around Diwali.' WHERE code = 'FESTIVAL_BONUS';
UPDATE compensation_pay_types SET note = 'For good work noticed on the spot.' WHERE code = 'SPOT_AWARD';
UPDATE compensation_pay_types SET note = 'When someone the employee referred has joined and stayed.' WHERE code = 'REFERRAL_BONUS';
UPDATE compensation_pay_types SET note = 'To bring someone in, or to keep someone the company cannot afford to lose, as a share of the annual CTC.' WHERE code = 'RETENTION_BONUS';
UPDATE compensation_pay_types SET note = 'An allowance for a quarter of good performance.' WHERE code = 'QUARTERLY_PERFORMANCE_ALLOWANCE';
UPDATE compensation_pay_types SET note = 'Worked out by the system when a raise starts in a month that is already paid. Nobody enters it.' WHERE code = 'ARREARS_INCREMENT';
UPDATE compensation_pay_types SET note = 'For a month whose salary was not paid at all (for example because of financial difficulty), for a month OFPS holds no payroll for. Measured in months of that month''s pay.' WHERE code = 'ARREARS_SKIPPED_SALARY';
