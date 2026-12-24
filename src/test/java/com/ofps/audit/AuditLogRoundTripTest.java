package com.ofps.audit;

import com.ofps.config.DataSeeder;
import com.ofps.model.AuditLog;
import com.ofps.repository.AuditLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Writes and reads back one general audit entry through {@link AuditLogRepository} →
 * the {@code audit_log} table. Proves the AuditLog entity ↔ table mapping is sound and
 * the repository queries {@code AuditLogService} relies on work end-to-end.
 *
 * Boots on the lightweight H2 context (profile {@code test}, same as RbacMatrixTest) so
 * it runs under surefire with no Docker. Hibernate builds audit_log from the entity, so
 * this confirms the exact columns the V23 Flyway migration mirrors are valid. The matching
 * clean-Postgres migration (V23) is verified separately via Flyway.
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("General audit entry round-trips through audit_log")
class AuditLogRoundTripTest {

    /** Keep context startup deterministic — no seed side effects (mirrors RbacMatrixTest). */
    @MockBean
    private DataSeeder dataSeeder;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    void auditEntry_writesAndReadsBack() {
        AuditLog entry = new AuditLog();
        entry.setUsername("hr.user");
        entry.setUserRole("HR");
        entry.setAction("PROFILE_UPDATE_APPROVED");
        entry.setCategory("EMPLOYEE");
        entry.setDetails("Approved salary change for EMP-1: '80000' → '86000'");
        entry.setIpAddress("127.0.0.1");

        AuditLog saved = auditLogRepository.save(entry);
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getTimestamp()).isNotNull();      // entity default applied

        // Read back via the category query AuditLogService uses
        List<AuditLog> byCategory = auditLogRepository.findByCategoryOrderByTimestampDesc("EMPLOYEE");
        assertThat(byCategory).extracting(AuditLog::getAction).contains("PROFILE_UPDATE_APPROVED");

        AuditLog reread = auditLogRepository.findById(saved.getId()).orElseThrow();
        assertThat(reread.getUsername()).isEqualTo("hr.user");
        assertThat(reread.getUserRole()).isEqualTo("HR");
        assertThat(reread.getCategory()).isEqualTo("EMPLOYEE");
        assertThat(reread.getDetails()).contains("86000");
        assertThat(reread.getIpAddress()).isEqualTo("127.0.0.1");
    }
}
