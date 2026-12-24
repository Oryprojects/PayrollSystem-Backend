package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollAdjustment.AdjustmentType;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayrollAdjustmentRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.service.CompensationRunCheck.Item;
import com.ofps.service.CompensationRunCheck.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The manager's check of a run: what HR approved for the pay month, against what the run holds. "Today" is irrelevant; the run is
 * the OCTOBER 2026 one (the cycle that opened 21-Sep). Priya earns 7,20,000 a year and has been raised to 9,00,000.
 */
class CompensationRunCheckTest {

    private static final LocalDate OCT = LocalDate.of(2026, 9, 21);
    private static final LocalDate JUL = LocalDate.of(2026, 6, 21);

    private CompensationRunCheck check;
    private CompensationRequestRepository requests;
    private PayrollRecordRepository records;
    private PayrollAdjustmentRepository adjustments;
    private PayrollRun run;
    private final Map<String, String> team = new LinkedHashMap<>(Map.of("EMP-P", "Priya", "EMP-A", "Arun"));

    private final List<CompensationRequest> forTheMonth = new ArrayList<>();
    private final List<CompensationRequest> inThisRun = new ArrayList<>();
    private final List<PayrollRecord> recordsInRun = new ArrayList<>();
    private final List<PayrollAdjustment> linesInRun = new ArrayList<>();
    private final List<CompensationRequest> sourceRaises = new ArrayList<>();

    @BeforeEach
    void setUp() {
        requests = mock(CompensationRequestRepository.class);
        records = mock(PayrollRecordRepository.class);
        adjustments = mock(PayrollAdjustmentRepository.class);
        check = new CompensationRunCheck();
        ReflectionTestUtils.setField(check, "requests", requests);
        ReflectionTestUtils.setField(check, "records", records);
        ReflectionTestUtils.setField(check, "adjustments", adjustments);
        ReflectionTestUtils.setField(check, "structure",
                PayStructureFixture.structure(mock(CompanySettingsRepository.class), mock(AuditLogService.class)));

        run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setCycleStart(OCT);
        run.setPeriodLabel("OCT 2026");
        run.setStatus(PayrollRunStatus.MANAGER_REVIEW);

        when(requests.findByEmployeeIdInAndEffectiveFromAndStatusInAndDeletedAtIsNull(any(), eq(OCT), any())).thenAnswer(i -> List.copyOf(forTheMonth));
        when(requests.findByAppliedRunIdAndStatusAndDeletedAtIsNull(any(), eq(Status.APPLIED))).thenAnswer(i -> List.copyOf(inThisRun));
        when(requests.findAllById(any())).thenAnswer(i -> List.copyOf(sourceRaises));
        when(records.findByRunId(any())).thenAnswer(i -> List.copyOf(recordsInRun));
        when(adjustments.findByRunId(any())).thenAnswer(i -> List.copyOf(linesInRun));
    }

    // ── fixtures ────────────────────────────────────────────────────────────────────────────────────

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    /** A payment HR approved for OCT 2026 pay that is still waiting in the queue. */
    private CompensationRequest queued(long id, String employeeId, Kind kind, String payType, String amount) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(kind);
        r.setPayType(payType);
        r.setEmployeeId(employeeId);
        r.setEmployeeName(team.get(employeeId));
        r.setAmount(d(amount));
        r.setEffectiveFrom(OCT);
        r.setStatus(Status.APPROVED);
        forTheMonth.add(r);
        return r;
    }

    /** A payment that is in this run as a line of the given amount and type. */
    private CompensationRequest inRun(long id, String employeeId, Kind kind, String payType, String approved, AdjustmentType lineType, String lineAmount) {
        CompensationRequest r = queued(id, employeeId, kind, payType, approved);
        PayrollAdjustment line = line(500 + id, employeeId, lineType, lineAmount);
        r.setStatus(Status.APPLIED);
        r.setAppliedRunId(run.getId());
        r.setAppliedAdjustmentId(line.getId());
        inThisRun.add(r);
        return r;
    }

    private PayrollAdjustment line(long id, String employeeId, AdjustmentType type, String amount) {
        PayrollAdjustment l = new PayrollAdjustment();
        l.setId(id);
        l.setRunId(run.getId());
        l.setEmployeeId(employeeId);
        l.setType(type);
        l.setAmount(d(amount));
        l.setReason("some reason (request #" + (id - 500) + ")");
        linesInRun.add(l);
        return l;
    }

    /** Priya's record: a full-month gross, and what was added on top. */
    private PayrollRecord record(String employeeId, String monthlyGross, String bonus, String allowance, String arrears) {
        PayrollRecord r = new PayrollRecord();
        r.setRunId(run.getId());
        r.setEmployeeId(employeeId);
        r.setBonus(d(bonus));
        r.setPerformanceAllowance(d(allowance));
        r.setArrears(d(arrears));
        r.setGrossEarnings(d(monthlyGross).add(d(bonus)).add(d(allowance)).add(d(arrears)));
        recordsInRun.add(r);
        return r;
    }

    private CompensationRequest raise(long id, String employeeId, LocalDate from, String oldCtc, String newCtc, Status status) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(Kind.INCREMENT);
        r.setEmployeeId(employeeId);
        r.setEmployeeName(team.get(employeeId));
        r.setOldAnnualCtc(d(oldCtc));
        r.setNewAnnualCtc(d(newCtc));
        r.setEffectiveFrom(from);
        r.setStatus(status);
        return r;
    }

    private List<Item> items() {
        return check.check(run, team).items();
    }

    private Item only(long requestId) {
        return items().stream().filter(i -> Long.valueOf(requestId).equals(i.requestId())).findFirst().orElseThrow();
    }

    // ═══ a raise in the month someone joined ════════════════════════════════════════════════════

    /** Priya joined on 01-Oct; the OCT record holds 20 of 30 days of the monthly gross it was worked out on. */
    private void raiseInHerJoiningMonth(String fullMonthGross) {
        run.setCycleEnd(LocalDate.of(2026, 10, 20));
        forTheMonth.add(raise(30, "EMP-P", OCT, "720000", "900000", Status.APPROVED));
        PayrollRecord rec = record("EMP-P", "50000", "0", "0", "0");
        rec.setFullMonthGross(fullMonthGross == null ? null : d(fullMonthGross));

        com.ofps.model.Employee priya = new com.ofps.model.Employee();
        priya.setEmployeeId("EMP-P");
        priya.setSalary(d("75000"));
        priya.setAnnualCtc(d("900000"));
        priya.setJoinDate(LocalDate.of(2026, 10, 1));
        com.ofps.repository.EmployeeRepository employees = mock(com.ofps.repository.EmployeeRepository.class);
        when(employees.findByEmployeeId("EMP-P")).thenReturn(java.util.Optional.of(priya));
        ReflectionTestUtils.setField(check, "employeeRepository", employees);
    }

    @Test
    @DisplayName("a raise in a joining month MATCHES when the run was computed on the new pay, though only part of it is earned")
    void aRaiseInAJoiningMonthMatches() {
        raiseInHerJoiningMonth("75000");

        assertThat(only(30).result()).isEqualTo(Result.MATCHES);
        assertThat(only(30).applied()).isEqualByComparingTo("900000");
    }

    @Test
    @DisplayName("a joining month without the full-month figure is not compared with a made-up CTC")
    void anOldJoiningMonthIsNotCompared() {
        raiseInHerJoiningMonth(null);

        assertThat(only(30).result()).isEqualTo(Result.DIFFERENT);
        assertThat(only(30).applied()).isNull();
        assertThat(only(30).note()).contains("part of the month");
    }

    // ═══ payments ═══════════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("a payment HR approved that is in the run exactly as approved MATCHES, and is named by its pay type")
    void aPaymentInTheRunAsApproved() {
        inRun(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000", AdjustmentType.BONUS, "5000");
        record("EMP-P", "75000", "5000", "0", "0");

        Item i = only(10);

        assertThat(i.result()).isEqualTo(Result.MATCHES);
        assertThat(i.what()).isEqualTo("Spot award (recognition)");
        assertThat(i.expected()).isEqualByComparingTo("5000");
        assertThat(i.applied()).isEqualByComparingTo("5000");
        assertThat(i.employeeName()).isEqualTo("Priya");
    }

    @Test
    @DisplayName("a line of another amount is DIFFERENT, and the note says both figures")
    void anotherAmount() {
        inRun(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000", AdjustmentType.BONUS, "4500");
        record("EMP-P", "75000", "4500", "0", "0");

        Item i = only(10);

        assertThat(i.result()).isEqualTo(Result.DIFFERENT);
        assertThat(i.note()).isEqualTo("HR approved ₹5,000 and the run holds ₹4,500.");
        assertThat(i.applied()).isEqualByComparingTo("4500");
    }

    @Test
    @DisplayName("a bonus that went into the run as an allowance is DIFFERENT, even for the same amount")
    void anotherType() {
        inRun(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000", AdjustmentType.INCENTIVE, "5000");
        record("EMP-P", "75000", "0", "5000", "0");

        Item i = only(10);

        assertThat(i.result()).isEqualTo(Result.DIFFERENT);
        assertThat(i.note()).isEqualTo("The run has it as performance allowance, not bonus.");
    }

    @Test
    @DisplayName("a payment marked as in the run whose line is gone is MISSING: it will not be paid")
    void theLineIsGone() {
        CompensationRequest r = inRun(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000", AdjustmentType.BONUS, "5000");
        linesInRun.clear();
        record("EMP-P", "75000", "0", "0", "0");

        Item i = only(r.getId());

        assertThat(i.result()).isEqualTo(Result.MISSING);
        assertThat(i.applied()).isNull();
        assertThat(i.note()).contains("not in this run any more");
    }

    @Test
    @DisplayName("an approved payment still in the queue once the run is computed is MISSING; before it is computed it is not yet in, which is fine")
    void stillInTheQueue() {
        queued(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000");
        record("EMP-P", "75000", "0", "0", "0");

        assertThat(only(10).result()).isEqualTo(Result.MISSING);
        assertThat(only(10).note()).isEqualTo("HR approved it for this pay month, but it is not in this run.");

        for (PayrollRunStatus early : List.of(PayrollRunStatus.DRAFT, PayrollRunStatus.ATTENDANCE_REVIEW, PayrollRunStatus.ATTENDANCE_LOCKED, PayrollRunStatus.PROCESSING)) {
            run.setStatus(early);
            assertThat(only(10).result()).as(early.name()).isEqualTo(Result.NOT_YET);
        }
        for (PayrollRunStatus later : List.of(PayrollRunStatus.COMPUTED, PayrollRunStatus.MANAGER_REVIEW, PayrollRunStatus.APPROVED, PayrollRunStatus.PAID)) {
            run.setStatus(later);
            assertThat(only(10).result()).as(later.name()).isEqualTo(Result.MISSING);
        }
    }

    @Test
    @DisplayName("a person who is not in the run at all is told so, not blamed on the payment")
    void notInTheRun() {
        queued(10, "EMP-A", Kind.PERFORMANCE_ALLOWANCE, "QUARTERLY_PERFORMANCE_ALLOWANCE", "3000");       // Arun has no record in the run

        assertThat(only(10).result()).isEqualTo(Result.MISSING);
        assertThat(only(10).note()).isEqualTo("The person is not in this run, so it was not taken.");
    }

    @Test
    @DisplayName("a payment that went into another run of the same month is not this run's business")
    void aPaymentInAnotherRun() {
        CompensationRequest r = queued(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000");
        r.setStatus(Status.APPLIED);
        r.setAppliedRunId(UUID.randomUUID());
        r.setAppliedAdjustmentId(999L);

        assertThat(items()).isEmpty();
    }

    @Test
    @DisplayName("an arrears payment a raise queued is checked like any other payment, under its own name")
    void arrearsFromARaise() {
        CompensationRequest a = inRun(11, "EMP-P", Kind.ARREARS, "ARREARS_INCREMENT", "29032", AdjustmentType.ARREARS, "29032");
        a.setSource(CompensationRequest.SOURCE_INCREMENT);
        record("EMP-P", "75000", "0", "0", "29032");

        Item i = only(11);

        assertThat(i.result()).isEqualTo(Result.MATCHES);
        assertThat(i.what()).isEqualTo("Arrears: raise difference for past months");
    }

    // ═══ raises ═════════════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("a raise that kept its Monthly Gross (since 2026-12-01) is checked on the gross, to the rupee, against the gross the run paid on")
    void aRaiseCheckedOnItsGross() {
        CompensationRequest r = raise(20, "EMP-P", OCT, "720000", "900000", Status.APPROVED);
        r.setOldMonthlyGross(d("57200"));
        r.setNewMonthlyGross(d("72200"));                            // 9,00,000 under the CTC rule: 72,200 + 1,800 PF + 1,000
        forTheMonth.add(r);
        record("EMP-P", "72200", "0", "0", "0").setFullMonthGross(d("72200"));

        Item i = only(20);
        assertThat(i.result()).isEqualTo(Result.MATCHES);
        assertThat(i.note()).isEqualTo("The run pays on ₹9,00,000 a year (₹72,200 a month), as approved.");

        recordsInRun.clear();
        record("EMP-P", "57200", "0", "0", "0").setFullMonthGross(d("57200"));   // still on the old pay
        Item old = only(20);
        assertThat(old.result()).isEqualTo(Result.DIFFERENT);
        assertThat(old.note()).isEqualTo("HR approved ₹9,00,000 a year (₹72,200 a month), but the run pays on ₹57,200 a month. Ask HR to recalculate.");
    }

    @Test
    @DisplayName("a raise that starts in this month: the run paying on the approved CTC MATCHES")
    void aRaiseAppliedCorrectly() {
        forTheMonth.add(raise(20, "EMP-P", OCT, "720000", "900000", Status.APPROVED));
        record("EMP-P", "75000", "0", "0", "0");

        Item i = only(20);

        assertThat(i.result()).isEqualTo(Result.MATCHES);
        assertThat(i.kind()).isEqualTo("INCREMENT");
        assertThat(i.expected()).isEqualByComparingTo("900000");
        assertThat(i.applied()).isEqualByComparingTo("900000");
        assertThat(i.note()).isEqualTo("The run pays on ₹9,00,000 a year, as approved.");
    }

    @Test
    @DisplayName("what a bonus, allowance or arrears adds to the gross is taken out before the pay is read, so it does not look like a bigger raise")
    void paymentsDoNotLookLikeARaise() {
        forTheMonth.add(raise(20, "EMP-P", OCT, "720000", "900000", Status.APPROVED));
        record("EMP-P", "75000", "20000", "5000", "29032");

        assertThat(only(20).result()).isEqualTo(Result.MATCHES);
    }

    @Test
    @DisplayName("a raise the run did not pay on is DIFFERENT, and the note says the annual and monthly figures of both")
    void aRaiseNotApplied() {
        forTheMonth.add(raise(20, "EMP-P", OCT, "720000", "900000", Status.APPROVED));
        record("EMP-P", "60000", "0", "0", "0");                      // still on the old pay

        Item i = only(20);

        assertThat(i.result()).isEqualTo(Result.DIFFERENT);
        assertThat(i.applied()).isEqualByComparingTo("720000");
        assertThat(i.note()).isEqualTo("HR approved ₹9,00,000 a year (₹75,000 a month), but the run pays on ₹7,20,000 a year (₹60,000 a month).");
    }

    @Test
    @DisplayName("paise in a month's figure are not another CTC: 12 x 83,333.33 is the 10,00,000 that was approved")
    void roundingIsNotADifference() {
        forTheMonth.add(raise(20, "EMP-P", OCT, "900000", "1000000", Status.APPROVED));
        record("EMP-P", "83333.33", "0", "0", "0");

        assertThat(only(20).result()).isEqualTo(Result.MATCHES);
    }

    @Test
    @DisplayName("a run paid on a one-run CTC override is DIFFERENT whatever the figures: it is not paying the approved CTC")
    void aOneRunOverride() {
        forTheMonth.add(raise(20, "EMP-P", OCT, "720000", "900000", Status.APPROVED));
        record("EMP-P", "75000", "0", "0", "0").setCtcOverrideMonthly(d("75000"));

        assertThat(only(20).result()).isEqualTo(Result.DIFFERENT);
        assertThat(only(20).note()).contains("one-run CTC override");
    }

    @Test
    @DisplayName("a raise for someone with no record in the run is MISSING once computed, and not yet before")
    void aRaiseForSomeoneNotInTheRun() {
        forTheMonth.add(raise(20, "EMP-A", OCT, "600000", "660000", Status.APPROVED));

        assertThat(only(20).result()).isEqualTo(Result.MISSING);
        run.setStatus(PayrollRunStatus.DRAFT);
        assertThat(only(20).result()).isEqualTo(Result.NOT_YET);
    }

    @Test
    @DisplayName("a raise from an earlier month whose arrears are paid in this one is checked too, found through the arrears")
    void aBackDatedRaiseIsFoundThroughItsArrears() {
        CompensationRequest raise = raise(20, "EMP-P", JUL, "720000", "900000", Status.APPROVED);
        sourceRaises.add(raise);
        CompensationRequest arrears = inRun(21, "EMP-P", Kind.ARREARS, "ARREARS_INCREMENT", "29032", AdjustmentType.ARREARS, "29032");
        arrears.setSource(CompensationRequest.SOURCE_INCREMENT);
        arrears.setSourceRequestId(20L);
        record("EMP-P", "75000", "0", "0", "29032");

        assertThat(only(20).result()).isEqualTo(Result.MATCHES);
        assertThat(only(21).result()).isEqualTo(Result.MATCHES);
    }

    @Test
    @DisplayName("with two raises relevant to the month, the later one is the pay the run should be on")
    void theLaterRaiseWins() {
        CompensationRequest earlier = raise(20, "EMP-P", JUL, "720000", "800000", Status.APPROVED);
        CompensationRequest later = raise(22, "EMP-P", OCT, "800000", "900000", Status.APPROVED);
        sourceRaises.add(earlier);
        forTheMonth.add(later);
        CompensationRequest arrears = inRun(21, "EMP-P", Kind.ARREARS, "ARREARS_INCREMENT", "10000", AdjustmentType.ARREARS, "10000");
        arrears.setSource(CompensationRequest.SOURCE_INCREMENT);
        arrears.setSourceRequestId(20L);
        record("EMP-P", "75000", "0", "0", "10000");

        List<Item> raises = items().stream().filter(i -> "INCREMENT".equals(i.kind())).toList();

        assertThat(raises).hasSize(1);
        assertThat(raises.get(0).requestId()).isEqualTo(22L);
        assertThat(raises.get(0).result()).isEqualTo(Result.MATCHES);
    }

    @Test
    @DisplayName("a raise that starts after this month, one already reversed, and one in another person's name are not checked")
    void raisesNotForThisMonth() {
        sourceRaises.add(raise(20, "EMP-P", LocalDate.of(2026, 10, 21), "720000", "900000", Status.APPROVED));      // starts next month
        sourceRaises.add(raise(21, "EMP-P", JUL, "720000", "900000", Status.REVOKED));
        sourceRaises.add(raise(22, "EMP-OTHER", JUL, "720000", "900000", Status.APPROVED));
        CompensationRequest arrears = inRun(23, "EMP-P", Kind.ARREARS, "ARREARS_INCREMENT", "100", AdjustmentType.ARREARS, "100");
        arrears.setSource(CompensationRequest.SOURCE_INCREMENT);
        arrears.setSourceRequestId(20L);
        record("EMP-P", "60000", "0", "0", "100");

        assertThat(items()).extracting(Item::kind).doesNotContain("INCREMENT");
    }

    // ═══ what the run holds that nothing approved accounts for ══════════════════════════════════

    @Test
    @DisplayName("a line in the run that no approved request accounts for is EXTRA, with the reason it was given")
    void anExtraLine() {
        line(700, "EMP-P", AdjustmentType.BONUS, "12000").setReason("Typed in by hand");
        record("EMP-P", "75000", "12000", "0", "0");

        Item i = items().stream().filter(x -> x.result() == Result.EXTRA).findFirst().orElseThrow();

        assertThat(i.requestId()).isNull();
        assertThat(i.what()).isEqualTo("Bonus line in the run");
        assertThat(i.applied()).isEqualByComparingTo("12000");
        assertThat(i.expected()).isNull();
        assertThat(i.employeeName()).isEqualTo("Priya");
        assertThat(i.note()).isEqualTo("In the run, but not from a request HR approved in Compensation. Reason on the line: Typed in by hand");
    }

    @Test
    @DisplayName("a line that came from a request is never EXTRA")
    void aLineFromARequest() {
        inRun(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000", AdjustmentType.BONUS, "5000");
        record("EMP-P", "75000", "5000", "0", "0");

        assertThat(items()).extracting(Item::result).doesNotContain(Result.EXTRA);
    }

    @Test
    @DisplayName("a line for someone outside the team is not shown to this manager")
    void aLineOutsideTheTeam() {
        line(700, "EMP-OTHER", AdjustmentType.BONUS, "12000");
        recordsInRun.add(recordFor("EMP-OTHER"));

        assertThat(items()).isEmpty();
    }

    private PayrollRecord recordFor(String employeeId) {
        PayrollRecord r = new PayrollRecord();
        r.setRunId(run.getId());
        r.setEmployeeId(employeeId);
        r.setBonus(d("12000"));
        r.setGrossEarnings(d("87000"));
        return r;
    }

    // ═══ each record against its own lines ══════════════════════════════════════════════════════

    @Test
    @DisplayName("a record whose bonus is not what its lines add up to is flagged: the payslip would show the wrong figure")
    void aRecordThatDoesNotAddUp() {
        inRun(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000", AdjustmentType.BONUS, "5000");
        record("EMP-P", "75000", "3000", "0", "0");                   // the lines say 5,000

        Item totals = items().stream().filter(i -> "TOTALS".equals(i.kind())).findFirst().orElseThrow();

        assertThat(totals.result()).isEqualTo(Result.DIFFERENT);
        assertThat(totals.employeeName()).isEqualTo("Priya");
        assertThat(totals.note()).isEqualTo("The record does not add up to its lines (bonus: the lines add up to ₹5,000 but the record shows ₹3,000). Ask HR to recompute the run.");
        assertThat(only(10).result()).as("the line itself is fine").isEqualTo(Result.MATCHES);
    }

    @Test
    @DisplayName("each of the three columns is checked, and several lines of one type are added up")
    void everyColumnIsChecked() {
        line(701, "EMP-P", AdjustmentType.BONUS, "1000");
        line(702, "EMP-P", AdjustmentType.BONUS, "2000");
        line(703, "EMP-P", AdjustmentType.INCENTIVE, "1500");
        line(704, "EMP-P", AdjustmentType.ARREARS, "500");
        record("EMP-P", "75000", "3000", "1500", "500");

        assertThat(items()).extracting(Item::kind).doesNotContain("TOTALS");

        recordsInRun.clear();
        record("EMP-P", "75000", "3000", "1000", "0");

        assertThat(items().stream().filter(i -> "TOTALS".equals(i.kind())).findFirst().orElseThrow().note())
                .contains("performance allowance: the lines add up to ₹1,500 but the record shows ₹1,000")
                .contains("arrears: the lines add up to ₹500 but the record shows ₹0")
                .doesNotContain("bonus:");
    }

    @Test
    @DisplayName("pay taken back on the record (arrears below zero, no line) is not 'recompute the run', which would pay it again (2026-12-11)")
    void aRecoveryOnTheRecordIsNotAMismatch() {
        record("EMP-P", "83333", "0", "0", "-81333");

        assertThat(items()).extracting(Item::kind).doesNotContain("TOTALS");

        recordsInRun.clear();
        line(705, "EMP-P", AdjustmentType.ARREARS, "500");              // a line of the same type still has to match
        record("EMP-P", "83333", "0", "0", "-81333");

        assertThat(items().stream().filter(i -> "TOTALS".equals(i.kind())).findFirst().orElseThrow().note())
                .contains("arrears: the lines add up to ₹500 but the record shows ₹-81,333");
    }

    @Test
    @DisplayName("a record with nothing added and no lines needs no mention")
    void nothingToSay() {
        record("EMP-P", "75000", "0", "0", "0");

        assertThat(items()).isEmpty();
    }

    // ═══ the whole check ════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("the counts say how many match, are not in yet, and need attention; and what needs attention is listed first")
    void countsAndOrder() {
        inRun(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000", AdjustmentType.BONUS, "5000");                 // matches
        inRun(11, "EMP-A", Kind.BONUS, "FESTIVAL_BONUS", "8000", AdjustmentType.BONUS, "7000");              // different
        queued(12, "EMP-P", Kind.PERFORMANCE_ALLOWANCE, "QUARTERLY_PERFORMANCE_ALLOWANCE", "3000");          // missing
        record("EMP-P", "75000", "5000", "0", "0");
        record("EMP-A", "50000", "7000", "0", "0");

        CompensationRunCheck.Check c = check.check(run, team);

        assertThat(c.matching()).isEqualTo(1);
        assertThat(c.needAttention()).isEqualTo(2);
        assertThat(c.notYet()).isZero();
        assertThat(c.items()).extracting(Item::result).containsExactly(Result.DIFFERENT, Result.MISSING, Result.MATCHES);
        assertThat(c.period()).isEqualTo("OCT 2026");
        assertThat(c.runStatus()).isEqualTo(PayrollRunStatus.MANAGER_REVIEW);
        assertThat(c.runId()).isEqualTo(run.getId());
    }

    @Test
    @DisplayName("before the run is computed everything approved is simply not in yet: nothing needs attention")
    void beforeTheRunIsComputed() {
        run.setStatus(PayrollRunStatus.ATTENDANCE_LOCKED);
        queued(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000");
        forTheMonth.add(raise(20, "EMP-P", OCT, "720000", "900000", Status.APPROVED));

        CompensationRunCheck.Check c = check.check(run, team);

        assertThat(c.notYet()).isEqualTo(2);
        assertThat(c.needAttention()).isZero();
    }

    @Test
    @DisplayName("an empty team has nothing to check, and asks the database for nothing")
    void anEmptyTeam() {
        CompensationRunCheck.Check c = check.check(run, Map.of());

        assertThat(c.items()).isEmpty();
        assertThat(c.needAttention()).isZero();
        org.mockito.Mockito.verify(requests, org.mockito.Mockito.never())
                .findByEmployeeIdInAndEffectiveFromAndStatusInAndDeletedAtIsNull(any(), any(), any());
    }

    @Test
    @DisplayName("everything approved and in the run as approved leaves nothing that needs attention")
    void everythingIsRight() {
        inRun(10, "EMP-P", Kind.BONUS, "SPOT_AWARD", "5000", AdjustmentType.BONUS, "5000");
        forTheMonth.add(raise(20, "EMP-P", OCT, "720000", "900000", Status.APPROVED));
        record("EMP-P", "75000", "5000", "0", "0");

        CompensationRunCheck.Check c = check.check(run, team);

        assertThat(c.matching()).isEqualTo(2);
        assertThat(c.needAttention()).isZero();
        assertThat(c.notYet()).isZero();
    }
}
