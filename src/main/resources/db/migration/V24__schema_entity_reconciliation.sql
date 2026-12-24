-- ══════════════════════════════════════════════════════════════════
-- V24__schema_entity_reconciliation.sql
-- Reconciles the Flyway schema with the JPA entity model so that
-- `ddl-auto=validate` boots cleanly on a fresh Postgres.
--
-- BACKGROUND: the app historically ran on Hibernate ddl-auto=update, so many
-- entity columns/tables were auto-created by Hibernate and never written as
-- migrations (the migrations also used different column names for some fields).
-- On a clean Flyway-from-scratch DB those columns/tables were missing and
-- Hibernate validate failed.
--
-- This migration is generated from the authoritative entity schema (Hibernate
-- ddl create) and is fully idempotent: CREATE TABLE IF NOT EXISTS for the
-- Hibernate-only tables, ALTER TABLE ADD COLUMN IF NOT EXISTS for every entity
-- column on existing tables (existing columns are skipped). Pre-existing
-- differently-named columns are left in place as harmless extras (validate
-- ignores columns the entity does not map). Types mirror Hibernate exactly.
-- ══════════════════════════════════════════════════════════════════

-- ===== Missing tables (Hibernate-only; never created by Flyway) =====

CREATE TABLE IF NOT EXISTS attendance_periods (
    id BIGSERIAL PRIMARY KEY
    , alert_sent boolean
    , pay_year integer
    , period_end date
    , period_start date
    , salary_day date
    , sync_attempts integer
    , total_absent_days integer
    , total_employees integer
    , total_lop_amount double precision
    , total_lop_days double precision
    , total_present_days integer
    , working_days_in_period integer
    , approved_at timestamp
    , created_at timestamp
    , last_sync_attempt timestamp
    , submitted_for_approval_at timestamp
    , synced_at timestamp
    , updated_at timestamp
    , pay_month varchar(20)
    , status varchar(20)
    , sync_source varchar(30)
    , approved_by varchar(100)
    , synced_by varchar(100)
    , notes varchar(1000)
    , rejection_reason varchar(255)
    , submitted_by varchar(255)
);

CREATE TABLE IF NOT EXISTS company_holidays (
    id BIGSERIAL PRIMARY KEY
    , date date
    , year integer
    , name varchar(255)
    , type varchar(255)
);

CREATE TABLE IF NOT EXISTS company_payroll_settings (
    id BIGSERIAL PRIMARY KEY
    , attendance_cutoff_day integer
    , auto_sync_enabled boolean
    , hr_review_days integer
    , payroll_processing_day integer
    , sync_retry_attempts integer
    , sync_retry_gap_hours integer
    , alert_email_admin varchar(255)
    , alert_email_hr varchar(255)
    , auto_sync_time varchar(255)
    , lop_formula varchar(255)
    , salary_day_type varchar(255)
);

CREATE TABLE IF NOT EXISTS payslip_dispatch_log (
    id BIGSERIAL PRIMARY KEY
    , retry_count integer
    , cycle_id bigint
    , payroll_record_id bigint
    , sent_at timestamp
    , failure_reason varchar(1000)
    , email_address varchar(255)
    , employee_id varchar(255)
    , status varchar(255)
);

CREATE TABLE IF NOT EXISTS payslip_download_log (
    id BIGSERIAL PRIMARY KEY
    , downloaded_year integer
    , email_copy_sent boolean
    , downloaded_at timestamp
    , download_type varchar(255)
    , downloaded_month varchar(255)
    , employee_id varchar(255)
    , ip_address varchar(255)
    , purpose varchar(255)
);

CREATE TABLE IF NOT EXISTS tasks (
    id BIGSERIAL PRIMARY KEY
    , deadline date
    , assigned_to_id bigint
    , assignee_name varchar(255)
    , description text
    , priority varchar(255)
    , project_manager varchar(255)
    , status varchar(255)
    , team_json text
    , title varchar(255)
);

CREATE TABLE IF NOT EXISTS work_locations (
    id BIGSERIAL PRIMARY KEY
    , is_default boolean
    , created_at timestamp
    , address_line1 varchar(255)
    , address_line2 varchar(255)
    , city varchar(255)
    , name varchar(255)
    , pincode varchar(255)
    , state varchar(255)
);

-- ===== Drifted existing tables: add entity columns idempotently =====

-- attendance_cycles
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS end_date date;
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS salary_day date;
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS start_date date;
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS sync_attempts integer;
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS total_calendar_days integer;
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS total_working_days integer;
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS year integer;
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS auto_synced_at timestamp;
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS month_name varchar(255);
ALTER TABLE attendance_cycles ADD COLUMN IF NOT EXISTS status varchar(255);

-- attendance_records
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS absent_days double precision;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS attendance_date date;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS cl_days double precision;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS el_days double precision;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS late_marks integer;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS lop_days double precision;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS ot_hours double precision;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS present_days double precision;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS sl_days double precision;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS approved_at timestamp;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS cycle_id bigint;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS synced_at timestamp;
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS remarks varchar(500);
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS approved_by varchar(255);
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS check_in varchar(255);
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS check_out varchar(255);
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS employee_id varchar(255);
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS employee_name varchar(255);
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS hours_worked varchar(255);
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS source varchar(255);
ALTER TABLE attendance_records ADD COLUMN IF NOT EXISTS status varchar(255);

-- company_settings
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS allow_corrections_after_lock boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS approval_requests boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS attendance_approval_required boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS attendance_cutoff_day integer;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS audit_logging boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS auto_confirm_after_probation boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS auto_sync_enabled boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS auto_tax_calculation boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS daily_reminders boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS email_notifications boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS include_performance_bonus boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS loan_management_enabled boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS lock_after_payroll boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS notify_attendance_approved boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS notify_attendance_synced boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS notify_payroll_processed boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS notify_payslip_generated boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS notify_sync_failure boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pay_run_completion_alerts boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pf_apply_statutory_ceiling boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pf_during_probation boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pro_rata_for_new_joiners boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS probation_months integer;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pt_during_probation boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS session_timeout integer;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS smtp_port integer;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS sync_retry_attempts integer;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS sync_retry_gap_hours integer;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS tax_filing_reminders boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS two_factor_auth boolean;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS created_at timestamp;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS updated_at timestamp;
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS smtp_password varchar(512);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS address varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS address_line2 varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS admin_alert_email varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS cin varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS city varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS company_name varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS country varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS email varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS from_email varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS from_name varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS gstin varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS hr_alert_email varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS industry varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS late_arrival_after varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS legal_name varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS lop_calculation_method varchar(20);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pan_number varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pay_day varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pay_frequency varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS payroll_alert_email varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS phone varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS pincode varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS smtp_host varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS smtp_username varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS state_name varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS sync_failure_alert_email varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS tan_number varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS tax_regime varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS website varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS work_end_time varchar(255);
ALTER TABLE company_settings ADD COLUMN IF NOT EXISTS work_start_time varchar(255);

-- employees
ALTER TABLE employees ADD COLUMN IF NOT EXISTS annual_ctc double precision;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS dob date;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS is_deleted boolean;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS join_date date;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS last_working_day date;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS probation_end_date date;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS salary double precision;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS variable_pay_pct double precision;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS deleted_at timestamp;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS aadhar_number varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS account_type varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS address varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS bank_account_number varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS bank_name varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS blood_group varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS deleted_by varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS department varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS designation varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS email varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS emergency_contact varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS emergency_contact_name varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS emergency_contact_phone varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS employee_id varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS employment_type varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS esi_number varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS gender varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS ifsc_code varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS marital_status varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS name varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS nationality varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS pan varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS pf_number varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS phone varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS profile_picture text;
ALTER TABLE employees ADD COLUMN IF NOT EXISTS relationship varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS reporting_manager varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS role varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS status varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS tax_regime varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS uan varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS work_location varchar(255);
ALTER TABLE employees ADD COLUMN IF NOT EXISTS work_state varchar(255);

-- loan_advances
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS last_deducted_year integer;
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS loan_amount numeric(38,2);
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS monthly_emi numeric(38,2);
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS remaining_amount numeric(38,2);
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS start_date date;
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS created_at timestamp;
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS rejected_at timestamp;
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS approved_by varchar(255);
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS employee_id varchar(255);
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS employee_name varchar(255);
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS last_deducted_month varchar(255);
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS loan_type varchar(255);
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS reason text;
ALTER TABLE loan_advances ADD COLUMN IF NOT EXISTS status varchar(255);

-- notifications
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS is_read boolean;
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS created_at timestamp;
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS message varchar(255);
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS recipient_id varchar(255);
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS related_entity_id varchar(255);
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS title varchar(255);
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS type varchar(255);

-- otp_tokens
ALTER TABLE otp_tokens ADD COLUMN IF NOT EXISTS used boolean;
ALTER TABLE otp_tokens ADD COLUMN IF NOT EXISTS created_at timestamp;
ALTER TABLE otp_tokens ADD COLUMN IF NOT EXISTS expires_at timestamp;
ALTER TABLE otp_tokens ADD COLUMN IF NOT EXISTS email varchar(255);
ALTER TABLE otp_tokens ADD COLUMN IF NOT EXISTS otp varchar(255);

-- payroll_runs
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS cycle_end date;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS cycle_start date;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS pay_date date;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS total_deductions numeric(38,2);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS total_employees integer;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS total_gross_pay numeric(38,2);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS total_net_pay numeric(38,2);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS year integer;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS created_at timestamp;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS finalized_at timestamp;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS locked_at timestamp;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS processed_at timestamp;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS updated_at timestamp;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS created_by uuid;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS period_label varchar(20);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS status varchar(30);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS approved_by varchar(255);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS initiated_by varchar(255);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS month varchar(255);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS processed_by varchar(255);

-- payslips
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS annual_tax numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS annual_taxable_income numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS arrears numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS basic_salary numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS bonus numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS convenience_allowance numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS da numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS employee_working_days integer;
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS esi numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS gross_salary numeric(15,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS hra numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS loan_deduction numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS lop numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS lop_days integer;
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS lop_per_day_rate numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS medical_allowance numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS net_salary numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS other_allowances numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS pay_date date;
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS performance_allowance numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS pf numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS professional_tax numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS special_allowance numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS tds numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS total_calendar_days_in_period integer;
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS total_deductions numeric(38,2);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS total_working_days_in_period integer;
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS working_days integer;
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS year integer;
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS employee_id varchar(255);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS employee_name varchar(255);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS lop_calculation_method varchar(255);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS month varchar(255);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS status varchar(255);
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS tax_regime varchar(255);

-- ===== Type conversions: columns created by earlier migrations with a type that
-- differs from the entity (numeric vs double/integer/varchar). Safe on a fresh DB
-- (empty tables). text<->varchar share JDBC type VARCHAR and are left as-is. =====
ALTER TABLE attendance_records ALTER COLUMN present_days TYPE double precision USING present_days::double precision;
ALTER TABLE attendance_records ALTER COLUMN absent_days  TYPE double precision USING absent_days::double precision;
ALTER TABLE attendance_records ALTER COLUMN lop_days     TYPE double precision USING lop_days::double precision;
ALTER TABLE attendance_records ALTER COLUMN ot_hours     TYPE double precision USING ot_hours::double precision;
ALTER TABLE attendance_records ALTER COLUMN hours_worked TYPE varchar(255)      USING hours_worked::varchar;
ALTER TABLE employees ALTER COLUMN salary          TYPE double precision USING salary::double precision;
ALTER TABLE employees ALTER COLUMN annual_ctc      TYPE double precision USING annual_ctc::double precision;
ALTER TABLE employees ALTER COLUMN variable_pay_pct TYPE double precision USING variable_pay_pct::double precision;
ALTER TABLE payslips ALTER COLUMN lop_days TYPE integer USING lop_days::integer;

-- ===== hrms_config: created by the DatabaseMigrator runner / Hibernate, never by Flyway =====
CREATE TABLE IF NOT EXISTS hrms_config (
    id BIGSERIAL PRIMARY KEY
    , last_synced_count integer
    , sync_enabled boolean
    , last_sync_at timestamp
    , updated_at timestamp
    , connection_status varchar(20)
    , api_base_url varchar(500)
    , api_key varchar(500)
    , last_error_message varchar(1000)
);
