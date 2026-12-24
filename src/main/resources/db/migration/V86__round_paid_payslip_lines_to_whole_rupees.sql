-- Whole-rupee payroll: every payslip line (earnings, LOP, PF, ESI, PT, TDS, net) is a whole rupee,
-- paise .01-.50 round DOWN and .51-.99 round UP. Applies the same rule to months already PAID:
-- payroll_records, the matching payslips, and the run totals. Net = gross - total deductions still
-- holds on every row (deltas are applied, nothing is re-derived from scratch). Idempotent: whole
-- numbers are unchanged by a second pass. LOP is recomputed from the whole-rupee gross.
-- half-down on numeric x:  CEIL(x - 0.5)

CREATE TEMP TABLE _wr ON COMMIT DROP AS
SELECT r.id AS record_id, r.employee_id, r.month, r.year,
       CEIL(COALESCE(r.gross_earnings,0) - 0.5)                                   AS gross,
       CEIL(COALESCE(r.basic,0) - 0.5)                                            AS basic,
       CEIL(COALESCE(r.hra,0) - 0.5)                                              AS hra,
       CEIL(COALESCE(r.conveyance,0) - 0.5)                                       AS conv,
       CEIL(COALESCE(r.medical,0) - 0.5)                                          AS med,
       COALESCE(r.da,0)                                                           AS da,
       CEIL(COALESCE(r.pf,0) - 0.5)                                               AS pf,
       CEIL(COALESCE(r.esi,0) - 0.5)                                              AS esi,
       CEIL(COALESCE(r.professional_tax,0) - 0.5)                                 AS pt,
       CEIL(COALESCE(r.tds,0) - 0.5)                                              AS tds,
       CASE WHEN COALESCE(r.lop_days,0) > 0 AND COALESCE(r.cycle_days,0) > 0
            THEN CEIL(CEIL(COALESCE(r.gross_earnings,0) - 0.5) * r.lop_days / r.cycle_days - 0.5)
            ELSE 0 END                                                            AS lop,
       COALESCE(r.gross_earnings,0)                                               AS old_gross,
       COALESCE(r.pf,0)+COALESCE(r.esi,0)+COALESCE(r.professional_tax,0)+COALESCE(r.tds,0)+COALESCE(r.lop_amount,0) AS old_stat
FROM payroll_records r
JOIN payroll_runs run ON run.id = r.run_id
WHERE run.status = 'PAID';

ALTER TABLE _wr ADD COLUMN special numeric, ADD COLUMN total_ded numeric, ADD COLUMN net numeric;
UPDATE _wr SET special = gross - (basic + hra + conv + med + da);
UPDATE _wr w SET
    total_ded = COALESCE(r.total_deductions,0) - w.old_stat + (w.pf + w.esi + w.pt + w.tds + w.lop),
    net       = COALESCE(r.net_pay,0) + (w.gross - w.old_gross)
                - ((COALESCE(r.total_deductions,0) - w.old_stat + (w.pf + w.esi + w.pt + w.tds + w.lop)) - COALESCE(r.total_deductions,0))
FROM payroll_records r WHERE r.id = w.record_id;

UPDATE payslips p SET
    gross_salary = w.gross, total_earnings = w.gross,
    basic_salary = w.basic, hra = w.hra,
    conveyance = w.conv, convenience_allowance = w.conv,
    medical = w.med, medical_allowance = w.med,
    special_allowance = w.special,
    pf_employee = w.pf, pf = w.pf, esi_employee = w.esi, esi = w.esi,
    professional_tax = w.pt, tds = w.tds,
    lop_deduction = w.lop, lop = w.lop,
    total_deductions = w.total_ded,
    net_pay = w.net, net_salary = w.net
FROM _wr w
WHERE p.employee_id = w.employee_id AND p.month = w.month AND p.year = w.year
  AND p.status IN ('PAID', 'Locked');

UPDATE payroll_records r SET
    gross_earnings = w.gross, basic = w.basic, hra = w.hra, conveyance = w.conv, medical = w.med,
    special_allowance = w.special,
    pf = w.pf, esi = w.esi, professional_tax = w.pt, tds = w.tds, lop_amount = w.lop,
    total_deductions = w.total_ded, net_pay = w.net,
    net_gross_after_lop = w.gross - w.lop
FROM _wr w WHERE r.id = w.record_id;

UPDATE payroll_runs run SET
    total_gross = agg.g, total_gross_pay = agg.g,
    total_deductions = agg.d, total_net = agg.n, total_net_pay = agg.n
FROM (SELECT run_id, SUM(gross_earnings) g, SUM(total_deductions) d, SUM(net_pay) n
      FROM payroll_records
      WHERE run_id IN (SELECT DISTINCT r.run_id FROM payroll_records r JOIN _wr w ON w.record_id = r.id)
      GROUP BY run_id) agg
WHERE run.id = agg.run_id;
