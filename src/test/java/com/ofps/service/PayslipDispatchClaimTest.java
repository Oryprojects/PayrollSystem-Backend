package com.ofps.service;

import com.ofps.config.DataSeeder;
import com.ofps.model.PayslipDispatchLog;
import com.ofps.repository.PayslipDispatchLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The payslip-email lock is a row in payslip_dispatch_log, claimed with one atomic UPDATE (not an in-memory map), so it holds
 * across restarts and across servers. Runs the real {@code claim} query on the H2 test context (same setup as AuditLogRoundTripTest).
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Payslip dispatch claim is a database lock")
class PayslipDispatchClaimTest {

    @MockBean private DataSeeder dataSeeder;
    @Autowired private PayslipDispatchLogRepository repo;

    private PayslipDispatchLog row(UUID run, String status, LocalDateTime queuedAt) {
        PayslipDispatchLog l = new PayslipDispatchLog();
        l.setRunId(run);
        l.setEmployeeId("EMP-1");
        l.setPayrollRecordId(1L);
        l.setCycleId(1L);
        l.setStatus(status);
        l.setQueuedAt(queuedAt);
        l.setRetryCount(0);
        return repo.saveAndFlush(l);
    }

    @Test
    void onlyOneOfTwoClaimsWins_andAStaleOrFinishedRowCanBeClaimedAgain() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime staleBefore = now.minus(PayslipDispatchService.STALE);

        // A SENT row can be claimed (re-send), and then it is held...
        UUID run = UUID.randomUUID();
        row(run, "SENT", null);
        assertThat(repo.claim(run, "EMP-1", now, staleBefore)).isEqualTo(1);
        assertThat(repo.findByRunIdAndEmployeeId(run, "EMP-1")).get().extracting(PayslipDispatchLog::getStatus).isEqualTo("PENDING");
        // ...so the second claim (another click, another server) loses.
        assertThat(repo.claim(run, "EMP-1", now, staleBefore)).isEqualTo(0);

        // A PENDING left by a crash longer ago than the stale window is claimable again.
        UUID crashed = UUID.randomUUID();
        row(crashed, "PENDING", now.minusMinutes(30));
        assertThat(repo.claim(crashed, "EMP-1", now, staleBefore)).isEqualTo(1);

        // A fresh PENDING belongs to someone else.
        UUID fresh = UUID.randomUUID();
        row(fresh, "PENDING", now.minusMinutes(1));
        assertThat(repo.claim(fresh, "EMP-1", now, staleBefore)).isEqualTo(0);

        // Claiming a row that does not exist claims nothing.
        assertThat(repo.claim(UUID.randomUUID(), "EMP-1", now, staleBefore)).isEqualTo(0);
    }
}
