package com.ofps.service;

import com.ofps.config.DataSeeder;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The audit trail the payroll syncs write after a commit has to REACH the database.
 *
 * <p>Found 2026-10-18 while testing the notifications: a listener that runs after the commit joins the transaction that has just
 * finished, and what it writes through a repository is never committed. The syncs recompute in a transaction of their own
 * ({@code recomputeOpenRecord} is REQUIRES_NEW) but wrote their audit lines (including the "could not be recomputed, do it by hand"
 * line HR is meant to act on) outside it. Rows are read through {@link JdbcTemplate}, which has its own connection, so what it
 * sees is what was committed. The computation is a mock; everything else (listener, audit service, repository, tables) is real.
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("The payroll syncs' audit lines are committed")
class CompensationSyncAuditAfterCommitTest {

    @MockBean private DataSeeder dataSeeder;
    @MockBean private PayrollComputationService computation;
    @MockBean private PayrollRecordRepository recordRepository;
    @MockBean private PayrollRunRepository runRepository;

    @Autowired private ApplicationEventPublisher publisher;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;

    private UUID aComputedRunWithARecordFor(String employeeId, LocalDate cycleStart) {
        UUID runId = UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(runId);
        run.setStatus(PayrollRunStatus.COMPUTED);
        run.setCycleStart(cycleStart);
        run.setPeriodLabel("NOV 2026");
        PayrollRecord record = new PayrollRecord();
        record.setRunId(runId);
        record.setEmployeeId(employeeId);
        when(runRepository.findById(runId)).thenReturn(java.util.Optional.of(run));
        when(runRepository.findAll()).thenReturn(List.of(run));
        when(recordRepository.findByEmployeeId(employeeId)).thenReturn(List.of(record));
        return runId;
    }

    private int auditLines(String action, String employeeId) {
        Integer n = jdbc.queryForObject("select count(*) from audit_log where action = ? and details like ?", Integer.class,
                action, "%" + employeeId + "%");
        return n == null ? 0 : n;
    }

    @Test
    @DisplayName("a raise recomputed in a computed run leaves its audit line")
    void raiseRecomputeIsAudited() {
        UUID run = aComputedRunWithARecordFor("EMP-AUDIT-1", LocalDate.of(2026, 10, 21));
        when(computation.recomputeOpenRecord(run, "EMP-AUDIT-1", "hr.priya")).thenReturn(true);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                publisher.publishEvent(new CompensationChangedEvent("EMP-AUDIT-1", 41L, LocalDate.of(2026, 10, 21), "hr.priya")));

        assertThat(auditLines("INCREMENT_RECOMPUTE", "EMP-AUDIT-1")).isEqualTo(1);
    }

    @Test
    @DisplayName("a recompute that failed leaves the line HR is meant to act on")
    void raiseRecomputeFailureIsAudited() {
        UUID run = aComputedRunWithARecordFor("EMP-AUDIT-2", LocalDate.of(2026, 10, 21));
        when(computation.recomputeOpenRecord(run, "EMP-AUDIT-2", "hr.priya")).thenThrow(new RuntimeException("engine down"));

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                publisher.publishEvent(new CompensationChangedEvent("EMP-AUDIT-2", 42L, LocalDate.of(2026, 10, 21), "hr.priya")));

        assertThat(auditLines("INCREMENT_RECOMPUTE_FAILED", "EMP-AUDIT-2")).isEqualTo(1);
    }

    @Test
    @DisplayName("a payment added to a computed run leaves its audit line")
    void paymentJoiningARunIsAudited() {
        UUID run = aComputedRunWithARecordFor("EMP-AUDIT-3", LocalDate.of(2026, 9, 21));
        when(computation.recomputeOpenRecord(run, "EMP-AUDIT-3", "hr.priya")).thenReturn(true);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                publisher.publishEvent(new CompensationQueuedEvent("EMP-AUDIT-3", 52L, LocalDate.of(2026, 9, 21), "hr.priya")));

        assertThat(auditLines("COMPENSATION_QUEUE_RECOMPUTE", "EMP-AUDIT-3")).isEqualTo(1);
    }

    @Test
    @DisplayName("the tax-regime sync's audit line reaches the database too")
    void regimeChangeIsAudited() {
        UUID run = aComputedRunWithARecordFor("EMP-AUDIT-4", LocalDate.of(2026, 9, 21));
        when(computation.recomputeOpenRecord(run, "EMP-AUDIT-4", "hr.priya")).thenReturn(true);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                publisher.publishEvent(new TaxRegimeChangedEvent("EMP-AUDIT-4", "OLD_REGIME", "NEW_REGIME", java.time.LocalDateTime.now(), "hr.priya")));

        assertThat(auditLines("REGIME_CHANGE_RECOMPUTE", "EMP-AUDIT-4")).isEqualTo(1);
    }
}
