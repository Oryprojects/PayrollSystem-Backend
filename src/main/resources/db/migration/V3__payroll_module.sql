-- ══════════════════════════════════════════════════════════════════
-- V3__payroll_module.sql
-- Payroll Runs, Payslips, Salary Components
-- ══════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS payslips (
    id BIGSERIAL PRIMARY KEY,
    employee_id VARCHAR(20) NOT NULL,
    employee_name VARCHAR(255),
    month VARCHAR(20) NOT NULL,
    year INTEGER NOT NULL,
    -- Earnings
    gross_salary DECIMAL(15,2) DEFAULT 0,
    basic_salary DECIMAL(15,2) DEFAULT 0,
    hra DECIMAL(15,2) DEFAULT 0,
    conveyance DECIMAL(15,2) DEFAULT 0,
    medical DECIMAL(15,2) DEFAULT 0,
    special_allowance DECIMAL(15,2) DEFAULT 0,
    da DECIMAL(15,2) DEFAULT 0,
    performance_allowance DECIMAL(15,2) DEFAULT 0,
    arrears DECIMAL(15,2) DEFAULT 0,
    bonus DECIMAL(15,2) DEFAULT 0,
    total_earnings DECIMAL(15,2) DEFAULT 0,
    -- Deductions
    pf_employee DECIMAL(15,2) DEFAULT 0,
    pf_employer DECIMAL(15,2) DEFAULT 0,
    esi_employee DECIMAL(15,2) DEFAULT 0,
    esi_employer DECIMAL(15,2) DEFAULT 0,
    professional_tax DECIMAL(15,2) DEFAULT 0,
    tds DECIMAL(15,2) DEFAULT 0,
    health_insurance DECIMAL(15,2) DEFAULT 0,
    loan_emi DECIMAL(15,2) DEFAULT 0,
    lop_deduction DECIMAL(15,2) DEFAULT 0,
    total_deductions DECIMAL(15,2) DEFAULT 0,
    -- Net
    net_pay DECIMAL(15,2) DEFAULT 0,
    -- Attendance
    calendar_days INTEGER,
    working_days INTEGER,
    present_days DECIMAL(5,2),
    lop_days DECIMAL(5,2),
    -- Meta
    status VARCHAR(30) DEFAULT 'DRAFT',
    cycle_id BIGINT REFERENCES attendance_cycles(id),
    pay_date DATE,
    generated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    approved_by VARCHAR(255),
    approved_at TIMESTAMP,
    UNIQUE(employee_id, month, year)
);

CREATE TABLE IF NOT EXISTS payroll_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    run_name VARCHAR(255),
    month VARCHAR(20) NOT NULL,
    year INTEGER NOT NULL,
    status VARCHAR(30) DEFAULT 'DRAFT',
    total_employees INTEGER DEFAULT 0,
    total_gross DECIMAL(15,2) DEFAULT 0,
    total_net DECIMAL(15,2) DEFAULT 0,
    total_deductions DECIMAL(15,2) DEFAULT 0,
    initiated_by VARCHAR(255),
    approved_by VARCHAR(255),
    locked_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(month, year)
);

CREATE INDEX IF NOT EXISTS idx_payslips_employee ON payslips(employee_id);
CREATE INDEX IF NOT EXISTS idx_payslips_month_year ON payslips(month, year);
CREATE INDEX IF NOT EXISTS idx_payslips_status ON payslips(status);
CREATE INDEX IF NOT EXISTS idx_payroll_runs_month_year ON payroll_runs(month, year);
