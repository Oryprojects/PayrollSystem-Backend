package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The first pay month calculated on a revised salary is the one Admin and the employee are shown as "salary revised". Priya's raise
 * 60,000 -> 75,000 a month starts with SEP 2026 pay (the cycle opening 21-Aug).
 */
class SalaryRevisedMarkerTest {

    private static final LocalDate JUL = LocalDate.of(2026, 6, 21);
    private static final LocalDate AUG = LocalDate.of(2026, 7, 21);
    private static final LocalDate SEP = LocalDate.of(2026, 8, 21);
    private static final LocalDate OCT = LocalDate.of(2026, 9, 21);

    private SalaryRevisedMarker marker;
    private CompensationRequestRepository requests;
    private PayrollRecordRepository records;
    private PayrollRunRepository runs;
    private final List<CompensationRequest> priyasRequests = new ArrayList<>();
    private final List<PayrollRecord> priyasRecords = new ArrayList<>();
    private final List<PayrollRun> allRuns = new ArrayList<>();

    @BeforeEach
    void setUp() {
        requests = mock(CompensationRequestRepository.class);
        records = mock(PayrollRecordRepository.class);
        runs = mock(PayrollRunRepository.class);
        marker = new SalaryRevisedMarker();
        ReflectionTestUtils.setField(marker, "requests", requests);
        ReflectionTestUtils.setField(marker, "records", records);
        ReflectionTestUtils.setField(marker, "runs", runs);
        when(requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(any())).thenAnswer(i -> List.copyOf(priyasRequests));
        when(records.findByEmployeeId("EMP-P")).thenAnswer(i -> List.copyOf(priyasRecords));
        when(runs.findAllById(any())).thenAnswer(i -> List.copyOf(allRuns));
    }

    private CompensationRequest raise(LocalDate from, Status status, LocalDateTime approvedAt) {
        CompensationRequest r = new CompensationRequest();
        r.setId(41L);
        r.setEmployeeId("EMP-P");
        r.setKind(CompensationRequest.Kind.INCREMENT);
        r.setStatus(status);
        r.setEffectiveFrom(from);
        r.setOldMonthlyGross(new BigDecimal("60000"));
        r.setNewMonthlyGross(new BigDecimal("75000"));
        r.setAppliedAt(approvedAt);
        priyasRequests.add(r);
        return r;
    }

    private void computed(LocalDate cycle, LocalDateTime when) {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setCycleStart(cycle);
        allRuns.add(run);
        PayrollRecord rec = new PayrollRecord();
        rec.setRunId(run.getId());
        rec.setEmployeeId("EMP-P");
        rec.setComputedAt(when);
        priyasRecords.add(rec);
    }

    @Test
    @DisplayName("only the first month on the new pay is marked, not the months after it")
    void onlyTheFirstMonth() {
        raise(SEP, Status.APPROVED, LocalDateTime.of(2026, 8, 10, 10, 0));
        computed(AUG, LocalDateTime.of(2026, 7, 25, 10, 0));
        computed(SEP, LocalDateTime.of(2026, 8, 25, 10, 0));
        computed(OCT, LocalDateTime.of(2026, 9, 25, 10, 0));

        Map<LocalDate, SalaryRevisedMarker.Revised> marked = marker.firstMonthsOf("EMP-P");

        assertThat(marked).containsOnlyKeys(SEP);
        SalaryRevisedMarker.Revised r = marked.get(SEP);
        assertThat(r.payMonth()).isEqualTo("SEP 2026");
        assertThat(r.oldGross()).isEqualByComparingTo("60000");
        assertThat(r.newGross()).isEqualByComparingTo("75000");
        assertThat(r.conversion()).isFalse();
    }

    @Test
    @DisplayName("a raise approved late: the months already paid on the old pay are not marked, the first month on the new pay is")
    void aLateRaiseMarksTheFirstMonthPaidOnIt() {
        raise(JUL, Status.APPROVED, LocalDateTime.of(2026, 8, 30, 10, 0));
        computed(JUL, LocalDateTime.of(2026, 6, 25, 10, 0));
        computed(AUG, LocalDateTime.of(2026, 7, 25, 10, 0));
        computed(SEP, LocalDateTime.of(2026, 9, 1, 10, 0));
        computed(OCT, LocalDateTime.of(2026, 9, 25, 10, 0));

        assertThat(marker.firstMonthsOf("EMP-P")).containsOnlyKeys(SEP);
    }

    @Test
    @DisplayName("a raise kept with CTCs only (approved before the Monthly Gross was kept): the figures come from its first payslip, "
            + "and the marker says the month it counts from and the month it is first paid in (EMP-DEMO's SEP 2026 payslip)")
    void aRaiseWithoutGrossTakesItsFiguresFromItsFirstPayslip() {
        CompensationRequest r = raise(JUL, Status.APPROVED, LocalDateTime.of(2026, 8, 30, 10, 0));
        r.setOldMonthlyGross(null);
        r.setNewMonthlyGross(null);
        r.setOldAnnualCtc(new BigDecimal("900000"));
        r.setNewAnnualCtc(new BigDecimal("1000000"));
        computed(JUL, LocalDateTime.of(2026, 6, 25, 10, 0));
        computed(SEP, LocalDateTime.of(2026, 9, 1, 10, 0));
        priyasRecords.get(1).setFullMonthGross(new BigDecimal("83333.00"));

        SalaryRevisedMarker.Revised m = marker.firstMonthsOf("EMP-P").get(SEP);

        assertThat(m.payMonth()).as("the month it counts from").isEqualTo("JUL 2026");
        assertThat(m.firstPaidIn()).as("the payslip it is shown on").isEqualTo("SEP 2026");
        assertThat(m.newGross()).isEqualByComparingTo("83333");
        assertThat(m.oldGross()).as("83,333 x 9L / 10L, to the rupee").isEqualByComparingTo("75000");
    }

    @Test
    @DisplayName("with no Monthly Gross kept and no whole-month gross on the payslip either, the figures stay unknown")
    void noFiguresAnywhere() {
        CompensationRequest r = raise(SEP, Status.APPROVED, LocalDateTime.of(2026, 8, 10, 10, 0));
        r.setOldMonthlyGross(null);
        r.setNewMonthlyGross(null);
        computed(SEP, LocalDateTime.of(2026, 8, 25, 10, 0));

        SalaryRevisedMarker.Revised m = marker.firstMonthsOf("EMP-P").get(SEP);

        assertThat(m.oldGross()).isNull();
        assertThat(m.newGross()).isNull();
        assertThat(m.firstPaidIn()).isEqualTo("SEP 2026");
    }

    @Test
    @DisplayName("a month that was calculated again after the approval is the first on the new pay")
    void aMonthCalculatedAgainAfterTheApproval() {
        raise(SEP, Status.APPROVED, LocalDateTime.of(2026, 8, 10, 10, 0));
        computed(SEP, LocalDateTime.of(2026, 8, 12, 10, 0));          // recomputed once the raise was approved

        assertThat(marker.firstMonthsOf("EMP-P")).containsOnlyKeys(SEP);
    }

    @Test
    @DisplayName("a raise that is waiting, was rejected or was reversed marks nothing")
    void onlyAnApprovedRaiseCounts() {
        for (Status s : List.of(Status.PENDING, Status.REJECTED, Status.CANCELLED, Status.REVOKED)) {
            priyasRequests.clear();
            raise(SEP, s, LocalDateTime.of(2026, 8, 10, 10, 0));
            allRuns.clear();
            priyasRecords.clear();
            computed(SEP, LocalDateTime.of(2026, 8, 25, 10, 0));

            assertThat(marker.firstMonthsOf("EMP-P")).as(s.name()).isEmpty();
        }
    }

    @Test
    @DisplayName("a payment is not a salary revision, and nobody with no raise costs a look at their records")
    void noRaiseNoLookup() {
        CompensationRequest bonus = raise(SEP, Status.APPROVED, LocalDateTime.of(2026, 8, 10, 10, 0));
        bonus.setKind(CompensationRequest.Kind.BONUS);

        assertThat(marker.firstMonthsOf("EMP-P")).isEmpty();
        verify(records, never()).findByEmployeeId("EMP-P");
    }

    @Test
    @DisplayName("an intern's move to Full-Time says so, with the old and new role")
    void aConversionNamesTheRoles() {
        CompensationRequest r = raise(SEP, Status.APPROVED, LocalDateTime.of(2026, 8, 10, 10, 0));
        r.setPayType(CompensationStructure.INTERN_CONVERSION);
        r.setOldDesignation("Intern");
        r.setNewDesignation("Software Engineer");
        computed(SEP, LocalDateTime.of(2026, 8, 25, 10, 0));

        SalaryRevisedMarker.Revised revised = marker.firstMonthsOf("EMP-P").get(SEP);

        assertThat(revised.conversion()).isTrue();
        assertThat(revised.oldDesignation()).isEqualTo("Intern");
        assertThat(revised.newDesignation()).isEqualTo("Software Engineer");
    }

    @Test
    @DisplayName("for a whole run: each person whose first revised month is this run, and nobody else")
    void forARun() {
        raise(SEP, Status.APPROVED, LocalDateTime.of(2026, 8, 10, 10, 0));
        computed(SEP, LocalDateTime.of(2026, 8, 25, 10, 0));
        computed(OCT, LocalDateTime.of(2026, 9, 25, 10, 0));
        PayrollRun sep = allRuns.get(0);
        PayrollRun oct = allRuns.get(1);

        assertThat(marker.forRun(sep, List.of("EMP-P", "EMP-A"))).containsOnlyKeys("EMP-P");
        assertThat(marker.forRun(oct, List.of("EMP-P", "EMP-A"))).isEmpty();
    }
}
