-- ══════════════════════════════════════════════════════════════════
-- V66__jan_to_jul_payroll_and_august_draft.sql
-- 1. Sync real emails for all 6 canonical employees across all tables
-- 2. Maintain completed payroll runs & payslips for Jan to Jul 2026 (all 6 employees)
-- 3. Set August 2026 as current active/DRAFT month
-- ══════════════════════════════════════════════════════════════════

-- 1. Ensure employee emails & names are exact
UPDATE employees SET email = 'c.siva@oryfolks.com', name = 'Siva Kumar Chundru' WHERE employee_id = 'EMP-2024-001';
UPDATE employees SET email = 'r.rahul@oryfolks.com', name = 'Rahul Ravula' WHERE employee_id = 'EMP-2024-002';
UPDATE employees SET email = 'c.raviteja@oryfolks.com', name = 'Raviteja Chinnipireddy' WHERE employee_id = 'EMP-2024-003';
UPDATE employees SET email = 'c.thanusree@oryfolks.com', name = 'Thanusree Challagundla' WHERE employee_id = 'EMP-2024-004';
UPDATE employees SET email = 'u.neelakant@oryfolks.com', name = 'Neelakant Chandrasekhar Ullagaddi' WHERE employee_id = 'EMP-2024-005';
UPDATE employees SET email = 'p.thanusha@oryfolks.com', name = 'Thanusha Pamuru' WHERE employee_id = 'EMP-DEMO';

-- 2. Delete non-canonical records and clean dispatch log
DELETE FROM payslip_dispatch_log 
WHERE employee_id NOT IN ('EMP-2024-001', 'EMP-2024-002', 'EMP-2024-003', 'EMP-2024-004', 'EMP-2024-005', 'EMP-DEMO');

DELETE FROM payslips 
WHERE employee_id NOT IN ('EMP-2024-001', 'EMP-2024-002', 'EMP-2024-003', 'EMP-2024-004', 'EMP-2024-005', 'EMP-DEMO');

DELETE FROM payroll_records 
WHERE employee_id NOT IN ('EMP-2024-001', 'EMP-2024-002', 'EMP-2024-003', 'EMP-2024-004', 'EMP-2024-005', 'EMP-DEMO');

-- 3. Upsert payroll runs for January 2026 through August 2026
DO $$
DECLARE
    months text[] := ARRAY['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August'];
    m text;
    r_id uuid;
    r_status text;
    r_gross numeric := 445253.40;
    r_net numeric := 399002.98;
    r_ded numeric := 46250.42;
    pay_d date;
    c_start date;
    c_end date;
    p_label text;
BEGIN
    FOR i IN 1..8 LOOP
        m := months[i];
        
        IF m = 'August' THEN
            r_status := 'DRAFT';
            r_gross := 0.00;
            r_net := 0.00;
            r_ded := 0.00;
            pay_d := '2026-08-31'::date;
            c_start := '2026-07-21'::date;
            c_end := '2026-08-20'::date;
            p_label := 'AUG 2026';
        ELSE
            r_status := 'PAID';
            r_gross := 445253.40;
            r_net := 399002.98;
            r_ded := 46250.42;
            pay_d := ('2026-' || LPAD(i::text, 2, '0') || '-28')::date;
            c_start := ('2026-' || LPAD(i::text, 2, '0') || '-01')::date;
            c_end := ('2026-' || LPAD(i::text, 2, '0') || '-25')::date;
            p_label := UPPER(SUBSTRING(m FROM 1 FOR 3)) || ' 2026';
        END IF;

        -- Find or insert payroll_run
        SELECT id INTO r_id FROM payroll_runs WHERE month = m AND year = 2026;
        IF r_id IS NULL THEN
            r_id := gen_random_uuid();
            INSERT INTO payroll_runs (id, run_name, month, year, status, total_employees, total_gross, total_net, total_deductions, total_gross_pay, total_net_pay, period_label, cycle_start, cycle_end, pay_date, processed_by, processed_at, initiated_by, approved_by, created_at)
            VALUES (r_id, 'Payroll - ' || m || ' 2026', m, 2026, r_status, 6, r_gross, r_net, r_ded, r_gross, r_net, p_label, c_start, c_end, pay_d, 'admin', CURRENT_TIMESTAMP, 'admin', 'admin', CURRENT_TIMESTAMP);
        ELSE
            UPDATE payroll_runs 
            SET status = r_status, total_employees = 6, 
                total_gross = r_gross, total_net = r_net, total_deductions = r_ded,
                total_gross_pay = r_gross, total_net_pay = r_net,
                period_label = p_label, cycle_start = c_start, cycle_end = c_end, pay_date = pay_d,
                processed_by = 'admin', processed_at = CURRENT_TIMESTAMP
            WHERE id = r_id;
        END IF;

        -- For completed months (Jan - Jul), ensure 6 payroll_records, 6 payslips, and 6 dispatch logs exist
        IF m != 'August' THEN
            -- EMP-2024-001 (Siva Kumar Chundru)
            INSERT INTO payroll_records (run_id, employee_id, month, year, pay_date, cycle_days, present_days, lop_days, basic, hra, da, conveyance, medical, special_allowance, performance_allowance, gross_earnings, pf, professional_tax, tds, esi, lop_amount, total_deductions, net_pay, net_gross_after_lop, computation_status, status)
            VALUES (r_id, 'EMP-2024-001', m, 2026, pay_d, 30, 29, 1, 47500.00, 23750.00, 0, 1600.00, 1250.00, 17272.20, 0, 91372.20, 1800.00, 200.00, 3045.74, 0, 3627.80, 5045.74, 86326.46, 91372.20, 'COMPUTED', 'PAID')
            ON CONFLICT DO NOTHING;

            INSERT INTO payslips (employee_id, employee_name, month, year, gross_salary, basic_salary, hra, conveyance, medical, special_allowance, total_earnings, pf_employee, professional_tax, tds, lop_deduction, total_deductions, net_pay, calendar_days, working_days, present_days, lop_days, status, pay_date, generated_at)
            VALUES ('EMP-2024-001', 'Siva Kumar Chundru', m, 2026, 91372.20, 47500.00, 23750.00, 1600.00, 1250.00, 17272.20, 91372.20, 1800.00, 200.00, 3045.74, 3627.80, 5045.74, 86326.46, 30, 22, 21, 1, 'PAID', pay_d, CURRENT_TIMESTAMP)
            ON CONFLICT (employee_id, month, year) DO UPDATE SET 
                employee_name = 'Siva Kumar Chundru', gross_salary = 91372.20, net_pay = 86326.46, status = 'PAID';

            -- EMP-2024-002 (Rahul Ravula)
            INSERT INTO payroll_records (run_id, employee_id, month, year, pay_date, cycle_days, present_days, lop_days, basic, hra, da, conveyance, medical, special_allowance, performance_allowance, gross_earnings, pf, professional_tax, tds, esi, lop_amount, total_deductions, net_pay, net_gross_after_lop, computation_status, status)
            VALUES (r_id, 'EMP-2024-002', m, 2026, pay_d, 30, 28, 2, 42500.00, 21250.00, 0, 1600.00, 1250.00, 14964.60, 0, 81564.60, 1800.00, 200.00, 13952.64, 0, 3435.40, 15952.64, 65611.96, 81564.60, 'COMPUTED', 'PAID')
            ON CONFLICT DO NOTHING;

            INSERT INTO payslips (employee_id, employee_name, month, year, gross_salary, basic_salary, hra, conveyance, medical, special_allowance, total_earnings, pf_employee, professional_tax, tds, lop_deduction, total_deductions, net_pay, calendar_days, working_days, present_days, lop_days, status, pay_date, generated_at)
            VALUES ('EMP-2024-002', 'Rahul Ravula', m, 2026, 81564.60, 42500.00, 21250.00, 1600.00, 1250.00, 14964.60, 81564.60, 1800.00, 200.00, 13952.64, 3435.40, 15952.64, 65611.96, 30, 22, 20, 2, 'PAID', pay_d, CURRENT_TIMESTAMP)
            ON CONFLICT (employee_id, month, year) DO UPDATE SET 
                employee_name = 'Rahul Ravula', gross_salary = 81564.60, net_pay = 65611.96, status = 'PAID';

            -- EMP-2024-003 (Raviteja Chinnipireddy)
            INSERT INTO payroll_records (run_id, employee_id, month, year, pay_date, cycle_days, present_days, lop_days, basic, hra, da, conveyance, medical, special_allowance, performance_allowance, gross_earnings, pf, professional_tax, tds, esi, lop_amount, total_deductions, net_pay, net_gross_after_lop, computation_status, status)
            VALUES (r_id, 'EMP-2024-003', m, 2026, pay_d, 30, 28, 2, 35000.00, 17500.00, 0, 1600.00, 1250.00, 11503.20, 0, 66853.20, 1800.00, 200.00, 9912.88, 0, 3146.80, 11912.88, 54940.32, 66853.20, 'COMPUTED', 'PAID')
            ON CONFLICT DO NOTHING;

            INSERT INTO payslips (employee_id, employee_name, month, year, gross_salary, basic_salary, hra, conveyance, medical, special_allowance, total_earnings, pf_employee, professional_tax, tds, lop_deduction, total_deductions, net_pay, calendar_days, working_days, present_days, lop_days, status, pay_date, generated_at)
            VALUES ('EMP-2024-003', 'Raviteja Chinnipireddy', m, 2026, 66853.20, 35000.00, 17500.00, 1600.00, 1250.00, 11503.20, 66853.20, 1800.00, 200.00, 9912.88, 3146.80, 11912.88, 54940.32, 30, 22, 20, 2, 'PAID', pay_d, CURRENT_TIMESTAMP)
            ON CONFLICT (employee_id, month, year) DO UPDATE SET 
                employee_name = 'Raviteja Chinnipireddy', gross_salary = 66853.20, net_pay = 54940.32, status = 'PAID';

            -- EMP-2024-004 (Thanusree Challagundla)
            INSERT INTO payroll_records (run_id, employee_id, month, year, pay_date, cycle_days, present_days, lop_days, basic, hra, da, conveyance, medical, special_allowance, performance_allowance, gross_earnings, pf, professional_tax, tds, esi, lop_amount, total_deductions, net_pay, net_gross_after_lop, computation_status, status)
            VALUES (r_id, 'EMP-2024-004', m, 2026, pay_d, 30, 30, 0, 30000.00, 15000.00, 0, 1600.00, 1250.00, 9195.60, 0, 57045.60, 1800.00, 200.00, 0.00, 0, 0.00, 2000.00, 55045.60, 57045.60, 'COMPUTED', 'PAID')
            ON CONFLICT DO NOTHING;

            INSERT INTO payslips (employee_id, employee_name, month, year, gross_salary, basic_salary, hra, conveyance, medical, special_allowance, total_earnings, pf_employee, professional_tax, tds, lop_deduction, total_deductions, net_pay, calendar_days, working_days, present_days, lop_days, status, pay_date, generated_at)
            VALUES ('EMP-2024-004', 'Thanusree Challagundla', m, 2026, 57045.60, 30000.00, 15000.00, 1600.00, 1250.00, 9195.60, 57045.60, 1800.00, 200.00, 0.00, 0.00, 2000.00, 55045.60, 30, 22, 22, 0, 'PAID', pay_d, CURRENT_TIMESTAMP)
            ON CONFLICT (employee_id, month, year) DO UPDATE SET 
                employee_name = 'Thanusree Challagundla', gross_salary = 57045.60, net_pay = 55045.60, status = 'PAID';

            -- EMP-2024-005 (Neelakant Chandrasekhar Ullagaddi)
            INSERT INTO payroll_records (run_id, employee_id, month, year, pay_date, cycle_days, present_days, lop_days, basic, hra, da, conveyance, medical, special_allowance, performance_allowance, gross_earnings, pf, professional_tax, tds, esi, lop_amount, total_deductions, net_pay, net_gross_after_lop, computation_status, status)
            VALUES (r_id, 'EMP-2024-005', m, 2026, pay_d, 30, 29, 1, 40000.00, 20000.00, 0, 1600.00, 1250.00, 13810.80, 0, 76660.80, 1800.00, 200.00, 2555.36, 0, 3339.20, 4555.36, 72105.44, 76660.80, 'COMPUTED', 'PAID')
            ON CONFLICT DO NOTHING;

            INSERT INTO payslips (employee_id, employee_name, month, year, gross_salary, basic_salary, hra, conveyance, medical, special_allowance, total_earnings, pf_employee, professional_tax, tds, lop_deduction, total_deductions, net_pay, calendar_days, working_days, present_days, lop_days, status, pay_date, generated_at)
            VALUES ('EMP-2024-005', 'Neelakant Chandrasekhar Ullagaddi', m, 2026, 76660.80, 40000.00, 20000.00, 1600.00, 1250.00, 13810.80, 76660.80, 1800.00, 200.00, 2555.36, 3339.20, 4555.36, 72105.44, 30, 22, 21, 1, 'PAID', pay_d, CURRENT_TIMESTAMP)
            ON CONFLICT (employee_id, month, year) DO UPDATE SET 
                employee_name = 'Neelakant Chandrasekhar Ullagaddi', gross_salary = 76660.80, net_pay = 72105.44, status = 'PAID';

            -- EMP-DEMO (Thanusha Pamuru)
            INSERT INTO payroll_records (run_id, employee_id, month, year, pay_date, cycle_days, present_days, lop_days, basic, hra, da, conveyance, medical, special_allowance, performance_allowance, gross_earnings, pf, professional_tax, tds, esi, lop_amount, total_deductions, net_pay, net_gross_after_lop, computation_status, status)
            VALUES (r_id, 'EMP-DEMO', m, 2026, pay_d, 30, 28, 2, 37500.00, 18750.00, 0, 1600.00, 1250.00, 12657.00, 0, 71757.00, 1800.00, 200.00, 4783.80, 0, 3243.00, 6783.80, 64973.20, 71757.00, 'COMPUTED', 'PAID')
            ON CONFLICT DO NOTHING;

            INSERT INTO payslips (employee_id, employee_name, month, year, gross_salary, basic_salary, hra, conveyance, medical, special_allowance, total_earnings, pf_employee, professional_tax, tds, lop_deduction, total_deductions, net_pay, calendar_days, working_days, present_days, lop_days, status, pay_date, generated_at)
            VALUES ('EMP-DEMO', 'Thanusha Pamuru', m, 2026, 71757.00, 37500.00, 18750.00, 1600.00, 1250.00, 12657.00, 71757.00, 1800.00, 200.00, 4783.80, 3243.00, 6783.80, 64973.20, 30, 22, 20, 2, 'PAID', pay_d, CURRENT_TIMESTAMP)
            ON CONFLICT (employee_id, month, year) DO UPDATE SET 
                employee_name = 'Thanusha Pamuru', gross_salary = 71757.00, net_pay = 64973.20, status = 'PAID';

            -- Upsert dispatch logs for each of the 6 employees with their real email
            INSERT INTO payslip_dispatch_log (run_id, employee_id, email_address, status, sent_at, retry_count)
            VALUES 
                (r_id, 'EMP-2024-001', 'c.siva@oryfolks.com', 'SENT', CURRENT_TIMESTAMP, 0),
                (r_id, 'EMP-2024-002', 'r.rahul@oryfolks.com', 'SENT', CURRENT_TIMESTAMP, 0),
                (r_id, 'EMP-2024-003', 'c.raviteja@oryfolks.com', 'SENT', CURRENT_TIMESTAMP, 0),
                (r_id, 'EMP-2024-004', 'c.thanusree@oryfolks.com', 'SENT', CURRENT_TIMESTAMP, 0),
                (r_id, 'EMP-2024-005', 'u.neelakant@oryfolks.com', 'SENT', CURRENT_TIMESTAMP, 0),
                (r_id, 'EMP-DEMO',     'p.thanusha@oryfolks.com', 'SENT', CURRENT_TIMESTAMP, 0)
            ON CONFLICT DO NOTHING;
        END IF;

    END LOOP;
END $$;

-- 4. Ensure all payslip dispatch log emails match the current employee emails
UPDATE payslip_dispatch_log pdl
SET email_address = e.email
FROM employees e
WHERE pdl.employee_id = e.employee_id AND e.email IS NOT NULL;

-- 5. Deduplicate payslip_dispatch_log
DELETE FROM payslip_dispatch_log a
USING payslip_dispatch_log b
WHERE a.id < b.id 
  AND a.run_id = b.run_id 
  AND a.employee_id = b.employee_id;
