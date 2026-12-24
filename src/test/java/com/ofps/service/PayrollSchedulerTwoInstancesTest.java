package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.repository.CompanySettingsRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The monthly attendance sync fires on every running instance; it must run — and mail the payroll alert
 * address — once. Runs the REAL migration (V114__scheduled_job_claims.sql) and the real claim SQL against an
 * in-memory H2 in PostgreSQL mode, with two schedulers on the one database.
 */
class PayrollSchedulerTwoInstancesTest {

    private static JdbcTemplate jdbc;

    private final AttendanceSyncService sync = mock(AttendanceSyncService.class);
    private final EmailService mail = mock(EmailService.class);
    private final CompanySettingsRepository settings = mock(CompanySettingsRepository.class);

    @BeforeAll
    static void createSchemaFromTheRealMigration() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:job_claim_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V114__scheduled_job_claims.sql")).execute(ds);
    }

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM scheduled_job_claims");
        CompanySettings s = new CompanySettings();
        s.setPayrollAlertEmail("projects@oryfolks.com");
        when(settings.findFirstByOrderByIdDesc()).thenReturn(Optional.of(s));
        when(sync.syncFromHrms(any(), any())).thenReturn(Map.of("success", true, "synced", 3));
    }

    private PayrollScheduler instance() {
        return new PayrollScheduler(sync, mail, new PayPeriodCalculator(), settings, new ScheduledJobClaims(jdbc));
    }

    @Test
    @DisplayName("TWO INSTANCES: the month is synced and mailed once; the next month again once")
    void onceAMonth() {
        PayrollScheduler first = instance();
        PayrollScheduler second = instance();

        first.runMonthlyAutoSync(LocalDate.of(2026, 12, 20));
        second.runMonthlyAutoSync(LocalDate.of(2026, 12, 20));

        verify(sync, times(1)).syncFromHrms(LocalDate.of(2026, 11, 21), LocalDate.of(2026, 12, 20));
        verify(mail, times(1)).sendAttendanceSyncSuccess(
                eq("projects@oryfolks.com"), anyString(), eq(2026), eq(3), anyString(), anyInt());

        second.runMonthlyAutoSync(LocalDate.of(2027, 1, 20));
        first.runMonthlyAutoSync(LocalDate.of(2027, 1, 20));

        verify(sync, times(2)).syncFromHrms(any(), any());
    }

    @Test
    @DisplayName("it runs on the last day of the chosen cycle, not on the 20th once that is no longer the end")
    void followsTheChosenCycle() {
        PayPeriodCalculator.useSchedule(new PayCycleSchedule(
                Map.of(java.time.YearMonth.of(2027, 1), PayCycleRule.DAY_25)));
        try {
            PayrollScheduler job = instance();

            job.runMonthlyAutoSync(LocalDate.of(2027, 1, 20));
            verify(sync, never()).syncFromHrms(any(), any());

            job.runMonthlyAutoSync(LocalDate.of(2027, 1, 25));
            verify(sync).syncFromHrms(LocalDate.of(2026, 12, 21), LocalDate.of(2027, 1, 25));
        } finally {
            PayPeriodCalculator.useSchedule(PayCycleSchedule.DEFAULT);
        }
    }

    @Test
    @DisplayName("if the claim cannot be recorded the job still runs")
    void aMissingTableDoesNotStopTheJob() {
        JdbcTemplate broken = mock(JdbcTemplate.class);
        when(broken.update(anyString(), any(), any()))
                .thenThrow(new org.springframework.jdbc.BadSqlGrammarException("claim", "INSERT",
                        new java.sql.SQLException("relation \"scheduled_job_claims\" does not exist")));

        assertThat(new ScheduledJobClaims(broken).claim("payroll-auto-sync:2026-12")).isTrue();
    }
}
