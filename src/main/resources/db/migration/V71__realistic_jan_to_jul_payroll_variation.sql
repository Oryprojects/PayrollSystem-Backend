-- ══════════════════════════════════════════════════════════════════
-- V71__realistic_jan_to_jul_payroll_variation.sql
-- V66/V67 hardcoded IDENTICAL LOP days, net pay, run totals and
-- processed_at time-of-day across every Jan-Jul 2026 PAID run for all
-- 6 canonical employees -- flagged by the user 2026-08-26 from the
-- Payroll Run History screen showing the exact same Gross/Net/
-- Processed-At on every row Jan-Jul. Real attendance varies monthly;
-- this migration introduces realistic per-employee, per-month LOP
-- days and recomputes lop_amount via the LopCalculator formula
-- (gross / calendar_days_in_month * lop_days, HALF_UP to 2dp --
-- CLAUDE.md section 6.2), holding PF/PT/TDS flat per employee across
-- the FY (correct behavior absent a declaration or salary change).
-- Run-level totals are re-derived as the sum across that month's 6
-- payslips. processed_at is spread across realistic distinct
-- dates/times before each month's pay_date instead of a repeated
-- constant time.
--
-- lop_days is kept as WHOLE numbers only: payslips.lop_days was
-- migrated to INTEGER in V24 (`ALTER TABLE payslips ALTER COLUMN
-- lop_days TYPE integer`), so a fractional half-day would risk a cast
-- error against live Postgres. payroll_records.lop_days is DOUBLE
-- PRECISION and could take fractions, but both tables are kept in
-- whole numbers here so they stay trivially consistent with each other.
-- ══════════════════════════════════════════════════════════════════

-- Siva Kumar Chundru (EMP-2024-001) -- January 2026: 0 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 31, lop_days = 0,
    lop_amount = 0.00, total_deductions = 5045.74,
    net_pay = 86326.46, net_gross_after_lop = 91372.20
WHERE employee_id = 'EMP-2024-001' AND month = 'January' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 31, lop_days = 0,
    working_days = 31, lop_deduction = 0.00,
    total_deductions = 5045.74, net_pay = 86326.46
WHERE employee_id = 'EMP-2024-001' AND month = 'January' AND year = 2026;

-- Rahul Ravula (EMP-2024-002) -- January 2026: 2 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 29, lop_days = 2,
    lop_amount = 5262.23, total_deductions = 21214.87,
    net_pay = 60349.73, net_gross_after_lop = 81564.60
WHERE employee_id = 'EMP-2024-002' AND month = 'January' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 29, lop_days = 2,
    working_days = 31, lop_deduction = 5262.23,
    total_deductions = 21214.87, net_pay = 60349.73
WHERE employee_id = 'EMP-2024-002' AND month = 'January' AND year = 2026;

-- Raviteja Chinnipireddy (EMP-2024-003) -- January 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2156.55, total_deductions = 14069.43,
    net_pay = 52783.77, net_gross_after_lop = 66853.20
WHERE employee_id = 'EMP-2024-003' AND month = 'January' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2156.55,
    total_deductions = 14069.43, net_pay = 52783.77
WHERE employee_id = 'EMP-2024-003' AND month = 'January' AND year = 2026;

-- Thanusree Challagundla (EMP-2024-004) -- January 2026: 0 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 31, lop_days = 0,
    lop_amount = 0.00, total_deductions = 2000.00,
    net_pay = 55045.60, net_gross_after_lop = 57045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'January' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 31, lop_days = 0,
    working_days = 31, lop_deduction = 0.00,
    total_deductions = 2000.00, net_pay = 55045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'January' AND year = 2026;

-- Neelakant Chandrasekhar Ullagaddi (EMP-2024-005) -- January 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2472.93, total_deductions = 7028.29,
    net_pay = 69632.51, net_gross_after_lop = 76660.80
WHERE employee_id = 'EMP-2024-005' AND month = 'January' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2472.93,
    total_deductions = 7028.29, net_pay = 69632.51
WHERE employee_id = 'EMP-2024-005' AND month = 'January' AND year = 2026;

-- Thanusha Pamuru (EMP-DEMO) -- January 2026: 2 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 29, lop_days = 2,
    lop_amount = 4629.48, total_deductions = 11413.28,
    net_pay = 60343.72, net_gross_after_lop = 71757.00
WHERE employee_id = 'EMP-DEMO' AND month = 'January' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 29, lop_days = 2,
    working_days = 31, lop_deduction = 4629.48,
    total_deductions = 11413.28, net_pay = 60343.72
WHERE employee_id = 'EMP-DEMO' AND month = 'January' AND year = 2026;

-- Siva Kumar Chundru (EMP-2024-001) -- February 2026: 1 LOP day(s) of 28
UPDATE payroll_records SET
    cycle_days = 28, present_days = 27, lop_days = 1,
    lop_amount = 3263.29, total_deductions = 8309.03,
    net_pay = 83063.17, net_gross_after_lop = 91372.20
WHERE employee_id = 'EMP-2024-001' AND month = 'February' AND year = 2026;

UPDATE payslips SET
    calendar_days = 28, present_days = 27, lop_days = 1,
    working_days = 28, lop_deduction = 3263.29,
    total_deductions = 8309.03, net_pay = 83063.17
WHERE employee_id = 'EMP-2024-001' AND month = 'February' AND year = 2026;

-- Rahul Ravula (EMP-2024-002) -- February 2026: 1 LOP day(s) of 28
UPDATE payroll_records SET
    cycle_days = 28, present_days = 27, lop_days = 1,
    lop_amount = 2913.02, total_deductions = 18865.66,
    net_pay = 62698.94, net_gross_after_lop = 81564.60
WHERE employee_id = 'EMP-2024-002' AND month = 'February' AND year = 2026;

UPDATE payslips SET
    calendar_days = 28, present_days = 27, lop_days = 1,
    working_days = 28, lop_deduction = 2913.02,
    total_deductions = 18865.66, net_pay = 62698.94
WHERE employee_id = 'EMP-2024-002' AND month = 'February' AND year = 2026;

-- Raviteja Chinnipireddy (EMP-2024-003) -- February 2026: 2 LOP day(s) of 28
UPDATE payroll_records SET
    cycle_days = 28, present_days = 26, lop_days = 2,
    lop_amount = 4775.23, total_deductions = 16688.11,
    net_pay = 50165.09, net_gross_after_lop = 66853.20
WHERE employee_id = 'EMP-2024-003' AND month = 'February' AND year = 2026;

UPDATE payslips SET
    calendar_days = 28, present_days = 26, lop_days = 2,
    working_days = 28, lop_deduction = 4775.23,
    total_deductions = 16688.11, net_pay = 50165.09
WHERE employee_id = 'EMP-2024-003' AND month = 'February' AND year = 2026;

-- Thanusree Challagundla (EMP-2024-004) -- February 2026: 0 LOP day(s) of 28
UPDATE payroll_records SET
    cycle_days = 28, present_days = 28, lop_days = 0,
    lop_amount = 0.00, total_deductions = 2000.00,
    net_pay = 55045.60, net_gross_after_lop = 57045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'February' AND year = 2026;

UPDATE payslips SET
    calendar_days = 28, present_days = 28, lop_days = 0,
    working_days = 28, lop_deduction = 0.00,
    total_deductions = 2000.00, net_pay = 55045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'February' AND year = 2026;

-- Neelakant Chandrasekhar Ullagaddi (EMP-2024-005) -- February 2026: 1 LOP day(s) of 28
UPDATE payroll_records SET
    cycle_days = 28, present_days = 27, lop_days = 1,
    lop_amount = 2737.89, total_deductions = 7293.25,
    net_pay = 69367.55, net_gross_after_lop = 76660.80
WHERE employee_id = 'EMP-2024-005' AND month = 'February' AND year = 2026;

UPDATE payslips SET
    calendar_days = 28, present_days = 27, lop_days = 1,
    working_days = 28, lop_deduction = 2737.89,
    total_deductions = 7293.25, net_pay = 69367.55
WHERE employee_id = 'EMP-2024-005' AND month = 'February' AND year = 2026;

-- Thanusha Pamuru (EMP-DEMO) -- February 2026: 1 LOP day(s) of 28
UPDATE payroll_records SET
    cycle_days = 28, present_days = 27, lop_days = 1,
    lop_amount = 2562.75, total_deductions = 9346.55,
    net_pay = 62410.45, net_gross_after_lop = 71757.00
WHERE employee_id = 'EMP-DEMO' AND month = 'February' AND year = 2026;

UPDATE payslips SET
    calendar_days = 28, present_days = 27, lop_days = 1,
    working_days = 28, lop_deduction = 2562.75,
    total_deductions = 9346.55, net_pay = 62410.45
WHERE employee_id = 'EMP-DEMO' AND month = 'February' AND year = 2026;

-- Siva Kumar Chundru (EMP-2024-001) -- March 2026: 0 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 31, lop_days = 0,
    lop_amount = 0.00, total_deductions = 5045.74,
    net_pay = 86326.46, net_gross_after_lop = 91372.20
WHERE employee_id = 'EMP-2024-001' AND month = 'March' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 31, lop_days = 0,
    working_days = 31, lop_deduction = 0.00,
    total_deductions = 5045.74, net_pay = 86326.46
WHERE employee_id = 'EMP-2024-001' AND month = 'March' AND year = 2026;

-- Rahul Ravula (EMP-2024-002) -- March 2026: 3 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 28, lop_days = 3,
    lop_amount = 7893.35, total_deductions = 23845.99,
    net_pay = 57718.61, net_gross_after_lop = 81564.60
WHERE employee_id = 'EMP-2024-002' AND month = 'March' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 28, lop_days = 3,
    working_days = 31, lop_deduction = 7893.35,
    total_deductions = 23845.99, net_pay = 57718.61
WHERE employee_id = 'EMP-2024-002' AND month = 'March' AND year = 2026;

-- Raviteja Chinnipireddy (EMP-2024-003) -- March 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2156.55, total_deductions = 14069.43,
    net_pay = 52783.77, net_gross_after_lop = 66853.20
WHERE employee_id = 'EMP-2024-003' AND month = 'March' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2156.55,
    total_deductions = 14069.43, net_pay = 52783.77
WHERE employee_id = 'EMP-2024-003' AND month = 'March' AND year = 2026;

-- Thanusree Challagundla (EMP-2024-004) -- March 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 1840.18, total_deductions = 3840.18,
    net_pay = 53205.42, net_gross_after_lop = 57045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'March' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 1840.18,
    total_deductions = 3840.18, net_pay = 53205.42
WHERE employee_id = 'EMP-2024-004' AND month = 'March' AND year = 2026;

-- Neelakant Chandrasekhar Ullagaddi (EMP-2024-005) -- March 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2472.93, total_deductions = 7028.29,
    net_pay = 69632.51, net_gross_after_lop = 76660.80
WHERE employee_id = 'EMP-2024-005' AND month = 'March' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2472.93,
    total_deductions = 7028.29, net_pay = 69632.51
WHERE employee_id = 'EMP-2024-005' AND month = 'March' AND year = 2026;

-- Thanusha Pamuru (EMP-DEMO) -- March 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2314.74, total_deductions = 9098.54,
    net_pay = 62658.46, net_gross_after_lop = 71757.00
WHERE employee_id = 'EMP-DEMO' AND month = 'March' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2314.74,
    total_deductions = 9098.54, net_pay = 62658.46
WHERE employee_id = 'EMP-DEMO' AND month = 'March' AND year = 2026;

-- Siva Kumar Chundru (EMP-2024-001) -- April 2026: 1 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 29, lop_days = 1,
    lop_amount = 3045.74, total_deductions = 8091.48,
    net_pay = 83280.72, net_gross_after_lop = 91372.20
WHERE employee_id = 'EMP-2024-001' AND month = 'April' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 29, lop_days = 1,
    working_days = 30, lop_deduction = 3045.74,
    total_deductions = 8091.48, net_pay = 83280.72
WHERE employee_id = 'EMP-2024-001' AND month = 'April' AND year = 2026;

-- Rahul Ravula (EMP-2024-002) -- April 2026: 2 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 28, lop_days = 2,
    lop_amount = 5437.64, total_deductions = 21390.28,
    net_pay = 60174.32, net_gross_after_lop = 81564.60
WHERE employee_id = 'EMP-2024-002' AND month = 'April' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 28, lop_days = 2,
    working_days = 30, lop_deduction = 5437.64,
    total_deductions = 21390.28, net_pay = 60174.32
WHERE employee_id = 'EMP-2024-002' AND month = 'April' AND year = 2026;

-- Raviteja Chinnipireddy (EMP-2024-003) -- April 2026: 1 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 29, lop_days = 1,
    lop_amount = 2228.44, total_deductions = 14141.32,
    net_pay = 52711.88, net_gross_after_lop = 66853.20
WHERE employee_id = 'EMP-2024-003' AND month = 'April' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 29, lop_days = 1,
    working_days = 30, lop_deduction = 2228.44,
    total_deductions = 14141.32, net_pay = 52711.88
WHERE employee_id = 'EMP-2024-003' AND month = 'April' AND year = 2026;

-- Thanusree Challagundla (EMP-2024-004) -- April 2026: 0 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 30, lop_days = 0,
    lop_amount = 0.00, total_deductions = 2000.00,
    net_pay = 55045.60, net_gross_after_lop = 57045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'April' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 30, lop_days = 0,
    working_days = 30, lop_deduction = 0.00,
    total_deductions = 2000.00, net_pay = 55045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'April' AND year = 2026;

-- Neelakant Chandrasekhar Ullagaddi (EMP-2024-005) -- April 2026: 2 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 28, lop_days = 2,
    lop_amount = 5110.72, total_deductions = 9666.08,
    net_pay = 66994.72, net_gross_after_lop = 76660.80
WHERE employee_id = 'EMP-2024-005' AND month = 'April' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 28, lop_days = 2,
    working_days = 30, lop_deduction = 5110.72,
    total_deductions = 9666.08, net_pay = 66994.72
WHERE employee_id = 'EMP-2024-005' AND month = 'April' AND year = 2026;

-- Thanusha Pamuru (EMP-DEMO) -- April 2026: 0 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 30, lop_days = 0,
    lop_amount = 0.00, total_deductions = 6783.80,
    net_pay = 64973.20, net_gross_after_lop = 71757.00
WHERE employee_id = 'EMP-DEMO' AND month = 'April' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 30, lop_days = 0,
    working_days = 30, lop_deduction = 0.00,
    total_deductions = 6783.80, net_pay = 64973.20
WHERE employee_id = 'EMP-DEMO' AND month = 'April' AND year = 2026;

-- Siva Kumar Chundru (EMP-2024-001) -- May 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2947.49, total_deductions = 7993.23,
    net_pay = 83378.97, net_gross_after_lop = 91372.20
WHERE employee_id = 'EMP-2024-001' AND month = 'May' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2947.49,
    total_deductions = 7993.23, net_pay = 83378.97
WHERE employee_id = 'EMP-2024-001' AND month = 'May' AND year = 2026;

-- Rahul Ravula (EMP-2024-002) -- May 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2631.12, total_deductions = 18583.76,
    net_pay = 62980.84, net_gross_after_lop = 81564.60
WHERE employee_id = 'EMP-2024-002' AND month = 'May' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2631.12,
    total_deductions = 18583.76, net_pay = 62980.84
WHERE employee_id = 'EMP-2024-002' AND month = 'May' AND year = 2026;

-- Raviteja Chinnipireddy (EMP-2024-003) -- May 2026: 2 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 29, lop_days = 2,
    lop_amount = 4313.11, total_deductions = 16225.99,
    net_pay = 50627.21, net_gross_after_lop = 66853.20
WHERE employee_id = 'EMP-2024-003' AND month = 'May' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 29, lop_days = 2,
    working_days = 31, lop_deduction = 4313.11,
    total_deductions = 16225.99, net_pay = 50627.21
WHERE employee_id = 'EMP-2024-003' AND month = 'May' AND year = 2026;

-- Thanusree Challagundla (EMP-2024-004) -- May 2026: 0 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 31, lop_days = 0,
    lop_amount = 0.00, total_deductions = 2000.00,
    net_pay = 55045.60, net_gross_after_lop = 57045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'May' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 31, lop_days = 0,
    working_days = 31, lop_deduction = 0.00,
    total_deductions = 2000.00, net_pay = 55045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'May' AND year = 2026;

-- Neelakant Chandrasekhar Ullagaddi (EMP-2024-005) -- May 2026: 0 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 31, lop_days = 0,
    lop_amount = 0.00, total_deductions = 4555.36,
    net_pay = 72105.44, net_gross_after_lop = 76660.80
WHERE employee_id = 'EMP-2024-005' AND month = 'May' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 31, lop_days = 0,
    working_days = 31, lop_deduction = 0.00,
    total_deductions = 4555.36, net_pay = 72105.44
WHERE employee_id = 'EMP-2024-005' AND month = 'May' AND year = 2026;

-- Thanusha Pamuru (EMP-DEMO) -- May 2026: 2 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 29, lop_days = 2,
    lop_amount = 4629.48, total_deductions = 11413.28,
    net_pay = 60343.72, net_gross_after_lop = 71757.00
WHERE employee_id = 'EMP-DEMO' AND month = 'May' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 29, lop_days = 2,
    working_days = 31, lop_deduction = 4629.48,
    total_deductions = 11413.28, net_pay = 60343.72
WHERE employee_id = 'EMP-DEMO' AND month = 'May' AND year = 2026;

-- Siva Kumar Chundru (EMP-2024-001) -- June 2026: 0 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 30, lop_days = 0,
    lop_amount = 0.00, total_deductions = 5045.74,
    net_pay = 86326.46, net_gross_after_lop = 91372.20
WHERE employee_id = 'EMP-2024-001' AND month = 'June' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 30, lop_days = 0,
    working_days = 30, lop_deduction = 0.00,
    total_deductions = 5045.74, net_pay = 86326.46
WHERE employee_id = 'EMP-2024-001' AND month = 'June' AND year = 2026;

-- Rahul Ravula (EMP-2024-002) -- June 2026: 2 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 28, lop_days = 2,
    lop_amount = 5437.64, total_deductions = 21390.28,
    net_pay = 60174.32, net_gross_after_lop = 81564.60
WHERE employee_id = 'EMP-2024-002' AND month = 'June' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 28, lop_days = 2,
    working_days = 30, lop_deduction = 5437.64,
    total_deductions = 21390.28, net_pay = 60174.32
WHERE employee_id = 'EMP-2024-002' AND month = 'June' AND year = 2026;

-- Raviteja Chinnipireddy (EMP-2024-003) -- June 2026: 1 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 29, lop_days = 1,
    lop_amount = 2228.44, total_deductions = 14141.32,
    net_pay = 52711.88, net_gross_after_lop = 66853.20
WHERE employee_id = 'EMP-2024-003' AND month = 'June' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 29, lop_days = 1,
    working_days = 30, lop_deduction = 2228.44,
    total_deductions = 14141.32, net_pay = 52711.88
WHERE employee_id = 'EMP-2024-003' AND month = 'June' AND year = 2026;

-- Thanusree Challagundla (EMP-2024-004) -- June 2026: 1 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 29, lop_days = 1,
    lop_amount = 1901.52, total_deductions = 3901.52,
    net_pay = 53144.08, net_gross_after_lop = 57045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'June' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 29, lop_days = 1,
    working_days = 30, lop_deduction = 1901.52,
    total_deductions = 3901.52, net_pay = 53144.08
WHERE employee_id = 'EMP-2024-004' AND month = 'June' AND year = 2026;

-- Neelakant Chandrasekhar Ullagaddi (EMP-2024-005) -- June 2026: 1 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 29, lop_days = 1,
    lop_amount = 2555.36, total_deductions = 7110.72,
    net_pay = 69550.08, net_gross_after_lop = 76660.80
WHERE employee_id = 'EMP-2024-005' AND month = 'June' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 29, lop_days = 1,
    working_days = 30, lop_deduction = 2555.36,
    total_deductions = 7110.72, net_pay = 69550.08
WHERE employee_id = 'EMP-2024-005' AND month = 'June' AND year = 2026;

-- Thanusha Pamuru (EMP-DEMO) -- June 2026: 1 LOP day(s) of 30
UPDATE payroll_records SET
    cycle_days = 30, present_days = 29, lop_days = 1,
    lop_amount = 2391.90, total_deductions = 9175.70,
    net_pay = 62581.30, net_gross_after_lop = 71757.00
WHERE employee_id = 'EMP-DEMO' AND month = 'June' AND year = 2026;

UPDATE payslips SET
    calendar_days = 30, present_days = 29, lop_days = 1,
    working_days = 30, lop_deduction = 2391.90,
    total_deductions = 9175.70, net_pay = 62581.30
WHERE employee_id = 'EMP-DEMO' AND month = 'June' AND year = 2026;

-- Siva Kumar Chundru (EMP-2024-001) -- July 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2947.49, total_deductions = 7993.23,
    net_pay = 83378.97, net_gross_after_lop = 91372.20
WHERE employee_id = 'EMP-2024-001' AND month = 'July' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2947.49,
    total_deductions = 7993.23, net_pay = 83378.97
WHERE employee_id = 'EMP-2024-001' AND month = 'July' AND year = 2026;

-- Rahul Ravula (EMP-2024-002) -- July 2026: 2 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 29, lop_days = 2,
    lop_amount = 5262.23, total_deductions = 21214.87,
    net_pay = 60349.73, net_gross_after_lop = 81564.60
WHERE employee_id = 'EMP-2024-002' AND month = 'July' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 29, lop_days = 2,
    working_days = 31, lop_deduction = 5262.23,
    total_deductions = 21214.87, net_pay = 60349.73
WHERE employee_id = 'EMP-2024-002' AND month = 'July' AND year = 2026;

-- Raviteja Chinnipireddy (EMP-2024-003) -- July 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2156.55, total_deductions = 14069.43,
    net_pay = 52783.77, net_gross_after_lop = 66853.20
WHERE employee_id = 'EMP-2024-003' AND month = 'July' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2156.55,
    total_deductions = 14069.43, net_pay = 52783.77
WHERE employee_id = 'EMP-2024-003' AND month = 'July' AND year = 2026;

-- Thanusree Challagundla (EMP-2024-004) -- July 2026: 0 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 31, lop_days = 0,
    lop_amount = 0.00, total_deductions = 2000.00,
    net_pay = 55045.60, net_gross_after_lop = 57045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'July' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 31, lop_days = 0,
    working_days = 31, lop_deduction = 0.00,
    total_deductions = 2000.00, net_pay = 55045.60
WHERE employee_id = 'EMP-2024-004' AND month = 'July' AND year = 2026;

-- Neelakant Chandrasekhar Ullagaddi (EMP-2024-005) -- July 2026: 1 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 30, lop_days = 1,
    lop_amount = 2472.93, total_deductions = 7028.29,
    net_pay = 69632.51, net_gross_after_lop = 76660.80
WHERE employee_id = 'EMP-2024-005' AND month = 'July' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 30, lop_days = 1,
    working_days = 31, lop_deduction = 2472.93,
    total_deductions = 7028.29, net_pay = 69632.51
WHERE employee_id = 'EMP-2024-005' AND month = 'July' AND year = 2026;

-- Thanusha Pamuru (EMP-DEMO) -- July 2026: 2 LOP day(s) of 31
UPDATE payroll_records SET
    cycle_days = 31, present_days = 29, lop_days = 2,
    lop_amount = 4629.48, total_deductions = 11413.28,
    net_pay = 60343.72, net_gross_after_lop = 71757.00
WHERE employee_id = 'EMP-DEMO' AND month = 'July' AND year = 2026;

UPDATE payslips SET
    calendar_days = 31, present_days = 29, lop_days = 2,
    working_days = 31, lop_deduction = 4629.48,
    total_deductions = 11413.28, net_pay = 60343.72
WHERE employee_id = 'EMP-DEMO' AND month = 'July' AND year = 2026;

-- ── Re-derive each PAID run's totals from its own 6 payslips, and
--    spread processed_at across realistic distinct dates/times ──
UPDATE payroll_runs SET
    total_gross = 445253.40, total_net = 384481.79, total_deductions = 60771.61,
    total_gross_pay = 445253.40, total_net_pay = 384481.79,
    processed_at = '2026-01-29 16:42:10'
WHERE month = 'January' AND year = 2026 AND status = 'PAID';

UPDATE payroll_runs SET
    total_gross = 445253.40, total_net = 382750.80, total_deductions = 62502.60,
    total_gross_pay = 445253.40, total_net_pay = 382750.80,
    processed_at = '2026-02-26 11:15:33'
WHERE month = 'February' AND year = 2026 AND status = 'PAID';

UPDATE payroll_runs SET
    total_gross = 445253.40, total_net = 382325.23, total_deductions = 62928.17,
    total_gross_pay = 445253.40, total_net_pay = 382325.23,
    processed_at = '2026-03-26 09:53:47'
WHERE month = 'March' AND year = 2026 AND status = 'PAID';

UPDATE payroll_runs SET
    total_gross = 445253.40, total_net = 383180.44, total_deductions = 62072.96,
    total_gross_pay = 445253.40, total_net_pay = 383180.44,
    processed_at = '2026-04-25 15:38:04'
WHERE month = 'April' AND year = 2026 AND status = 'PAID';

UPDATE payroll_runs SET
    total_gross = 445253.40, total_net = 384481.78, total_deductions = 60771.62,
    total_gross_pay = 445253.40, total_net_pay = 384481.78,
    processed_at = '2026-05-26 13:07:52'
WHERE month = 'May' AND year = 2026 AND status = 'PAID';

UPDATE payroll_runs SET
    total_gross = 445253.40, total_net = 384488.12, total_deductions = 60765.28,
    total_gross_pay = 445253.40, total_net_pay = 384488.12,
    processed_at = '2026-06-27 10:24:18'
WHERE month = 'June' AND year = 2026 AND status = 'PAID';

UPDATE payroll_runs SET
    total_gross = 445253.40, total_net = 381534.30, total_deductions = 63719.10,
    total_gross_pay = 445253.40, total_net_pay = 381534.30,
    processed_at = '2026-07-29 14:56:29'
WHERE month = 'July' AND year = 2026 AND status = 'PAID';
