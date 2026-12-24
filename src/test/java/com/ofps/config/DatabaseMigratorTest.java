package com.ofps.config;

import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Startup migrations must not undo what people configured. The reporting-manager step used to be an unconditional
 * "UPDATE employees SET reporting_manager = ?" (labelled one-time) that ran on EVERY start, so each restart or deploy put
 * every employee back under manager@oryfolks.com and no other manager's team ever survived.
 */
class DatabaseMigratorTest {

    @Test
    void theDefaultReportingManagerIsOnlyGivenToEmployeesWhoHaveNone() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DatabaseMigrator migrator = new DatabaseMigrator();
        ReflectionTestUtils.setField(migrator, "jdbcTemplate", jdbc);
        ReflectionTestUtils.setField(migrator, "employeeRepository", mock(EmployeeRepository.class));
        ReflectionTestUtils.setField(migrator, "settingsRepository", mock(CompanySettingsRepository.class));

        migrator.run();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).update(sql.capture(), eq("manager@oryfolks.com"));

        assertThat(sql.getAllValues()).as("an employee with no manager still gets the default one")
                .anyMatch(s -> s.contains("reporting_manager"));
        assertThat(sql.getAllValues()).filteredOn(s -> s.contains("reporting_manager"))
                .as("and an assigned manager is never overwritten")
                .allSatisfy(s -> assertThat(s.toUpperCase()).contains("WHERE").contains("IS NULL"));
    }
}
