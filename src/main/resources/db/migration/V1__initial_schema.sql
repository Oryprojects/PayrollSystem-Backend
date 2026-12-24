-- ══════════════════════════════════════════════════════════════════
-- V1__initial_schema.sql
-- OFPS Core Tables: Users, Employees, Auth
-- ══════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS users (
    id BIGSERIAL PRIMARY KEY,
    username VARCHAR(255) UNIQUE NOT NULL,
    email VARCHAR(255) UNIQUE NOT NULL,
    password VARCHAR(255) NOT NULL,
    role VARCHAR(50) NOT NULL DEFAULT 'ROLE_EMPLOYEE',
    is_verified BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS employees (
    id BIGSERIAL PRIMARY KEY,
    employee_id VARCHAR(20) UNIQUE,
    name VARCHAR(255),
    email VARCHAR(255) UNIQUE,
    role VARCHAR(100),
    department VARCHAR(100),
    designation VARCHAR(100),
    join_date DATE,
    status VARCHAR(50) DEFAULT 'Active',
    salary DECIMAL(15,2),
    reporting_manager VARCHAR(255),
    work_location VARCHAR(255),
    phone VARCHAR(20),
    gender VARCHAR(20),
    dob DATE,
    date_of_birth DATE,
    address TEXT,
    aadhar_number VARCHAR(20),
    aadhaar_number VARCHAR(20),
    pan VARCHAR(20),
    pan_number VARCHAR(20),
    emergency_contact VARCHAR(255),
    pf_number VARCHAR(50),
    uan_number VARCHAR(50),
    blood_group VARCHAR(10),
    bank_account VARCHAR(30),
    account_number VARCHAR(30),
    bank_account_number VARCHAR(30),
    ifsc VARCHAR(20),
    ifsc_code VARCHAR(20),
    bank_name VARCHAR(100),
    employment_type VARCHAR(50),
    profile_picture TEXT,
    is_deleted BOOLEAN NOT NULL DEFAULT FALSE,
    deleted_at TIMESTAMP,
    deleted_by VARCHAR(255)
);

CREATE TABLE IF NOT EXISTS allowed_emails (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(255) UNIQUE NOT NULL,
    added_by VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS otp_tokens (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(255) NOT NULL,
    otp VARCHAR(10) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    is_used BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE INDEX IF NOT EXISTS idx_employees_email ON employees(email);
CREATE INDEX IF NOT EXISTS idx_employees_employee_id ON employees(employee_id);
CREATE INDEX IF NOT EXISTS idx_employees_status ON employees(status);
CREATE INDEX IF NOT EXISTS idx_employees_department ON employees(department);
