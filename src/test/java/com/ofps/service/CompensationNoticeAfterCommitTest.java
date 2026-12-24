package com.ofps.service;

import com.ofps.config.DataSeeder;
import com.ofps.model.AuditLog;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.repository.AuditLogRepository;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The part of the notifications a unit test cannot see: what really happens around a commit, with the real listener, the real
 * transaction manager and real tables (the lightweight H2 context, as in {@code AuditLogRoundTripTest}).
 *
 * <p>A listener that runs after the commit would, by default, join the transaction that has just finished, and what it writes might
 * never be committed; one that throws would raise an error to a caller whose work IS saved. These tests pin both down. Rows are
 * read through {@link JdbcTemplate}, which uses its own connection, so what it sees is what was committed.
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Compensation notices are sent after the commit, in their own transaction")
class CompensationNoticeAfterCommitTest {

    /** Keep context startup deterministic: no seeded data (mirrors RbacMatrixTest). */
    @MockBean
    private DataSeeder dataSeeder;

    @Autowired private ApplicationEventPublisher publisher;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuditLogRepository auditLogRepository;

    private CompensationRequest raise(long id) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(Kind.INCREMENT);
        r.setEmployeeId("EMP-P");
        r.setEmployeeName("Priya");
        r.setOldAnnualCtc(new BigDecimal("720000"));
        r.setNewAnnualCtc(new BigDecimal("900000"));
        r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        r.setReason("Annual review");
        r.setCreatedBy("manager1");
        return r;
    }

    private int notificationsAbout(long requestId) {
        Integer n = jdbc.queryForObject("select count(*) from notifications where related_entity_id = ?", Integer.class,
                String.valueOf(requestId));
        return n == null ? 0 : n;
    }

    @Test
    @DisplayName("the notice is saved, and committed, once the transaction that published it has committed")
    void savedAfterTheCommit() {
        long id = 9_100_001L;
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            publisher.publishEvent(new CompensationNotice(CompensationNotice.Type.NEEDS_DECISION, raise(id)));
            assertThat(notificationsAbout(id)).as("nothing yet: the transaction has not committed").isZero();
        });

        List<Map<String, Object>> rows = jdbc.queryForList(
                "select recipient_id, title, type from notifications where related_entity_id = ?", String.valueOf(id));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("recipient_id")).isEqualTo("hr@oryfolks.com");
        assertThat((String) rows.get(0).get("title")).startsWith("Compensation request needs approval");
        assertThat(rows.get(0).get("type")).isEqualTo("info");
    }

    @Test
    @DisplayName("a transaction that rolls back sends nothing")
    void nothingWhenItRollsBack() {
        long id = 9_100_002L;
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            publisher.publishEvent(new CompensationNotice(CompensationNotice.Type.NEEDS_DECISION, raise(id)));
            status.setRollbackOnly();
        });

        assertThat(notificationsAbout(id)).isZero();
    }

    @Test
    @DisplayName("a notice that cannot be sent raises no error to the caller, and the caller's own work stays committed")
    void aFailureDoesNotTouchTheCallersWork() {
        long id = 9_100_003L;
        CompensationRequest unreadable = raise(id);
        unreadable.setEffectiveFrom(null);                  // the message cannot be written: the listener fails
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            AuditLog marker = new AuditLog();
            marker.setUsername("hr.user");
            marker.setUserRole("HR");
            marker.setAction("NOTICE_TEST_" + id);
            marker.setCategory("PAYROLL");
            marker.setDetails("work done in the same transaction as the notice");
            auditLogRepository.save(marker);
            publisher.publishEvent(new CompensationNotice(CompensationNotice.Type.NEEDS_DECISION, unreadable));
        });                                                  // would throw if the listener's failure reached us

        Integer saved = jdbc.queryForObject("select count(*) from audit_log where action = ?", Integer.class, "NOTICE_TEST_" + id);
        assertThat(saved).isEqualTo(1);
        assertThat(notificationsAbout(id)).isZero();
    }
}
