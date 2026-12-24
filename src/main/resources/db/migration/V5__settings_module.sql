-- ══════════════════════════════════════════════════════════════════
-- V5__settings_module.sql
-- Company Settings, Public Holidays, Work Locations
-- ══════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS company_settings (
    id BIGSERIAL PRIMARY KEY,
    -- Company Profile
    company_name VARCHAR(255) NOT NULL DEFAULT 'Ory Folks Pvt Ltd',
    legal_name VARCHAR(255),
    industry VARCHAR(100),
    address TEXT,
    address_line2 VARCHAR(255),
    city VARCHAR(100) DEFAULT 'Nellore',
    state_name VARCHAR(100) DEFAULT 'Andhra Pradesh',
    pincode VARCHAR(10) DEFAULT '524004',
    country VARCHAR(50) DEFAULT 'India',
    email VARCHAR(255),
    phone VARCHAR(20),
    website VARCHAR(255),
    logo_url TEXT,
    -- Tax Identifiers
    pan_number VARCHAR(20),
    tan_number VARCHAR(20),
    gstin VARCHAR(20),
    cin VARCHAR(25),
    -- Payroll Config
    pay_frequency VARCHAR(20) DEFAULT 'Monthly',
    pay_day VARCHAR(50),
    attendance_cutoff_day INTEGER DEFAULT 25,
    auto_sync_enabled BOOLEAN DEFAULT TRUE,
    auto_sync_time VARCHAR(10) DEFAULT '18:00',
    sync_retry_attempts INTEGER DEFAULT 3,
    sync_retry_gap_hours INTEGER DEFAULT 2,
    hr_review_days INTEGER DEFAULT 2,
    payroll_processing_day INTEGER DEFAULT 28,
    salary_day_type VARCHAR(50) DEFAULT 'LAST_WORKING_DAY',
    lop_calculation_method VARCHAR(20) DEFAULT 'WORKING_DAYS',
    pro_rata_for_new_joiners BOOLEAN DEFAULT TRUE,
    lock_after_payroll BOOLEAN DEFAULT TRUE,
    allow_corrections_after_lock BOOLEAN DEFAULT FALSE,
    -- Statutory
    pf_during_probation BOOLEAN DEFAULT FALSE,
    pt_during_probation BOOLEAN DEFAULT FALSE,
    auto_tax_calculation BOOLEAN DEFAULT TRUE,
    tax_regime VARCHAR(20) DEFAULT 'NEW',
    -- HRMS API
    hrms_api_url VARCHAR(500),
    hrms_api_key_encrypted TEXT,
    last_sync_status VARCHAR(50),
    last_sync_at TIMESTAMP,
    -- SMTP
    smtp_host VARCHAR(255),
    smtp_port INTEGER DEFAULT 587,
    smtp_username VARCHAR(255),
    smtp_password_encrypted TEXT,
    from_email VARCHAR(255) DEFAULT 'noreply@oryfolks.com',
    hr_alert_email VARCHAR(255) DEFAULT 'hr@oryfolks.com',
    admin_alert_email VARCHAR(255) DEFAULT 'admin@oryfolks.com',
    -- Alerts
    notify_payslip_generated BOOLEAN DEFAULT TRUE,
    notify_payroll_processed BOOLEAN DEFAULT TRUE,
    notify_attendance_synced BOOLEAN DEFAULT TRUE,
    notify_attendance_approved BOOLEAN DEFAULT TRUE,
    notify_sync_failure BOOLEAN DEFAULT TRUE,
    -- Approval
    approval_requests BOOLEAN DEFAULT TRUE,
    attendance_approval_required BOOLEAN DEFAULT TRUE,
    -- Security
    session_timeout INTEGER DEFAULT 30,
    two_factor_auth BOOLEAN DEFAULT FALSE,
    audit_logging BOOLEAN DEFAULT TRUE,
    -- Compliance
    probation_months INTEGER DEFAULT 6,
    auto_confirm_after_probation BOOLEAN DEFAULT TRUE,
    include_performance_bonus BOOLEAN DEFAULT TRUE,
    loan_management_enabled BOOLEAN DEFAULT TRUE,
    -- Notifications
    email_notifications BOOLEAN DEFAULT TRUE,
    daily_reminders BOOLEAN DEFAULT TRUE,
    pay_run_completion_alerts BOOLEAN DEFAULT TRUE,
    tax_filing_reminders BOOLEAN DEFAULT TRUE,
    late_arrival_after VARCHAR(10) DEFAULT '09:30',
    sync_failure_alert_email VARCHAR(255),
    -- Work hours
    work_start_time VARCHAR(10) DEFAULT '09:00',
    work_end_time VARCHAR(10) DEFAULT '18:00',
    -- Timestamps
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS public_holidays (
    id BIGSERIAL PRIMARY KEY,
    holiday_date DATE NOT NULL UNIQUE,
    holiday_name VARCHAR(255) NOT NULL,
    financial_year VARCHAR(10),
    is_optional BOOLEAN DEFAULT FALSE,
    created_by VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Insert default holidays for FY 2025-26
INSERT INTO public_holidays (holiday_date, holiday_name, financial_year, created_by) VALUES
('2025-01-26', 'Republic Day', '2024-25', 'system'),
('2025-08-15', 'Independence Day', '2025-26', 'system'),
('2025-10-02', 'Gandhi Jayanti', '2025-26', 'system'),
('2025-11-01', 'Andhra Pradesh Formation Day', '2025-26', 'system'),
('2025-12-25', 'Christmas Day', '2025-26', 'system'),
('2026-01-01', 'New Year''s Day', '2025-26', 'system'),
('2026-01-26', 'Republic Day', '2025-26', 'system'),
('2026-03-31', 'Financial Year End', '2025-26', 'system')
ON CONFLICT (holiday_date) DO NOTHING;

-- Insert default company settings
INSERT INTO company_settings (
    company_name, legal_name, city, state_name, country,
    email, phone, attendance_cutoff_day, lop_calculation_method,
    hr_alert_email, admin_alert_email
) VALUES (
    'Ory Folks Pvt Ltd', 'Ory Folks Private Limited', 'Nellore', 'Andhra Pradesh', 'India',
    'hr@oryfolks.com', '+91-0000000000', 25, 'WORKING_DAYS',
    'hr@oryfolks.com', 'admin@oryfolks.com'
) ON CONFLICT DO NOTHING;

CREATE INDEX IF NOT EXISTS idx_holidays_date ON public_holidays(holiday_date);
CREATE INDEX IF NOT EXISTS idx_holidays_fy ON public_holidays(financial_year);
