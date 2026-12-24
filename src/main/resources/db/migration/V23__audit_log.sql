-- ══════════════════════════════════════════════════════════════════
-- V23__audit_log.sql
-- Creates the GENERAL audit table backing the com.ofps.model.AuditLog entity
-- (@Table(name="audit_log"), singular). The entity shipped without a migration, so
-- a clean Postgres with ddl-auto=validate failed Hibernate schema validation at boot;
-- dev machines only worked because the table had been hand-created historically.
--
-- Columns/types/nullability match the entity EXACTLY (Hibernate default snake_case
-- naming; String -> VARCHAR(255); @Column(columnDefinition="TEXT") details).
--
-- NOTE: the V6 `audit_logs` (plural) table is DEAD — no JPA entity maps it and no Java
-- code references it. Flagged for removal in a later change-set (not dropped here).
-- ══════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS audit_log (
    id         BIGSERIAL PRIMARY KEY,
    timestamp  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    username   VARCHAR(255) NOT NULL,
    user_role  VARCHAR(255),
    action     VARCHAR(255) NOT NULL,
    category   VARCHAR(255) NOT NULL,
    details    TEXT,
    ip_address VARCHAR(255)
);

-- Query patterns: AuditLogService reads "recent" overall and by category, newest-first.
CREATE INDEX IF NOT EXISTS idx_audit_log_timestamp ON audit_log (timestamp DESC);
CREATE INDEX IF NOT EXISTS idx_audit_log_category  ON audit_log (category);
