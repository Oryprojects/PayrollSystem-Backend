package com.ofps.config;

import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the startup migrator does with reporting managers, on real tables (the lightweight H2 context, as in
 * {@code AuditLogRoundTripTest}) and the real bean.
 *
 * <p>Found on a real stack, 2026-10-19: {@code UPDATE employees SET reporting_manager = ?} with no condition, run at every start,
 * moved every employee back under the default manager at each restart ("Updated reporting manager for 12 employees"), so the
 * manager an employee really reports to lost them. The whole runner is exercised here, not just the SQL, because the bug was a
 * statement in {@code run()}.
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Startup never moves an employee off the manager they report to")
class DatabaseMigratorReportingManagerTest {

    private static final String[] IDS = {"EMP-RM-KEEP", "EMP-RM-CASE", "EMP-RM-NULL", "EMP-RM-EMPTY", "EMP-RM-SPACE", "EMP-RM-DASH"};

    @Test
    @DisplayName("a \"-\" (what the export prints for an empty cell, stored by a re-import) counts as no manager")
    void aDashIsNoManager() throws Exception {
        employee("EMP-RM-DASH", " - ");

        migrator.run();

        assertThat(managerOf("EMP-RM-DASH")).isEqualTo(DataSeeder.DEFAULT_REPORTING_MANAGER);
    }

    /** Keep context startup deterministic: no seeded data (mirrors RbacMatrixTest). */
    @MockBean
    private DataSeeder dataSeeder;

    @Autowired private DatabaseMigrator migrator;
    @Autowired private EmployeeRepository employees;
    @Autowired private JdbcTemplate jdbc;

    private void employee(String employeeId, String manager) {
        Employee e = new Employee();
        e.setEmployeeId(employeeId);
        e.setEmail(employeeId.toLowerCase() + "@example.com");
        e.setName(employeeId);
        e.setStatus("Active");
        e.setReportingManager(manager);
        employees.save(e);
    }

    private String managerOf(String employeeId) {
        List<String> rows = jdbc.query("select reporting_manager from employees where employee_id = ?",
                (rs, i) -> rs.getString(1), employeeId);
        assertThat(rows).as(employeeId).hasSize(1);
        return rows.get(0);
    }

    private void fiveEmployees() {
        employee("EMP-RM-KEEP", "manager2@oryfolks.com");
        employee("EMP-RM-CASE", "Lead.Person@Example.COM");
        employee("EMP-RM-NULL", null);
        employee("EMP-RM-EMPTY", "");
        employee("EMP-RM-SPACE", "   ");
    }

    @AfterEach
    void clean() {
        for (String id : IDS) jdbc.update("delete from employees where employee_id = ?", id);
    }

    @Test
    @DisplayName("the whole startup runner leaves an employee's manager alone, whoever it is, in whatever case")
    void theRunnerKeepsAssignedManagers() throws Exception {
        fiveEmployees();

        migrator.run();

        assertThat(managerOf("EMP-RM-KEEP")).isEqualTo("manager2@oryfolks.com");
        assertThat(managerOf("EMP-RM-CASE")).as("kept exactly as stored").isEqualTo("Lead.Person@Example.COM");
    }

    @Test
    @DisplayName("an employee with no manager (missing, empty or blank) is given the default, and only such an employee")
    void theRunnerFillsOnlyTheBlanks() throws Exception {
        fiveEmployees();

        migrator.run();

        assertThat(managerOf("EMP-RM-NULL")).isEqualTo(DataSeeder.DEFAULT_REPORTING_MANAGER);
        assertThat(managerOf("EMP-RM-EMPTY")).isEqualTo(DataSeeder.DEFAULT_REPORTING_MANAGER);
        assertThat(managerOf("EMP-RM-SPACE")).isEqualTo(DataSeeder.DEFAULT_REPORTING_MANAGER);
    }

    @Test
    @DisplayName("starting again changes nothing: the second run gives the default to nobody")
    void startingAgainChangesNothing() throws Exception {
        fiveEmployees();
        migrator.run();

        assertThat(migrator.assignDefaultReportingManager()).isZero();

        assertThat(managerOf("EMP-RM-KEEP")).isEqualTo("manager2@oryfolks.com");
        assertThat(managerOf("EMP-RM-NULL")).isEqualTo(DataSeeder.DEFAULT_REPORTING_MANAGER);
    }

    @Test
    @DisplayName("the step reports how many employees it gave the default to")
    void itCountsWhatItChanged() {
        fiveEmployees();

        assertThat(migrator.assignDefaultReportingManager()).isGreaterThanOrEqualTo(3);
        assertThat(migrator.assignDefaultReportingManager()).isZero();
    }
}
