package com.ofps.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class DatabaseMigrator implements CommandLineRunner {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private com.ofps.repository.EmployeeRepository employeeRepository;

    @Autowired
    private com.ofps.repository.CompanySettingsRepository settingsRepository;

    @Override
    public void run(String... args) throws Exception {
        System.out.println("Running Database Migrations...");
        try {
            // Clean up legacy tables
            jdbcTemplate.execute("DROP TABLE IF EXISTS leave_requests CASCADE");
            jdbcTemplate.execute("DROP TABLE IF EXISTS leave_balances CASCADE");
            System.out.println("Migration Success: legacy leave tables dropped.");

            // Create attendance_records table (real attendance from HRMS or Excel import)
            jdbcTemplate.execute("""
                        CREATE TABLE IF NOT EXISTS attendance_records (
                            id BIGSERIAL PRIMARY KEY,
                            employee_id VARCHAR(30) NOT NULL,
                            employee_name VARCHAR(150),
                            attendance_date DATE NOT NULL,
                            status VARCHAR(20) NOT NULL,
                            check_in VARCHAR(20),
                            check_out VARCHAR(20),
                            hours_worked VARCHAR(20),
                            source VARCHAR(50) DEFAULT 'API',
                            synced_at TIMESTAMP DEFAULT NOW(),
                            CONSTRAINT uq_attendance UNIQUE (employee_id, attendance_date)
                        )
                    """);
            System.out.println("Migration Success: attendance_records table ready.");

            // Fix: widen source column from VARCHAR(10) to VARCHAR(50) for values like "MANUAL_UPLOAD"
            jdbcTemplate.execute("""
                        DO $$
                        BEGIN
                            IF EXISTS (
                                SELECT 1 FROM information_schema.columns
                                WHERE table_name = 'attendance_records'
                                  AND column_name = 'source'
                                  AND character_maximum_length < 50
                            ) THEN
                                ALTER TABLE attendance_records ALTER COLUMN source TYPE VARCHAR(50);
                            END IF;
                        END $$
                    """);
            System.out.println("Migration Success: attendance_records.source column width ensured.");

            // Create hrms_config table (singleton row id=1)
            jdbcTemplate.execute("""
                        CREATE TABLE IF NOT EXISTS hrms_config (
                            id BIGINT PRIMARY KEY DEFAULT 1,
                            api_base_url VARCHAR(500),
                            api_key VARCHAR(500),
                            connection_status VARCHAR(20) DEFAULT 'UNCONFIGURED',
                            last_sync_at TIMESTAMP,
                            last_synced_count INT DEFAULT 0,
                            sync_enabled BOOLEAN DEFAULT FALSE,
                            last_error_message VARCHAR(1000),
                            updated_at TIMESTAMP DEFAULT NOW()
                        )
                    """);
            System.out.println("Migration Success: hrms_config table ready.");

            // Legacy comment removed
        } catch (Exception e) {
            System.err.println("Migration Warning: " + e.getMessage());
        }

        // ── Fix: session_timeout column is BOOLEAN type (old mapping), must be INTEGER ──
        try {
            // Detect column type
            String colType = jdbcTemplate.queryForObject(
                "SELECT data_type FROM information_schema.columns " +
                "WHERE table_name='company_settings' AND column_name='session_timeout'",
                String.class);
            if (colType != null && !colType.equalsIgnoreCase("integer") && !colType.equalsIgnoreCase("int4")) {
                System.out.println("Data fix: session_timeout is '" + colType + "', converting to INTEGER...");
                jdbcTemplate.execute(
                    "ALTER TABLE company_settings " +
                    "ALTER COLUMN session_timeout TYPE INTEGER USING 30");
                jdbcTemplate.update(
                    "UPDATE company_settings SET session_timeout = 30 WHERE session_timeout IS NULL");
                System.out.println("Data fix: session_timeout column converted to INTEGER = 30.");
            }
        } catch (Exception e) {
            System.err.println("Data fix warning (session_timeout ALTER): " + e.getMessage());
        }

        // Seed Company Settings
        seedSettings();

        // Fix missing employee IDs
        fixMissingEmployeeIds();

        // Give the default reporting manager to employees who have none. Never touches one that is set.
        try {
            int updatedRows = assignDefaultReportingManager();
            System.out.println("Migration Success: gave the default reporting manager to " + updatedRows + " employee(s) who had none.");
        } catch (Exception e) {
            System.err.println("Migration Failed to assign the default reporting manager: " + e.getMessage());
        }

        // V21: Make cycle_id nullable so wizard-computed payroll_records (no legacy cycleId) can be saved.
        // ddl-auto=update adds new columns but never drops NOT NULL constraints — must be done explicitly.
        try {
            jdbcTemplate.execute("ALTER TABLE payroll_records ALTER COLUMN cycle_id DROP NOT NULL");
            System.out.println("Migration Success: payroll_records.cycle_id is now nullable.");
        } catch (Exception e) {
            System.err.println("Migration Skip (cycle_id already nullable or table missing): " + e.getMessage());
        }

        // V21: Index for fast run-scoped payroll record lookups (idempotent)
        try {
            jdbcTemplate.execute(
                "CREATE INDEX IF NOT EXISTS idx_payroll_records_run_id ON payroll_records(run_id)");
            System.out.println("Migration Success: idx_payroll_records_run_id created.");
        } catch (Exception e) {
            System.err.println("Migration Skip (run_id index): " + e.getMessage());
        }
    }

    /**
     * Employees with no reporting manager get the default one; everyone else keeps theirs. "-" is no manager either: it is
     * what the export prints for an empty cell, and a re-import used to store it.
     *
     * <p>This used to be {@code UPDATE employees SET reporting_manager = ?} with no condition, labelled a one-time migration but run
     * on every start, so each restart or deploy moved every employee back under the default manager and the managers they
     * really report to lost their teams (and with them Payroll Approvals, Compensation and the payslip views, which are all
     * scoped by this column).
     *
     * @return how many employees were given the default
     */
    int assignDefaultReportingManager() {
        return jdbcTemplate.update(
                "UPDATE employees SET reporting_manager = ? WHERE reporting_manager IS NULL OR TRIM(reporting_manager) IN ('', '-')",
                DataSeeder.DEFAULT_REPORTING_MANAGER);
    }

    private void fixMissingEmployeeIds() {
        try {
            System.out.println("Checking for employees with missing IDs...");
            java.util.List<com.ofps.model.Employee> employees = employeeRepository.findAll();
            int fixedCount = 0;

            for (com.ofps.model.Employee emp : employees) {
                // Fix only a missing ID or a bare number; any other ID (OF-IT-CS-001, EMP-DEMO) is kept
                if (emp.getEmployeeId() == null || emp.getEmployeeId().isEmpty()
                        || emp.getEmployeeId().trim().matches("\\d+")) {
                    String generatedId = "EMP" + String.format("%03d", emp.getId());
                    emp.setEmployeeId(generatedId);
                    employeeRepository.save(emp);
                    fixedCount++;
                    System.out.println("Fixed Employee ID for " + emp.getName() + " -> " + generatedId);
                }
            }

            if (fixedCount > 0) {
                System.out.println("Fixed " + fixedCount + " employees with missing IDs.");
            } else {
                System.out.println("No employees found with missing IDs.");
            }
        } catch (Exception e) {
            System.err.println("Failed to fix employee IDs: " + e.getMessage());
        }
    }

    private void seedSettings() {
        try {
            System.out.println("Seeding Company Settings...");
            com.ofps.model.CompanySettings existing = settingsRepository.findFirstByOrderByIdDesc()
                    .orElse(null);
            if (existing != null) {
                // NEVER overwrite an existing row. This used to force companyName /
                // industry / address / email / phone back to hardcoded values on EVERY
                // boot, silently reverting the admin's Settings → General edits whenever
                // any backend instance restarted (QA bug SET-001).
                System.out.println("Company settings already present — seeding skipped.");
                return;
            }

            com.ofps.model.CompanySettings settings = new com.ofps.model.CompanySettings();
            settings.setCompanyName("OryFolks Pvt. Ltd.");
            settings.setIndustry("IT Services and consulting firm");
            settings.setAddress("D.No 25/11/123, Savithri Nagar 3rd Street, Vedayapalem, Nellore, AP - 524004, India");
            settings.setEmail("info@oryfolks.com");
            settings.setPhone("+91 0861-4500024");
            settings.setPayFrequency("Monthly");
            settings.setPayDay("Last day of month");
            settings.setAutoTaxCalculation(true);
            settings.setIncludePerformanceBonus(true);
            settings.setProRataForNewJoiners(true);
            settings.setEmailNotifications(true);
            settings.setPayRunCompletionAlerts(true);
            settings.setApprovalRequests(true);
            settings.setTaxFilingReminders(true);
            settings.setTwoFactorAuth(false);
            settings.setSessionTimeout(30); // 30-minute session timeout default
            settings.setAuditLogging(true);

            settingsRepository.save(settings);
            System.out.println("Migration Success: Seeded company settings.");
        } catch (Exception e) {
            System.err.println("Migration Failed to seed settings: " + e.getMessage());
        }
    }
}
