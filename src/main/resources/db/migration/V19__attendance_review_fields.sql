-- Step 3: Add soft-delete and edit tracking to payroll_attendance_records
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS deleted BOOLEAN DEFAULT FALSE;
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS deleted_by VARCHAR(255);
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMP;
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS edited BOOLEAN DEFAULT FALSE;
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS edited_by VARCHAR(255);
ALTER TABLE payroll_attendance_records ADD COLUMN IF NOT EXISTS edited_at TIMESTAMP;

-- attendance_audit_log was historically created by Hibernate auto-DDL, never by Flyway,
-- so on a CLEAN database the ALTERs below failed ("relation does not exist"). Create the
-- base table idempotently first; the ALTER ... ADD COLUMN IF NOT EXISTS lines then become
-- no-ops on a fresh DB and still patch older hand-created tables. Existing DBs are
-- unaffected (V19 already recorded; validate-on-migrate=false → no checksum drift).
CREATE TABLE IF NOT EXISTS attendance_audit_log (
    id           BIGSERIAL PRIMARY KEY,
    record_id    BIGINT NOT NULL,
    action       VARCHAR(255) NOT NULL,
    performed_by VARCHAR(255),
    performed_at TIMESTAMP,
    remarks      VARCHAR(500)
);

-- Add new columns to existing attendance_audit_log (created by Hibernate from the entity).
-- run_id references payroll_runs(id) (now UUID after the V3 PK correction).
ALTER TABLE attendance_audit_log ADD COLUMN IF NOT EXISTS run_id UUID REFERENCES payroll_runs(id);
ALTER TABLE attendance_audit_log ADD COLUMN IF NOT EXISTS field_changed VARCHAR(100);
ALTER TABLE attendance_audit_log ADD COLUMN IF NOT EXISTS original_value TEXT;
ALTER TABLE attendance_audit_log ADD COLUMN IF NOT EXISTS new_value TEXT;
ALTER TABLE attendance_audit_log ADD COLUMN IF NOT EXISTS actor_name VARCHAR(255);
ALTER TABLE attendance_audit_log ADD COLUMN IF NOT EXISTS created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP;

CREATE INDEX IF NOT EXISTS idx_att_audit_run_id    ON attendance_audit_log(run_id);
CREATE INDEX IF NOT EXISTS idx_att_audit_record_id ON attendance_audit_log(record_id);
