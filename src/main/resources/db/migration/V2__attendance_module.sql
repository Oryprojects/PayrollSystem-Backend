-- ══════════════════════════════════════════════════════════════════
-- V2__attendance_module.sql
-- Attendance Cycles, Records, Periods
-- ══════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS attendance_cycles (
    id BIGSERIAL PRIMARY KEY,
    cycle_month INTEGER NOT NULL,
    cycle_year INTEGER NOT NULL,
    cycle_start DATE NOT NULL,
    cycle_end DATE NOT NULL,
    calendar_days INTEGER,
    working_days INTEGER,
    status VARCHAR(30) DEFAULT 'OPEN',
    locked_at TIMESTAMP,
    locked_by VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(cycle_month, cycle_year)
);

CREATE TABLE IF NOT EXISTS attendance_records (
    id BIGSERIAL PRIMARY KEY,
    employee_id VARCHAR(20) NOT NULL,
    cycle_id BIGINT REFERENCES attendance_cycles(id),
    -- Cycle-aggregate fields
    present_days DECIMAL(5,2) DEFAULT 0,
    absent_days DECIMAL(5,2) DEFAULT 0,
    lop_days DECIMAL(5,2) DEFAULT 0,
    ot_hours DECIMAL(6,2) DEFAULT 0,
    -- Legacy daily-record fields (for sync/import compatibility)
    attendance_date DATE,
    check_in VARCHAR(10),
    check_out VARCHAR(10),
    hours_worked DECIMAL(5,2),
    source VARCHAR(50),
    employee_name VARCHAR(255),
    status VARCHAR(30) DEFAULT 'PENDING',
    notes TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS loan_advances (
    id BIGSERIAL PRIMARY KEY,
    employee_id VARCHAR(20) NOT NULL,
    loan_type VARCHAR(50),
    principal_amount DECIMAL(15,2),
    outstanding_balance DECIMAL(15,2),
    emi_amount DECIMAL(15,2),
    start_date DATE,
    end_date DATE,
    status VARCHAR(30) DEFAULT 'ACTIVE',
    approved_by VARCHAR(255),
    notes TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS notifications (
    id BIGSERIAL PRIMARY KEY,
    recipient_email VARCHAR(255),
    message TEXT,
    type VARCHAR(50),
    read_status BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_attendance_employee ON attendance_records(employee_id);
CREATE INDEX IF NOT EXISTS idx_attendance_cycle ON attendance_records(cycle_id);
CREATE INDEX IF NOT EXISTS idx_attendance_date ON attendance_records(attendance_date);
CREATE INDEX IF NOT EXISTS idx_attendance_cycles_month_year ON attendance_cycles(cycle_month, cycle_year);
