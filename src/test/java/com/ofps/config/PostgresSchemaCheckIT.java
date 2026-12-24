package com.ofps.config;

import com.ofps.model.ApprovalHistory;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollRun;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.ApprovalHistoryRepository;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayrollAdjustmentRepository;
import com.ofps.repository.SalaryRevisionRepository;
import com.ofps.service.CompensationQueue;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Opt-in checks against a REAL PostgreSQL, for changes that add or alter a table or an entity.
 *
 * <p>Why it exists: production runs {@code spring.jpa.hibernate.ddl-auto=none}, so an entity that names a column the migrations
 * never created does not stop the app starting; it fails on the first query that touches it. The unit tests cannot see this (H2
 * builds its schema from the entities themselves, with Flyway off). Here Flyway starts against an EMPTY database and applies every
 * migration the way production does, and the tables a change adds are exercised for real: insert, read back, every CHECK and the
 * partial unique index.
 *
 * <p>Deliberately NOT a blanket Hibernate {@code validate}: a schema built from the migrations has pre-existing, harmless drift
 * (for example {@code employees.salary} and {@code annual_ctc} are {@code double precision}, the entity says BigDecimal) that would
 * fail it before it reached anything of ours.
 *
 * <p>Named {@code *IT} so the normal {@code ./mvnw test} run (the "Backend tests" CI job, which has no database) never picks it up; and
 * skipped unless a database is named, so {@code mvn verify} without one is unaffected too. The CI job "Schema check (PostgreSQL)"
 * names one, a PostgreSQL 16 service container, and fails if every test was skipped (Maven reports a skipped class as a success).
 * To run it by hand:
 * <pre>
 *   createdb ofps_check
 *   ./mvnw test -Dtest=PostgresSchemaCheckIT \
 *       -Dofps.schemaCheck.url=jdbc:postgresql://localhost:5432/ofps_check \
 *       -Dofps.schemaCheck.user=postgres -Dofps.schemaCheck.password=...
 * </pre>
 * The database must be empty; Flyway owns its schema. Each test runs in a transaction that is rolled back.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfSystemProperty(named = "ofps.schemaCheck.url", matches = ".+")
@org.springframework.context.annotation.Import(com.ofps.security.LoginAttemptStore.class)
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.flyway.enabled=true",
        "spring.flyway.validate-on-migrate=true",
        "spring.flyway.out-of-order=false",
        "spring.datasource.driver-class-name=org.postgresql.Driver",
})
class PostgresSchemaCheckIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getProperty("ofps.schemaCheck.url"));
        registry.add("spring.datasource.username", () -> System.getProperty("ofps.schemaCheck.user", "postgres"));
        registry.add("spring.datasource.password", () -> System.getProperty("ofps.schemaCheck.password", ""));
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private SalaryRevisionRepository revisions;
    @Autowired private ApprovalHistoryRepository ledger;
    @Autowired private PayrollAdjustmentRepository lines;
    @Autowired private com.ofps.repository.CompensationPayTypeRepository payTypes;
    @Autowired private com.ofps.repository.CompanySettingsRepository settingsRepository;
    @Autowired private com.ofps.repository.EmailOutboxRepository outbox;
    @Autowired private com.ofps.repository.OtpTokenRepository otpTokens;
    /** The application's own bean, so that its transaction handling is what runs. */
    @Autowired private com.ofps.security.LoginAttemptStore loginAttempts;
    @Autowired private jakarta.persistence.EntityManagerFactory entityManagers;
    @Autowired private javax.sql.DataSource dataSource;

    private static final LocalDate SEP_CYCLE = LocalDate.of(2026, 8, 21);

    private CompensationRequest increment(String employeeId, String oldCtc, String newCtc) {
        CompensationRequest r = new CompensationRequest();
        r.setKind(Kind.INCREMENT);
        r.setEmployeeId(employeeId);
        r.setEmployeeName("Priya");
        r.setDepartment("Engineering");
        r.setOldAnnualCtc(new BigDecimal(oldCtc));
        r.setNewAnnualCtc(new BigDecimal(newCtc));
        r.setEffectiveFrom(SEP_CYCLE);
        r.setReason("Annual review");
        r.setStatus(Status.PENDING);
        r.setCreatedBy("manager");
        return r;
    }

    private CompensationRequest adjustment(String employeeId, Kind kind, String amount) {
        CompensationRequest r = new CompensationRequest();
        r.setKind(kind);
        r.setEmployeeId(employeeId);
        r.setAmount(new BigDecimal(amount));
        r.setEffectiveFrom(SEP_CYCLE);
        r.setReason("Diwali");
        r.setStatus(Status.APPROVED);
        r.setCreatedBy("manager");
        return r;
    }

    @Test
    void flywayAppliedEveryMigrationIncludingV91() {
        Integer applied = jdbc.queryForObject(
                "select count(*) from flyway_schema_history where success = true and version is not null", Integer.class);
        Integer newest = jdbc.queryForObject(
                "select max(version::int) from flyway_schema_history where success = true and version is not null", Integer.class);
        assertThat(applied).as("migrations applied by Flyway").isGreaterThan(80);
        assertThat(newest).isGreaterThanOrEqualTo(91);
    }

    @Test
    void anIncrementAndAnAdjustmentRoundTripThroughTheRealTable() {
        CompensationRequest inc = increment("EMP-P", "720000.00", "900000.00");
        CompensationRequest bonus = adjustment("EMP-P", Kind.PERFORMANCE_ALLOWANCE, "5000.50");
        requests.saveAndFlush(inc);
        requests.saveAndFlush(bonus);

        CompensationRequest back = requests.findById(inc.getId()).orElseThrow();
        assertThat(back.getKind()).isEqualTo(Kind.INCREMENT);
        assertThat(back.getOldAnnualCtc()).isEqualByComparingTo("720000");
        assertThat(back.getNewAnnualCtc()).isEqualByComparingTo("900000");
        assertThat(back.getEffectiveFrom()).isEqualTo(SEP_CYCLE);
        assertThat(back.getStatus()).isEqualTo(Status.PENDING);
        assertThat(back.getSource()).isEqualTo(CompensationRequest.SOURCE_MANAGER);
        assertThat(back.getCreatedAt()).isNotNull();
        assertThat(requests.findById(bonus.getId()).orElseThrow().getAmount()).isEqualByComparingTo("5000.50");
        assertThat(requests.findById(bonus.getId()).orElseThrow().getKind().adjustmentType())
                .isEqualTo(com.ofps.model.PayrollAdjustment.AdjustmentType.INCENTIVE);
    }

    @Test
    void theResolversQueryFindsTheEarliestApprovedIncrementAfterACycle() {
        CompensationRequest later = increment("EMP-Q", "900000", "1000000");
        later.setStatus(Status.APPROVED);
        later.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        CompensationRequest sooner = increment("EMP-Q", "720000", "900000");
        sooner.setStatus(Status.APPROVED);                                           // effective 21-Aug-2026
        CompensationRequest pending = increment("EMP-R", "600000", "700000");        // PENDING: must not count
        CompensationRequest cancelled = increment("EMP-S", "600000", "700000");
        cancelled.setStatus(Status.CANCELLED);
        requests.saveAll(java.util.List.of(later, sooner, pending, cancelled));
        requests.flush();

        // a cycle opening 21-Jul precedes both raises: the EARLIEST one's old CTC applies
        assertThat(requests.firstApprovedIncrementAfter("EMP-Q", LocalDate.of(2026, 7, 21)))
                .map(CompensationRequest::getOldAnnualCtc).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("720000"));
        // the cycle that opens on the effective date itself is NOT before it
        assertThat(requests.firstApprovedIncrementAfter("EMP-Q", SEP_CYCLE))
                .map(CompensationRequest::getOldAnnualCtc).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("900000"));
        assertThat(requests.firstApprovedIncrementAfter("EMP-Q", LocalDate.of(2026, 10, 21))).isEmpty();
        assertThat(requests.firstApprovedIncrementAfter("EMP-R", LocalDate.of(2026, 7, 21))).isEmpty();
        assertThat(requests.firstApprovedIncrementAfter("EMP-S", LocalDate.of(2026, 7, 21))).isEmpty();
    }

    @Test
    void theOpenProposalAndLatestApprovedLookups() {
        CompensationRequest approvedOld = increment("EMP-V", "600000", "700000");
        approvedOld.setStatus(Status.APPROVED);
        approvedOld.setEffectiveFrom(LocalDate.of(2025, 4, 21));
        CompensationRequest approvedNew = increment("EMP-V", "700000", "800000");
        approvedNew.setStatus(Status.APPROVED);
        approvedNew.setEffectiveFrom(LocalDate.of(2026, 4, 21));
        CompensationRequest rejected = increment("EMP-V", "800000", "950000");
        rejected.setStatus(Status.REJECTED);
        rejected.setReviewNote("Not now");
        rejected.setEffectiveFrom(LocalDate.of(2027, 1, 21));
        CompensationRequest open = increment("EMP-V", "800000", "850000");
        requests.saveAll(java.util.List.of(approvedOld, approvedNew, rejected, open));
        requests.flush();

        assertThat(requests.pendingIncrementFor("EMP-V")).map(CompensationRequest::getId).contains(open.getId());
        assertThat(requests.pendingIncrementFor("EMP-NOBODY")).isEmpty();
        assertThat(requests.latestApprovedIncrementFor("EMP-V")).map(CompensationRequest::getId)
                .as("the newest by EFFECTIVE date, not by when it was typed in").contains(approvedNew.getId());
    }

    @Test
    void theListingsAreNewestFirstAndSkipSoftDeletedRows() {
        CompensationRequest first = increment("EMP-W", "600000", "700000");
        first.setStatus(Status.CANCELLED);
        requests.saveAndFlush(first);
        jdbc.update("update compensation_requests set created_at = created_at - interval '2 day' where id = ?", first.getId());
        CompensationRequest second = increment("EMP-W", "600000", "710000");
        requests.saveAndFlush(second);
        CompensationRequest deleted = adjustment("EMP-W", Kind.BONUS, "1000");
        deleted.setDeletedAt(LocalDateTime.now());
        requests.saveAndFlush(deleted);
        requests.flush();
        jdbc.execute("select 1");                                  // make sure the update above is visible to the queries below

        assertThat(requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(java.util.List.of("EMP-W")))
                .extracting(CompensationRequest::getId).containsExactly(second.getId(), first.getId());
        assertThat(requests.findByCreatedByAndDeletedAtIsNullOrderByCreatedAtDesc("manager"))
                .extracting(CompensationRequest::getId).contains(second.getId(), first.getId()).doesNotContain(deleted.getId());
        assertThat(requests.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(Status.CANCELLED))
                .extracting(CompensationRequest::getId).contains(first.getId());
        assertThat(requests.findByIdAndDeletedAtIsNull(deleted.getId())).isEmpty();
    }

    @Test
    void anIncrementWithoutBothCtcsIsRefusedByTheTable() {
        CompensationRequest r = increment("EMP-P", "720000", "900000");
        r.setNewAnnualCtc(null);                      // a CHECK passes on NULL unless the test says IS NOT NULL: this proves it does
        assertThatThrownBy(() -> requests.saveAndFlush(r)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anAdjustmentWithACtcOrNoAmountIsRefusedByTheTable() {
        CompensationRequest withCtc = adjustment("EMP-P", Kind.BONUS, "1000");
        withCtc.setOldAnnualCtc(new BigDecimal("600000"));
        assertThatThrownBy(() -> requests.saveAndFlush(withCtc)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anAdjustmentWithAZeroAmountIsRefusedByTheTable() {
        CompensationRequest zero = adjustment("EMP-P", Kind.ARREARS, "0");
        assertThatThrownBy(() -> requests.saveAndFlush(zero)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aRejectionNeedsAReasonInTheTableToo() {
        CompensationRequest r = increment("EMP-P", "720000", "900000");
        r.setStatus(Status.REJECTED);
        r.setReviewNote("   ");
        assertThatThrownBy(() -> requests.saveAndFlush(r)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void onlyOnePendingIncrementPerEmployee_butManyAdjustmentsAndDecidedOnes() {
        requests.saveAndFlush(increment("EMP-U", "720000", "800000"));
        CompensationRequest decided = increment("EMP-U", "720000", "850000");
        decided.setStatus(Status.CANCELLED);                                         // not PENDING: allowed alongside
        requests.saveAndFlush(decided);
        requests.saveAndFlush(adjustment("EMP-U", Kind.BONUS, "1000"));
        requests.saveAndFlush(adjustment("EMP-U", Kind.BONUS, "2000"));              // adjustments are not limited

        assertThatThrownBy(() -> requests.saveAndFlush(increment("EMP-U", "720000", "900000")))
                .as("a second PENDING increment for the same employee")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theRevisionLogKeepsItsNewColumns_andOldRowsGetTheDefaults() {
        SalaryRevision rev = new SalaryRevision();
        rev.setEmployeeId("EMP-P");
        rev.setOldAnnualCtc(new BigDecimal("720000"));
        rev.setNewAnnualCtc(new BigDecimal("900000"));
        rev.setChangedBy("hr");
        rev.setSource(SalaryRevision.SOURCE_INCREMENT);
        rev.setEffectiveFrom(SEP_CYCLE);
        rev.setRequestId(42L);
        revisions.saveAndFlush(rev);

        SalaryRevision back = revisions.findById(rev.getId()).orElseThrow();
        assertThat(back.getSource()).isEqualTo("INCREMENT");
        assertThat(back.getEffectiveFrom()).isEqualTo(SEP_CYCLE);
        assertThat(back.getRequestId()).isEqualTo(42L);

        SalaryRevision edit = new SalaryRevision();                                  // a profile edit: defaults apply
        edit.setEmployeeId("EMP-P");
        edit.setChangedBy("hr");
        revisions.saveAndFlush(edit);
        SalaryRevision editBack = revisions.findById(edit.getId()).orElseThrow();
        assertThat(editBack.getSource()).isEqualTo("PROFILE_EDIT");
        assertThat(editBack.getEffectiveFrom()).isNull();
        assertThat(editBack.getRequestId()).isNull();
    }

    @Test
    void theApprovalLedgerAcceptsTheNewDomain() {
        ApprovalHistory h = new ApprovalHistory();
        h.setDomain(ApprovalHistory.Domain.COMPENSATION_REQUEST);
        h.setEntityId("7");
        h.setEntityLabel("Increment 720000 -> 900000");
        h.setDecision(ApprovalHistory.Decision.APPROVED);
        h.setDecidedBy("hr");
        h.setDecidedAt(LocalDateTime.now());
        ledger.saveAndFlush(h);

        assertThat(ledger.findById(h.getId()).orElseThrow().getDomain()).isEqualTo(ApprovalHistory.Domain.COMPENSATION_REQUEST);
    }

    @Test
    void theApprovalLedgerStillRefusesADomainItDoesNotKnow() {
        assertThatThrownBy(() -> jdbc.update(
                "insert into approval_history (domain, entity_id, decision, decided_by, decided_at) values (?,?,?,?, now())",
                "NOT_A_DOMAIN", "1", "APPROVED", "hr"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ── the compensation queue: the queries the payroll run and the managers' screens depend on ──────────

    private CompensationRequest queued(String employeeId, Kind kind, String amount, LocalDate cycle, Status status) {
        CompensationRequest r = adjustment(employeeId, kind, amount);
        r.setEffectiveFrom(cycle);
        r.setStatus(status);
        if (status == Status.REJECTED) r.setReviewNote("Not this month");        // the table insists on a reason
        return requests.saveAndFlush(r);
    }

    @Test
    void lockByIdReturnsTheRowForUpdate_andNotASoftDeletedOne() {
        CompensationRequest live = queued("EMP-L", Kind.BONUS, "1000", SEP_CYCLE, Status.PENDING);
        CompensationRequest gone = adjustment("EMP-L", Kind.BONUS, "2000");
        gone.setDeletedAt(LocalDateTime.now());
        requests.saveAndFlush(gone);

        assertThat(requests.lockById(live.getId())).map(CompensationRequest::getId).contains(live.getId());
        assertThat(requests.lockById(gone.getId())).isEmpty();
        assertThat(requests.lockById(-1L)).isEmpty();
    }

    @Test
    void theWaitingQueueIsApprovedPaymentsOfOneCycle_oldestFirst_notRaisesNorOtherStates() {
        LocalDate other = SEP_CYCLE.plusMonths(1);
        CompensationRequest first = queued("EMP-A", Kind.BONUS, "1000", SEP_CYCLE, Status.APPROVED);
        CompensationRequest second = queued("EMP-B", Kind.PERFORMANCE_ALLOWANCE, "2000", SEP_CYCLE, Status.APPROVED);
        CompensationRequest third = queued("EMP-A", Kind.ARREARS, "3000", SEP_CYCLE, Status.APPROVED);
        queued("EMP-A", Kind.BONUS, "4000", other, Status.APPROVED);                 // another month
        queued("EMP-A", Kind.BONUS, "5000", SEP_CYCLE, Status.PENDING);              // not approved yet
        queued("EMP-A", Kind.BONUS, "6000", SEP_CYCLE, Status.APPLIED);              // already in a run
        queued("EMP-A", Kind.BONUS, "7000", SEP_CYCLE, Status.CANCELLED);
        CompensationRequest raise = increment("EMP-A", "600000", "700000");          // an approved RAISE for the same cycle
        raise.setStatus(Status.APPROVED);
        requests.saveAndFlush(raise);
        CompensationRequest deleted = adjustment("EMP-A", Kind.BONUS, "8000");
        deleted.setDeletedAt(LocalDateTime.now());
        requests.saveAndFlush(deleted);

        assertThat(requests.lockWaiting(Status.APPROVED, CompensationRequestRepository.ADJUSTMENT_KINDS, SEP_CYCLE))
                .extracting(CompensationRequest::getId).containsExactly(first.getId(), second.getId(), third.getId());
        assertThat(requests.lockWaitingFor("EMP-A", Status.APPROVED, CompensationRequestRepository.ADJUSTMENT_KINDS, SEP_CYCLE))
                .extracting(CompensationRequest::getId).containsExactly(first.getId(), third.getId());
        assertThat(requests.lockWaitingFor("EMP-NOBODY", Status.APPROVED, CompensationRequestRepository.ADJUSTMENT_KINDS, SEP_CYCLE))
                .isEmpty();
    }

    @Test
    void whatAPersonAlreadyHasComingForAMonth_countsPendingApprovedAndAppliedFromManagersOnly() {
        LocalDate other = SEP_CYCLE.plusMonths(1);
        CompensationRequest pending = queued("EMP-C", Kind.BONUS, "1000", SEP_CYCLE, Status.PENDING);
        CompensationRequest approved = queued("EMP-C", Kind.PERFORMANCE_ALLOWANCE, "2000", SEP_CYCLE, Status.APPROVED);
        CompensationRequest applied = queued("EMP-C", Kind.ARREARS, "3000", SEP_CYCLE, Status.APPLIED);
        queued("EMP-C", Kind.BONUS, "4000", SEP_CYCLE, Status.REJECTED);
        queued("EMP-C", Kind.BONUS, "5000", SEP_CYCLE, Status.CANCELLED);
        queued("EMP-C", Kind.BONUS, "6000", other, Status.APPROVED);                  // another month
        queued("EMP-D", Kind.BONUS, "7000", SEP_CYCLE, Status.APPROVED);              // someone else
        CompensationRequest fromRaise = adjustment("EMP-C", Kind.ARREARS, "8000");    // arrears an approved raise made: HR decided it
        fromRaise.setSource(CompensationRequest.SOURCE_INCREMENT);
        requests.saveAndFlush(fromRaise);
        CompensationRequest deleted = adjustment("EMP-C", Kind.BONUS, "9000");
        deleted.setDeletedAt(LocalDateTime.now());
        requests.saveAndFlush(deleted);

        assertThat(requests.committedAdjustmentsFor("EMP-C", SEP_CYCLE))
                .extracting(CompensationRequest::getId).containsExactlyInAnyOrder(pending.getId(), approved.getId(), applied.getId());
    }

    @Test
    void theRealQueueTakesAPaymentIntoARun_putsItBackWhenTheRunIsDeleted_andClosesItWhenItsLineIsRemoved() {
        CompensationQueue queue = new CompensationQueue();
        ReflectionTestUtils.setField(queue, "requests", requests);
        ReflectionTestUtils.setField(queue, "adjustments", lines);
        PayrollRun run = new PayrollRun();
        run.setId(java.util.UUID.randomUUID());
        run.setCycleStart(SEP_CYCLE);
        CompensationRequest bonus = queued("EMP-Q", Kind.BONUS, "5000.50", SEP_CYCLE, Status.APPROVED);
        CompensationRequest outsider = queued("EMP-X", Kind.BONUS, "100", SEP_CYCLE, Status.APPROVED);

        assertThat(queue.materialize(run, java.util.Set.of("EMP-Q"), "system")).containsExactly("EMP-Q");
        requests.flush();

        CompensationRequest applied = requests.findById(bonus.getId()).orElseThrow();
        assertThat(applied.getStatus()).isEqualTo(Status.APPLIED);
        assertThat(applied.getAppliedRunId()).isEqualTo(run.getId());
        assertThat(applied.getAppliedAdjustmentId()).isNotNull();
        PayrollAdjustment line = lines.findById(applied.getAppliedAdjustmentId()).orElseThrow();
        assertThat(line.getRunId()).isEqualTo(run.getId());
        assertThat(line.getType()).isEqualTo(PayrollAdjustment.AdjustmentType.BONUS);
        assertThat(line.getAmount()).isEqualByComparingTo("5000.50");
        assertThat(requests.findById(outsider.getId()).orElseThrow().getStatus()).isEqualTo(Status.APPROVED);
        assertThat(requests.lockWaiting(Status.APPROVED, CompensationRequestRepository.ADJUSTMENT_KINDS, SEP_CYCLE))
                .as("taken once: the queue no longer offers it").extracting(CompensationRequest::getId).containsExactly(outsider.getId());

        // the request behind the line can be found from the line, which is how Undo and the manager guard work
        assertThat(queue.requestForLine(line.getId())).map(CompensationRequest::getId).contains(bonus.getId());
        assertThat(requests.findByAppliedRunIdAndStatusAndDeletedAtIsNull(run.getId(), Status.APPLIED))
                .extracting(CompensationRequest::getId).containsExactly(bonus.getId());

        // the run is deleted: back in the queue, untied from it
        assertThat(queue.releaseRun(run.getId())).isEqualTo(1);
        requests.flush();
        CompensationRequest released = requests.findById(bonus.getId()).orElseThrow();
        assertThat(released.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(released.getAppliedRunId()).isNull();
        assertThat(released.getAppliedAdjustmentId()).isNull();

        // taken again by the next run, then its line is removed: the request is closed, not queued again
        PayrollRun again = new PayrollRun();
        again.setId(java.util.UUID.randomUUID());
        again.setCycleStart(SEP_CYCLE);
        queue.materialize(again, java.util.Set.of("EMP-Q"), "system");
        requests.flush();
        Long lineId = requests.findById(bonus.getId()).orElseThrow().getAppliedAdjustmentId();
        assertThat(queue.onLineRemoved(lines.findById(lineId).orElseThrow(), "manager")).map(CompensationRequest::getId).contains(bonus.getId());
        requests.flush();
        assertThat(requests.findById(bonus.getId()).orElseThrow().getStatus()).isEqualTo(Status.CANCELLED);
    }
    // ── the pay structure (V106, V107) and what V106 took out of the settings (V104, V105) ─────────────────

    @Test
    void flywaySeededThePayStructure_inTheOrderTheScreensShowIt_withNotesThatStateNoFigure() {
        java.util.List<com.ofps.model.CompensationPayType> rows = payTypes.findAllByOrderBySortOrderAsc();

        assertThat(rows).extracting(com.ofps.model.CompensationPayType::getCode).containsExactly(
                "ANNUAL_INCREMENT", "PROMOTION_INCREMENT", "INTERN_CONVERSION", "PERFORMANCE_BONUS", "FESTIVAL_BONUS", "SPOT_AWARD",
                "REFERRAL_BONUS", "RETENTION_BONUS", "QUARTERLY_PERFORMANCE_ALLOWANCE", "ARREARS_INCREMENT", "ARREARS_SKIPPED_SALARY");
        com.ofps.model.CompensationPayType spot = rows.stream().filter(t -> t.getCode().equals("SPOT_AWARD")).findFirst().orElseThrow();
        assertThat(spot.getKind().name()).isEqualTo("BONUS");
        assertThat(spot.getBasis()).isEqualTo("RUPEES");
        assertThat(spot.getMinValue()).isEqualByComparingTo("1000");
        assertThat(spot.getMaxValue()).isEqualByComparingTo("10000");
        assertThat(spot.getMaxPerYear()).isEqualTo(4);
        assertThat(spot.isManual()).isTrue();
        com.ofps.model.CompensationPayType skipped = rows.stream().filter(t -> t.getCode().equals("ARREARS_SKIPPED_SALARY")).findFirst().orElseThrow();
        assertThat(skipped.getBasis()).isEqualTo("MONTHS_OF_PAY");
        assertThat(skipped.getMinValue()).isEqualByComparingTo("0.25");
        assertThat(skipped.getMaxValue()).isEqualByComparingTo("1");
        com.ofps.model.CompensationPayType raiseDifference = rows.stream().filter(t -> t.getCode().equals("ARREARS_INCREMENT")).findFirst().orElseThrow();
        assertThat(raiseDifference.isManual()).as("the arrears a raise owes are the system's, nobody asks for them").isFalse();
        assertThat(raiseDifference.getMaxPerYear()).isZero();
        // V107: a note says what the pay is for; the figures are in the table, where an Admin's change cannot contradict them
        assertThat(rows).allSatisfy(t -> assertThat(t.getNote()).isNotBlank().doesNotContainPattern("[0-9%\\u20B9]"));
    }

    // One refused statement per test: PostgreSQL ends a transaction at the first error, so a second statement in the same test would
    // fail for that reason and not for the constraint it is meant to show.
    private static final String INSERT_PAY_TYPE = "insert into compensation_pay_types "
            + "(code, kind, label, basis, min_value, max_value, max_per_year, manual, sort_order) values (?,?,?,?,?,?,?,?,?)";

    @Test
    void thePayTypeTableRefusesAKindThatIsNotARaiseABonusAnAllowanceOrArrears() {
        assertThatThrownBy(() -> jdbc.update(INSERT_PAY_TYPE, "X1", "PRIZE", "x", "RUPEES", 0, 1, 1, true, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void thePayTypeTableRefusesABasisThatIsNotRupeesAShareOfCtcOrMonthsOfPay() {
        assertThatThrownBy(() -> jdbc.update(INSERT_PAY_TYPE, "X2", "BONUS", "x", "DOLLARS", 0, 1, 1, true, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void thePayTypeTableRefusesAMostBelowTheLeast() {
        assertThatThrownBy(() -> jdbc.update(INSERT_PAY_TYPE, "X3", "BONUS", "x", "RUPEES", 5, 1, 1, true, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void thePayTypeTableRefusesMoreThanTwelveTimesAYear() {
        assertThatThrownBy(() -> jdbc.update(INSERT_PAY_TYPE, "X4", "BONUS", "x", "RUPEES", 0, 1, 13, true, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void thePayTypeTableRefusesASecondPayTypeWithAnExistingCode() {
        assertThatThrownBy(() -> jdbc.update(INSERT_PAY_TYPE, "SPOT_AWARD", "BONUS", "x", "RUPEES", 0, 1, 1, true, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aRequestKeepsItsPayTypeAndTheMonthsItIsAbout() {
        CompensationRequest skippedSalary = adjustment("EMP-T", Kind.ARREARS, "5000");
        skippedSalary.setPayType("ARREARS_SKIPPED_SALARY");
        skippedSalary.setRelatesFrom(LocalDate.of(2026, 5, 21));
        skippedSalary.setRelatesTo(LocalDate.of(2026, 5, 21));
        requests.saveAndFlush(skippedSalary);
        CompensationRequest plain = adjustment("EMP-T", Kind.BONUS, "1000");
        requests.saveAndFlush(plain);

        CompensationRequest back = requests.findById(skippedSalary.getId()).orElseThrow();
        assertThat(back.getPayType()).isEqualTo("ARREARS_SKIPPED_SALARY");
        assertThat(back.getRelatesFrom()).isEqualTo(LocalDate.of(2026, 5, 21));
        assertThat(back.getRelatesTo()).isEqualTo(LocalDate.of(2026, 5, 21));
        CompensationRequest plainBack = requests.findById(plain.getId()).orElseThrow();
        assertThat(plainBack.getRelatesFrom()).isNull();
    }

    @Test
    void theYearlyCountReadsOneEmployeesOnePayTypeInOneFinancialYear_fromInclusiveToExclusive_andSkipsSoftDeletedRows() {
        LocalDate yearStart = LocalDate.of(2026, 3, 21);          // the cycle that opens APR 2026 pay: the first of 2026-27
        LocalDate nextYear = LocalDate.of(2027, 3, 21);
        CompensationRequest first = spot("EMP-Y", yearStart, Status.APPROVED);
        CompensationRequest later = spot("EMP-Y", SEP_CYCLE, Status.APPLIED);
        spot("EMP-Y", nextYear, Status.APPROVED);                                   // the next year's first cycle: not in this one
        spot("EMP-Y", yearStart.minusMonths(1), Status.APPROVED);                   // the year before
        spot("EMP-Y", SEP_CYCLE, Status.PENDING);                                   // not in the statuses asked for below
        spot("EMP-OTHER", SEP_CYCLE, Status.APPROVED);                              // someone else
        CompensationRequest otherType = spot("EMP-Y", SEP_CYCLE, Status.APPROVED);
        otherType.setPayType("REFERRAL_BONUS");
        requests.saveAndFlush(otherType);
        CompensationRequest deleted = spot("EMP-Y", SEP_CYCLE, Status.APPROVED);
        deleted.setDeletedAt(LocalDateTime.now());
        requests.saveAndFlush(deleted);

        assertThat(requests.findInWindowByPayType("EMP-Y", "SPOT_AWARD", java.util.List.of(Status.APPROVED, Status.APPLIED), yearStart, nextYear))
                .extracting(CompensationRequest::getId).containsExactly(first.getId(), later.getId());
        assertThat(requests.findInWindowByPayType("EMP-Y", "SPOT_AWARD", java.util.List.of(Status.PENDING), yearStart, nextYear)).hasSize(1);
    }

    private CompensationRequest spot(String employeeId, LocalDate cycle, Status status) {
        CompensationRequest r = adjustment(employeeId, Kind.BONUS, "1000");
        r.setPayType("SPOT_AWARD");
        r.setEffectiveFrom(cycle);
        r.setStatus(status);
        return requests.saveAndFlush(r);
    }

    @Test
    void theSettingsRowLoadsAndKeepsOnlyTheLastChangeOfThePayStructure() {
        settingsRepository.findAll();                                  // every mapped column must exist: ddl-auto is none in production
        java.util.List<String> columns = jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'company_settings'", String.class);

        assertThat(columns).contains("compensation_policy_changed_by", "compensation_policy_changed_at", "compensation_policy_change_reason");
        assertThat(columns).as("V106 dropped the approval amount and the two global yearly limits: every request goes to HR now")
                .doesNotContain("compensation_approval_threshold", "compensation_max_bonuses_per_year", "compensation_max_raises_per_year");
    }

    @Autowired private com.ofps.repository.PayrollRunRepository runs;
    @Autowired private com.ofps.repository.PayrollApprovalRepository approvals;
    @Autowired private com.ofps.repository.PayrollApprovalSignOffRepository signOffs;

    @Test
    void aManagersSignOffIsStoredOncePerApprovalAndGoesWithIt() {
        PayrollRun run = new PayrollRun();
        run.setId(java.util.UUID.randomUUID());
        run.setPeriodLabel("SEP 2026");
        run.setMonth("September");
        run.setYear(2026);
        run.setCycleStart(SEP_CYCLE);
        run.setCycleEnd(LocalDate.of(2026, 9, 20));
        run.setPayDate(LocalDate.of(2026, 9, 30));
        run = runs.saveAndFlush(run);

        com.ofps.model.PayrollApproval approval = new com.ofps.model.PayrollApproval();
        approval.setRunId(run.getId());
        approval.setDepartmentName("Engineering");
        approval = approvals.saveAndFlush(approval);
        java.util.UUID approvalId = approval.getId();

        signOffs.saveAndFlush(new com.ofps.model.PayrollApprovalSignOff(
                approvalId, "manager@oryfolks.com", "manager@oryfolks.com", LocalDateTime.now()));
        assertThat(signOffs.findByApprovalId(approvalId)).singleElement()
                .satisfies(s -> assertThat(s.getManagerEmail()).isEqualTo("manager@oryfolks.com"));

        approvals.delete(approval);
        approvals.flush();
        assertThat(jdbc.queryForObject("select count(*) from payroll_approval_signoffs where approval_id = ?",
                Integer.class, approvalId)).as("a reset or deleted run takes its sign-offs with it").isZero();
    }

    @Test
    void aRunKeepsTheDateAndReferenceItWasPaidWith_V111() {
        PayrollRun run = new PayrollRun();
        run.setPeriodLabel("MAR 2031");
        run.setMonth("March");
        run.setYear(2031);
        run.setCycleStart(LocalDate.of(2031, 2, 21));
        run.setCycleEnd(LocalDate.of(2031, 3, 20));
        run.setPayDate(LocalDate.of(2031, 3, 31));
        run.setPaymentDate(LocalDate.of(2031, 3, 31));
        run.setPaymentReference("UTR-2031/0331");
        run = runs.saveAndFlush(run);

        assertThat(jdbc.queryForObject("select payment_reference from payroll_runs where id = ?", String.class, run.getId()))
                .isEqualTo("UTR-2031/0331");
        assertThat(jdbc.queryForObject("select payment_date from payroll_runs where id = ?", java.sql.Date.class, run.getId()).toLocalDate())
                .isEqualTo(LocalDate.of(2031, 3, 31));
        // runs paid before V111 have neither, which is allowed
        PayrollRun older = new PayrollRun();
        older.setPeriodLabel("FEB 2031");
        older.setMonth("February");
        older.setYear(2031);
        older.setCycleStart(LocalDate.of(2031, 1, 21));
        older.setCycleEnd(LocalDate.of(2031, 2, 20));
        older.setPayDate(LocalDate.of(2031, 2, 28));
        older = runs.saveAndFlush(older);
        assertThat(runs.findById(older.getId())).get().satisfies(r -> {
            assertThat(r.getPaymentDate()).isNull();
            assertThat(r.getPaymentReference()).isNull();
        });
    }

    @Test
    void internshipAndProbationMonthsAreOnTheTables_V112() {
        java.util.List<String> employeeColumns = jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'employees' "
                        + "and column_name in ('internship_months', 'internship_end_date', 'probation_months')", String.class);
        assertThat(employeeColumns).containsExactlyInAnyOrder("internship_months", "internship_end_date", "probation_months");

        java.util.List<String> requestColumns = jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'compensation_requests' "
                        + "and column_name in ('probation_months', 'old_status', 'old_probation_end_date', 'old_probation_months')", String.class);
        assertThat(requestColumns).containsExactlyInAnyOrder("probation_months", "old_status", "old_probation_end_date", "old_probation_months");
    }

    @Test
    void theRequestsOfBeforeThePayTypesGotTheTypeThatFitsTheirKind_ifAnyExist() {
        // V106's backfill: no row may be left without a pay type
        Integer without = jdbc.queryForObject("select count(*) from compensation_requests where pay_type is null", Integer.class);
        assertThat(without).isZero();
    }

    /** V113 and V114, outside a transaction as the application uses them: PostgreSQL aborts a whole transaction on a
     *  duplicate key, and the stores lean on that very error. The rows are removed again. */
    @Test
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void endedSignInsAndJobClaimsOnTheRealTables_V113_V114() {
        com.ofps.security.TokenRevocationStore store = new com.ofps.security.TokenRevocationStore(jdbc);
        com.ofps.service.ScheduledJobClaims claims = new com.ofps.service.ScheduledJobClaims(jdbc);
        try {
            store.saveRevokedToken("it-jti", 5_000);
            store.saveRevokedToken("it-jti", 5_000);                      // cookie and header: the same token twice
            store.saveCutoff("it-user", 7_000);
            store.saveCutoff("it-user", 9_000);
            store.saveCutoff("it-user", 8_000);                           // never moves back
            assertThat(store.find("it-jti", "it-user"))
                    .isEqualTo(new com.ofps.security.TokenRevocationStore.Ended(5_000L, 9_000L));
            assertThat(store.find("unknown", null))
                    .isEqualTo(new com.ofps.security.TokenRevocationStore.Ended(null, null));
            assertThat(store.find(null, "it-user"))
                    .isEqualTo(new com.ofps.security.TokenRevocationStore.Ended(null, 9_000L));
            assertThat(store.deleteExpiredTokens(5_000)).isEqualTo(1);

            assertThat(claims.claim("it-job:2031-01")).isTrue();
            assertThat(claims.claim("it-job:2031-01")).isFalse();
        } finally {
            jdbc.update("delete from revoked_tokens where jti = 'it-jti'");
            jdbc.update("delete from session_cutoffs where username = 'it-user'");
            jdbc.update("delete from scheduled_job_claims where job_key like 'it-job:%'");
        }
    }

    /** Guesses at an emailed code sent at the same moment: the database hands out its five tries one at a time. Outside a
     *  transaction, so that the threads see the row and one another, as requests do. The row is removed again. */
    @Test
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void guessesSentAtOnceGetFiveTriesAtACodeAndNoMore() throws Exception {
        String address = "it-otp@oryfolks.com";
        com.ofps.model.OtpToken row = new com.ofps.model.OtpToken();
        row.setEmail(address);
        row.setOtp("123456");
        row.setCreatedAt(LocalDateTime.now());
        row.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        Long id = otpTokens.save(row).getId();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            java.util.List<java.util.concurrent.Callable<Integer>> guesses =
                    java.util.Collections.nCopies(40, () -> otpTokens.takeAttempt(id, 5));
            int triesGiven = 0;
            for (java.util.concurrent.Future<Integer> given : pool.invokeAll(guesses)) triesGiven += given.get();

            assertThat(triesGiven).isEqualTo(5);
            assertThat(otpTokens.findById(id).orElseThrow().getFailedAttempts()).isEqualTo(5);
            assertThat(otpTokens.countByEmailAndCreatedAtAfter(address, LocalDateTime.now().minusHours(24))).isEqualTo(1);
            assertThat(otpTokens.countByEmailAndCreatedAtAfter(address, LocalDateTime.now().plusMinutes(1))).isZero();
        } finally {
            pool.shutdownNow();
            jdbc.update("delete from otp_tokens where email = ?", address);
        }
    }

    /** Sign-in tries sent at the same moment to two instances, on the real table (V101): no more than five get through,
     *  only those stay saved, and a try handed back is taken out by its own row. Outside a transaction, as requests are. */
    @Test
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void signInTriesSentAtOnceAreCappedOnTheRealTable() throws Exception {
        com.ofps.security.LoginRateLimiter first = new com.ofps.security.LoginRateLimiter();
        com.ofps.security.LoginRateLimiter second = new com.ofps.security.LoginRateLimiter();
        first.setStore(loginAttempts);
        second.setStore(loginAttempts);
        String saved = "select count(*) from login_attempts where attempt_key = ?";
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(16);
        try {
            for (int round = 0; round < 5; round++) {
                String user = "it-burst" + round;
                java.util.List<java.util.concurrent.Callable<Boolean>> tries = new java.util.ArrayList<>();
                for (int i = 0; i < 60; i++) {
                    com.ofps.security.LoginRateLimiter taking = i % 2 == 0 ? first : second;
                    tries.add(() -> taking.tryAttempt("1.2.3.4", user).isPresent());
                }
                int passed = 0;
                for (java.util.concurrent.Future<Boolean> one : pool.invokeAll(tries)) passed += one.get() ? 1 : 0;

                assertThat(passed).as("let through, round " + round).isLessThanOrEqualTo(5);
                assertThat(jdbc.queryForObject(saved, Integer.class, "1.2.3.4|" + user)).isEqualTo(passed);
            }

            com.ofps.security.LoginRateLimiter.Attempt one = first.tryAttempt("1.2.3.4", "it-single").orElseThrow();
            second.tryAttempt("1.2.3.4", "it-single").orElseThrow();
            first.release(one);
            assertThat(jdbc.queryForObject(saved, Integer.class, "1.2.3.4|it-single")).isEqualTo(1);
        } finally {
            pool.shutdownNow();
            jdbc.update("delete from login_attempts where attempt_key like '1.2.3.4|it-%'");
        }
    }

    /** A web request already holds a database connection (open-in-view). The attempt counter must use that one: taking a
     *  second from the small pool let a burst of sign-ins hold every connection while each request waited for another. */
    @Test
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void theAttemptCounterNeedsNoSecondConnection() throws Exception {
        jakarta.persistence.EntityManager request = entityManagers.createEntityManager();
        org.springframework.transaction.support.TransactionSynchronizationManager.bindResource(
                entityManagers, new org.springframework.orm.jpa.EntityManagerHolder(request));   // what open-in-view does
        java.util.List<java.sql.Connection> others = new java.util.ArrayList<>();
        String key = "1.2.3.4|it-one-connection";
        try {
            otpTokens.count();                                     // the request takes its connection, and keeps it
            int poolSize = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class).getMaximumPoolSize();
            for (int i = 1; i < poolSize; i++) others.add(dataSource.getConnection());      // other requests take the rest

            Long id = loginAttempts.insert(key, System.currentTimeMillis());

            assertThat(loginAttempts.countSince(key, 0)).isEqualTo(1);
            try (java.sql.PreparedStatement seen = others.get(0).prepareStatement(
                    "select count(*) from login_attempts where attempt_key = ?")) {
                seen.setString(1, key);
                try (java.sql.ResultSet rows = seen.executeQuery()) {
                    rows.next();
                    assertThat(rows.getInt(1)).as("committed: another connection sees it").isEqualTo(1);
                }
            }
            loginAttempts.delete(id);
            assertThat(loginAttempts.countSince(key, 0)).isZero();
        } finally {
            for (java.sql.Connection other : others) other.close();
            org.springframework.transaction.support.TransactionSynchronizationManager.unbindResource(entityManagers);
            request.close();
            jdbc.update("delete from login_attempts where attempt_key = ?", key);
        }
    }

    @Test
    void aDueMailIsClaimedByOneSweepOnly() {
        com.ofps.model.EmailOutbox row = new com.ofps.model.EmailOutbox();
        row.setMailType(com.ofps.model.EmailOutbox.MailType.RUN_APPROVED);
        row.setRecipient("projects@oryfolks.com");
        row.setSubject("claim check");
        row.setStatus(com.ofps.model.EmailOutbox.Status.FAILED);
        row.setAttempts(1);
        row.setNextAttemptAt(LocalDateTime.now().minusMinutes(1));
        row = outbox.saveAndFlush(row);

        LocalDateTime now = LocalDateTime.now();
        assertThat(outbox.claimForRetry(row.getId(), com.ofps.model.EmailOutbox.Status.FAILED, 1, now, now.plusMinutes(10))).isEqualTo(1);
        assertThat(outbox.claimForRetry(row.getId(), com.ofps.model.EmailOutbox.Status.FAILED, 1, now, now.plusMinutes(10))).isZero();
        LocalDateTime later = now.plusMinutes(11);                      // the sender died: due again once the lease passed
        assertThat(outbox.claimForRetry(row.getId(), com.ofps.model.EmailOutbox.Status.FAILED, 1, later, later.plusMinutes(10))).isEqualTo(1);
        assertThat(outbox.claimForRetry(row.getId(), com.ofps.model.EmailOutbox.Status.FAILED, 2, later.plusMinutes(11), later.plusMinutes(21)))
                .as("tried by someone else since it was read").isZero();
    }
}
