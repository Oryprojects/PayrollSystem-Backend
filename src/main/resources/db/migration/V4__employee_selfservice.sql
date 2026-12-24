-- ══════════════════════════════════════════════════════════════════
-- V4__employee_selfservice.sql
-- Employee Self-Service: Profile Requests, Download Logs
-- ══════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS profile_update_requests (
    id BIGSERIAL PRIMARY KEY,
    employee_id VARCHAR(20) NOT NULL,
    field_name VARCHAR(100) NOT NULL,
    old_value TEXT,
    new_value TEXT NOT NULL,
    reason TEXT,
    status VARCHAR(30) DEFAULT 'PENDING',
    requested_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    reviewed_by VARCHAR(255),
    reviewed_at TIMESTAMP,
    review_notes TEXT
);

CREATE TABLE IF NOT EXISTS payslip_download_logs (
    id BIGSERIAL PRIMARY KEY,
    employee_id VARCHAR(20) NOT NULL,
    payslip_id BIGINT REFERENCES payslips(id),
    downloaded_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    download_type VARCHAR(20) DEFAULT 'PDF',
    ip_address VARCHAR(45)
);

CREATE INDEX IF NOT EXISTS idx_profile_requests_employee ON profile_update_requests(employee_id);
CREATE INDEX IF NOT EXISTS idx_profile_requests_status ON profile_update_requests(status);
CREATE INDEX IF NOT EXISTS idx_download_logs_employee ON payslip_download_logs(employee_id);
