package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What a back-dated raise leaves unpaid. The worked example, by hand, is the test: Priya's CTC goes from 7,20,000 to 9,00,000 a year
 * (+25%) from the AUGUST 2026 pay. August (cycle opened 21-Jul) and September (21-Aug) are already paid; October (21-Sep) is the one
 * still open. "Today" is 18-Oct-2026.
 *
 * <pre>
 *   AUG  earned 60,000 (no LOP)                  x 25% = 15,000
 *   SEP  earned 56,129 (2 LOP days: 60,000 - 3,871)  x 25% = 14,032.25 -> 14,032
 *   total 29,032, paid with the OCTOBER pay
 * </pre>
 * Cross-check against the engine at the new CTC: September at 75,000 with the same 2 LOP days is 75,000 - 4,839 = 70,161 earned;
 * 70,161 - 56,129 = 14,032. The two agree to the rupee.
 */
class IncrementArrearsServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 18);
    private static final BigDecimal OLD = new BigDecimal("720000");
    private static final BigDecimal NEW = new BigDecimal("900000");
    private static final LocalDate AUG = LocalDate.of(2026, 7, 21);
    private static final LocalDate SEP = LocalDate.of(2026, 8, 21);
    private static final LocalDate OCT = LocalDate.of(2026, 9, 21);
    private static final LocalDate NOV = LocalDate.of(2026, 10, 21);

    private IncrementArrearsService service;
    private PayableCycles payable;
    private PayrollRecordRepository records;
    private PayrollRunRepository runs;
    private final List<PayrollRun> allRuns = new ArrayList<>();
    private final List<PayrollRecord> priyasRecords = new ArrayList<>();

    @BeforeEach
    void setUp() {
        records = mock(PayrollRecordRepository.class);
        runs = mock(PayrollRunRepository.class);
        service = new IncrementArrearsService();
        ReflectionTestUtils.setField(service, "recordRepository", records);
        ReflectionTestUtils.setField(service, "runRepository", runs);
        payable = new PayableCycles();
        ReflectionTestUtils.setField(payable, "runRepository", runs);
        ReflectionTestUtils.setField(payable, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(service, "payableCycles", payable);
        ReflectionTestUtils.setField(service, "payPeriodCalculator", new PayPeriodCalculator());
        when(records.findByEmployeeId("EMP-P")).thenReturn(priyasRecords);
        when(runs.findAll()).thenReturn(allRuns);
        when(runs.findAllById(any())).thenAnswer(i -> {
            java.util.Collection<UUID> ids = i.getArgument(0);
            return allRuns.stream().filter(r -> ids.contains(r.getId())).toList();
        });
    }

    /** A run for the cycle opening on {@code start}; when {@code earned} is given, Priya has a record in it. */
    private PayrollRun run(LocalDate start, PayrollRunStatus status, String earned) {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setCycleStart(start);
        run.setStatus(status);
        allRuns.add(run);
        if (earned != null) {
            PayrollRecord rec = new PayrollRecord();
            rec.setRunId(run.getId());
            rec.setEmployeeId("EMP-P");
            rec.setNetGrossAfterLop(new BigDecimal(earned));
            priyasRecords.add(rec);
        }
        return run;
    }

    private IncrementArrearsService.Plan plan(LocalDate effective) {
        return service.plan("EMP-P", OLD, NEW, effective, TODAY);
    }

    // ═══ a month the person joined part-way through ═════════════════════════════════════

    /** Priya joined on 01-Aug: the paid AUG record holds 20 of the cycle's 31 days of 60,000, which is 38,710. */
    private void joinedPartWayThroughAugust(String fullMonthGross) {
        PayrollRun aug = run(AUG, PayrollRunStatus.PAID, "38710");
        aug.setCycleEnd(LocalDate.of(2026, 8, 20));
        PayrollRecord rec = priyasRecords.get(priyasRecords.size() - 1);
        rec.setGrossEarnings(new BigDecimal("38710"));
        rec.setFullMonthGross(fullMonthGross == null ? null : new BigDecimal(fullMonthGross));

        Employee priya = new Employee();
        priya.setEmployeeId("EMP-P");
        priya.setSalary(new BigDecimal("60000"));
        priya.setAnnualCtc(OLD);
        priya.setJoinDate(LocalDate.of(2026, 8, 1));
        EmployeeRepository employees = mock(EmployeeRepository.class);
        when(employees.findByEmployeeId("EMP-P")).thenReturn(Optional.of(priya));
        ReflectionTestUtils.setField(service, "employeeRepository", employees);
    }

    @Test
    @DisplayName("a joining month is owed the raise on the days earned (38,710 x 25% = 9,677.50, rounded down), not read as a lower CTC")
    void aJoiningMonthIsOwedOnTheDaysEarned() {
        joinedPartWayThroughAugust("60000");

        IncrementArrearsService.CycleArrears august = plan(AUG).cycles().get(0);

        assertThat(august.arrears()).isEqualByComparingTo("9677");
        assertThat(august.paidAt()).as("paid at the CTC the raise starts from").isNull();
    }

    @Test
    @DisplayName("a joining month recorded before the full-month figure was kept is named for HR, not guessed at")
    void anOldJoiningMonthIsLeftForHr() {
        joinedPartWayThroughAugust(null);

        IncrementArrearsService.Plan plan = plan(AUG);

        assertThat(plan.cycles().get(0).arrears()).isEqualByComparingTo("0");
        assertThat(plan.cycles().get(0).skipped()).contains("part of the month").contains("by hand");
        assertThat(plan.total()).isEqualByComparingTo("0");
    }

    // ═══ the worked example ═════════════════════════════════════════════════════════════

    @Test
    @DisplayName("WORKED EXAMPLE: Aug 15,000 + Sep 14,032 = 29,032, to be paid with the October pay")
    void workedExample() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "56129");
        run(OCT, PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.Plan plan = plan(AUG);

        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::payMonth).containsExactly("AUG 2026", "SEP 2026");
        assertThat(plan.cycles().get(0).arrears()).isEqualByComparingTo("15000");
        assertThat(plan.cycles().get(1).arrears()).isEqualByComparingTo("14032");
        assertThat(plan.total()).isEqualByComparingTo("29032");
        assertThat(plan.payInCycleStart()).isEqualTo(OCT);
        assertThat(plan.isEmpty()).isFalse();
    }

    @Test
    @DisplayName("the figure agrees to the rupee with re-running September at the new CTC through the engine's own arithmetic")
    void agreesWithRunningTheMonthAtTheNewCtc() {
        BigDecimal lopOld = Money.wholeRupee(new BigDecimal("60000").multiply(BigDecimal.valueOf(2)).divide(BigDecimal.valueOf(31), Money.MC));
        BigDecimal lopNew = Money.wholeRupee(new BigDecimal("75000").multiply(BigDecimal.valueOf(2)).divide(BigDecimal.valueOf(31), Money.MC));
        BigDecimal earnedOld = new BigDecimal("60000").subtract(lopOld);                 // 56,129
        BigDecimal earnedNew = new BigDecimal("75000").subtract(lopNew);                 // 70,161

        assertThat(lopOld).isEqualByComparingTo("3871");
        assertThat(lopNew).isEqualByComparingTo("4839");
        assertThat(IncrementArrearsService.cycleArrears(earnedOld, OLD, NEW)).isEqualByComparingTo(earnedNew.subtract(earnedOld));
    }

    // ═══ which cycles count ═════════════════════════════════════════════════════════════

    @Test
    @DisplayName("APPROVED and PAYMENT_INITIATED are signed off too; COMPUTED, MANAGER_REVIEW and earlier are not (they are recomputed instead)")
    void onlySignedOffRunsOweArrears() {
        run(AUG, PayrollRunStatus.APPROVED, "60000");
        run(SEP, PayrollRunStatus.PAYMENT_INITIATED, "60000");
        run(OCT, PayrollRunStatus.MANAGER_REVIEW, "60000");
        run(NOV, PayrollRunStatus.COMPUTED, "60000");
        run(LocalDate.of(2026, 11, 21), PayrollRunStatus.DRAFT, "60000");

        assertThat(plan(AUG).cycles()).extracting(IncrementArrearsService.CycleArrears::payMonth).containsExactly("AUG 2026", "SEP 2026");
        assertThat(plan(AUG).total()).isEqualByComparingTo("30000");
    }

    @Test
    @DisplayName("cycles before the raise's first month are not owed anything")
    void earlierCyclesAreIgnored() {
        run(LocalDate.of(2026, 6, 21), PayrollRunStatus.PAID, "60000");
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");

        assertThat(plan(SEP).cycles()).extracting(IncrementArrearsService.CycleArrears::payMonth).containsExactly("SEP 2026");
        assertThat(plan(SEP).total()).isEqualByComparingTo("15000");
    }

    @Test
    @DisplayName("a raise that starts in an open cycle owes nothing: that run is recomputed on the new CTC instead")
    void nothingOwedWhenNothingIsSignedOff() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(OCT, PayrollRunStatus.COMPUTED, "60000");

        IncrementArrearsService.Plan plan = plan(OCT);

        assertThat(plan.isEmpty()).isTrue();
        assertThat(plan.cycles()).isEmpty();
    }

    @Test
    @DisplayName("a month the employee was paid on a one-run CTC override is listed but not guessed at")
    void overrideMonthsAreLeftForHr() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");
        priyasRecords.get(1).setCtcOverrideMonthly(new BigDecimal("50000"));

        IncrementArrearsService.Plan plan = plan(AUG);

        assertThat(plan.total()).isEqualByComparingTo("15000");
        assertThat(plan.cycles().get(1).skipped()).contains("one-run CTC override");
        assertThat(plan.cycles().get(1).arrears()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("an employee with no record in a signed-off run (joined later) simply has nothing for that month")
    void notOnThatPayroll() {
        run(AUG, PayrollRunStatus.PAID, null);
        run(SEP, PayrollRunStatus.PAID, "60000");

        assertThat(plan(AUG).cycles()).extracting(IncrementArrearsService.CycleArrears::payMonth).containsExactly("SEP 2026");
    }

    // ═══ the arithmetic ═════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("rounded to the whole rupee, half down, like every payslip line")
    void rounding() {
        // 56,129 x 180,000 / 720,000 = 14,032.25
        assertThat(IncrementArrearsService.cycleArrears(new BigDecimal("56129"), OLD, NEW)).isEqualByComparingTo("14032");
        // 10,002 x 0.25 = 2,500.50 -> half down = 2,500
        assertThat(IncrementArrearsService.cycleArrears(new BigDecimal("10002"), OLD, NEW)).isEqualByComparingTo("2500");
        // 10,003 x 0.25 = 2,500.75 -> 2,501
        assertThat(IncrementArrearsService.cycleArrears(new BigDecimal("10003"), OLD, NEW)).isEqualByComparingTo("2501");
    }

    // ── the mirror: what a month paid above the CTC before a raise that is being taken back ─────────────────────────────

    @Test
    @DisplayName("a month paid at the new CTC paid the share above the old one: earned x (paid - old) / paid, which is HR's figure to recover")
    void overpaidIsTheShareAboveTheOldCtc() {
        // paid at 9,00,000 (earned 60,000 after 2 LOP days of 75,000): 60,000 x 1,80,000 / 9,00,000 = 12,000
        assertThat(IncrementArrearsService.overpaid(new BigDecimal("60000"), NEW, OLD)).isEqualByComparingTo("12000");
        // and it is the arrears' mirror: the same month, as if the raise had not been paid, is owed exactly that back
        BigDecimal earnedAtOld = new BigDecimal("60000").subtract(IncrementArrearsService.overpaid(new BigDecimal("60000"), NEW, OLD));
        assertThat(IncrementArrearsService.cycleArrears(earnedAtOld, OLD, NEW)).isEqualByComparingTo("12000");
    }

    @Test
    @DisplayName("a month paid at the old CTC, or below it, paid nothing above it")
    void overpaidIsZeroAtOrBelowTheOldCtc() {
        assertThat(IncrementArrearsService.overpaid(new BigDecimal("60000"), OLD, OLD)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.overpaid(new BigDecimal("60000"), new BigDecimal("600000"), OLD)).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("the figure is rounded to the whole rupee like the arrears, and degenerate inputs are zero rather than an error")
    void overpaidRoundingAndDegenerateInputs() {
        // 10,003 x 1,80,000 / 9,00,000 = 2,000.60 -> 2,001
        assertThat(IncrementArrearsService.overpaid(new BigDecimal("10003"), NEW, OLD)).isEqualByComparingTo("2001");
        assertThat(IncrementArrearsService.overpaid(BigDecimal.ZERO, NEW, OLD)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.overpaid(null, NEW, OLD)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.overpaid(new BigDecimal("60000"), null, OLD)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.overpaid(new BigDecimal("60000"), BigDecimal.ZERO, OLD)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.overpaid(new BigDecimal("60000"), NEW, null)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.overpaid(new BigDecimal("60000"), NEW, BigDecimal.ZERO)).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("nothing earned, or no old CTC to scale from, is zero rather than an error")
    void degenerateInputs() {
        assertThat(IncrementArrearsService.cycleArrears(BigDecimal.ZERO, OLD, NEW)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.cycleArrears(null, OLD, NEW)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.cycleArrears(new BigDecimal("60000"), BigDecimal.ZERO, NEW)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.cycleArrears(new BigDecimal("60000"), null, NEW)).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("earned is the stored figure; an older record without it gets it back from the parts, leaving bonus and arrears out")
    void earnedFallback() {
        PayrollRecord stored = new PayrollRecord();
        stored.setNetGrossAfterLop(new BigDecimal("56129.00"));
        assertThat(IncrementArrearsService.earnedBeforeAdjustments(stored)).isEqualByComparingTo("56129");

        PayrollRecord old = new PayrollRecord();
        old.setGrossEarnings(new BigDecimal("67000"));          // 60,000 + bonus 5,000 + incentive 2,000
        old.setBonus(new BigDecimal("5000"));
        old.setPerformanceAllowance(new BigDecimal("2000"));
        old.setLopAmount(new BigDecimal("3871"));
        assertThat(IncrementArrearsService.earnedBeforeAdjustments(old)).isEqualByComparingTo("56129");
    }

    // ═══ a second raise over months the first one already made up ═══════════════════════

    /** Like {@link #run} for a paid month, with the full-month gross the month was paid at (a real record carries it). */
    private PayrollRun paidAt(LocalDate start, String earned, String monthlyGross) {
        PayrollRun run = run(start, PayrollRunStatus.PAID, earned);
        priyasRecords.get(priyasRecords.size() - 1).setGrossEarnings(new BigDecimal(monthlyGross));
        return run;
    }

    @Test
    @DisplayName("SECOND RAISE: months paid at 8,40,000 that a first raise already took to 9,60,000 owe the step to 10,80,000 on what they were paid, not on 9,60,000")
    void secondRaiseOverMonthsTheFirstAlreadyMadeUp() {
        paidAt(AUG, "70000", "70000");                    // paid at 8,40,000 = 70,000 a month
        paidAt(SEP, "67742", "70000");                    // one LOP day
        run(OCT, PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.Plan plan = service.plan("EMP-P", new BigDecimal("960000"), new BigDecimal("1080000"), AUG, TODAY);

        // 70,000 x 1,20,000 / 8,40,000 = 10,000 and 67,742 x 1,20,000 / 8,40,000 = 9,677.43. Dividing by 9,60,000, the CTC today,
        // gave 8,750 and 8,468: ₹2,459 short for two months.
        assertThat(plan.cycles().get(0).arrears()).isEqualByComparingTo("10000");
        assertThat(plan.cycles().get(1).arrears()).isEqualByComparingTo("9677");
        assertThat(plan.total()).isEqualByComparingTo("19677");
        assertThat(plan.cycles().get(0).paidAt()).isEqualByComparingTo("840000");
    }

    @Test
    @DisplayName("the two raises together owe what one raise straight to the final CTC would have, month for month (to the rupee)")
    void twoRaisesAddUpToOne() {
        paidAt(AUG, "70000", "70000");
        paidAt(SEP, "67742", "70000");
        BigDecimal start = new BigDecimal("840000");
        BigDecimal middle = new BigDecimal("960000");
        BigDecimal end = new BigDecimal("1080000");

        IncrementArrearsService.Plan first = service.plan("EMP-P", start, middle, AUG, TODAY);
        IncrementArrearsService.Plan second = service.plan("EMP-P", middle, end, AUG, TODAY);
        IncrementArrearsService.Plan straight = service.plan("EMP-P", start, end, AUG, TODAY);

        for (int i = 0; i < 2; i++) {
            assertThat(first.cycles().get(i).arrears().add(second.cycles().get(i).arrears()))
                    .isCloseTo(straight.cycles().get(i).arrears(), org.assertj.core.data.Offset.offset(new BigDecimal("1")));
        }
        assertThat(first.cycles().get(0).paidAt()).as("the first raise started from the CTC the month was paid at").isNull();
    }

    @Test
    @DisplayName("a month paid at the CTC the raise starts from is worked out exactly as before and says nothing about what it was paid at")
    void aMonthPaidAtTheStartingCtcIsUnchanged() {
        paidAt(AUG, "60000", "60000");                    // 7,20,000 / 12
        paidAt(SEP, "56129", "60000");

        IncrementArrearsService.Plan plan = plan(AUG);

        assertThat(plan.total()).isEqualByComparingTo("29032");
        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::paidAt).containsOnlyNulls();
    }

    @Test
    @DisplayName("twelve times a month's figure held to the paisa is not another CTC: 10,00,000 is 83,333.33 a month")
    void roundingOfTheMonthlyFigureIsNotAnotherCtc() {
        paidAt(AUG, "83333.33", "83333.33");

        IncrementArrearsService.Plan plan = service.plan("EMP-P", new BigDecimal("1000000"), new BigDecimal("1200000"), AUG, TODAY);

        assertThat(plan.cycles().get(0).paidAt()).isNull();
        assertThat(plan.cycles().get(0).arrears()).isEqualByComparingTo("16667");      // 83,333.33 x 20% = 16,666.67
    }

    @Test
    @DisplayName("a month paid at MORE than the CTC the raise starts from (it was lowered since) owes only the step above what it was paid")
    void aMonthPaidAboveTheStartingCtc() {
        // paid at 9,60,000 = 80,000 a month; the CTC was lowered to 8,40,000 afterwards; a raise to 10,80,000 starts from there
        paidAt(AUG, "80000", "80000");

        IncrementArrearsService.Plan plan = service.plan("EMP-P", new BigDecimal("840000"), new BigDecimal("1080000"), AUG, TODAY);

        assertThat(plan.cycles().get(0).arrears()).isEqualByComparingTo("10000");       // 80,000 x (10,80,000 - 9,60,000) / 9,60,000
        assertThat(plan.cycles().get(0).paidAt()).isEqualByComparingTo("960000");
    }

    @Test
    @DisplayName("cycleArrears: earned x (new - max(old, paid)) / paid, nothing when that step is not positive")
    void cycleArrearsFormula() {
        BigDecimal earned = new BigDecimal("70000");
        BigDecimal paid = new BigDecimal("840000");
        BigDecimal old = new BigDecimal("960000");
        BigDecimal next = new BigDecimal("1080000");

        assertThat(IncrementArrearsService.cycleArrears(earned, paid, old, next)).isEqualByComparingTo("10000");
        assertThat(IncrementArrearsService.cycleArrears(earned, old, old, next)).isEqualByComparingTo("8750");
        assertThat(IncrementArrearsService.cycleArrears(earned, paid, old, old)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.cycleArrears(earned, old, paid, old)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.cycleArrears(earned, null, old, next)).isEqualByComparingTo("0");
        assertThat(IncrementArrearsService.cycleArrears(earned, BigDecimal.ZERO, old, next)).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("the CTC a month was paid at is twelve times its full-month gross, leaving out bonus, allowance and arrears")
    void paidAnnualCtcFromTheRecord() {
        PayrollRecord rec = new PayrollRecord();
        rec.setGrossEarnings(new BigDecimal("102000"));                 // 80,000 + bonus 10,000 + incentive 2,000 + arrears 10,000
        rec.setBonus(new BigDecimal("10000"));
        rec.setPerformanceAllowance(new BigDecimal("2000"));
        rec.setArrears(new BigDecimal("10000"));
        assertThat(IncrementArrearsService.paidAnnualCtc(rec, null, null)).isEqualByComparingTo("960000");

        assertThat(IncrementArrearsService.paidAnnualCtc(new PayrollRecord(), null, null)).as("no gross on the record").isNull();
        PayrollRecord nothingLeft = new PayrollRecord();
        nothingLeft.setGrossEarnings(new BigDecimal("5000"));
        nothingLeft.setBonus(new BigDecimal("5000"));
        assertThat(IncrementArrearsService.paidAnnualCtc(nothingLeft, null, null)).isNull();
    }

    // ═══ months the raise reaches that nothing will be paid for ═════════════════════════

    @Test
    @DisplayName("a raise back to months OFPS never ran says so: those months are named, and the months that were run still get their arrears")
    void monthsWithNoRunAreNamed() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");
        run(OCT, PayrollRunStatus.DRAFT, null);

        // from the NOVEMBER 2025 pay (cycle opened 21-Oct-2025): no run for NOV, DEC, JAN ... JUL
        IncrementArrearsService.Plan plan = plan(LocalDate.of(2025, 10, 21));

        assertThat(plan.noRecordMonths()).containsExactly("NOV 2025", "DEC 2025", "JAN 2026", "FEB 2026", "MAR 2026", "APR 2026",
                "MAY 2026", "JUN 2026", "JUL 2026");
        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::payMonth).containsExactly("AUG 2026", "SEP 2026");
        assertThat(plan.total()).isEqualByComparingTo("30000");
    }

    @Test
    @DisplayName("when no month has a run there are no arrears at all, and every month is named")
    void noRunAtAll() {
        run(OCT, PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.Plan plan = plan(LocalDate.of(2026, 6, 21));

        assertThat(plan.cycles()).isEmpty();
        assertThat(plan.isEmpty()).isTrue();
        assertThat(plan.noRecordMonths()).containsExactly("JUL 2026", "AUG 2026", "SEP 2026");
    }

    @Test
    @DisplayName("a signed-off run that holds no record for this person (not on that payroll) is named too")
    void signedOffRunWithoutThem() {
        run(AUG, PayrollRunStatus.PAID, null);               // they were not in AUGUST's run
        run(SEP, PayrollRunStatus.PAID, "60000");

        assertThat(plan(AUG).noRecordMonths()).containsExactly("AUG 2026");
    }

    @Test
    @DisplayName("the current cycle counts too: if its run is already signed off without them, it is named")
    void theCurrentCycleIsIncluded() {
        run(SEP, PayrollRunStatus.PAID, "60000");
        run(OCT, PayrollRunStatus.APPROVED, null);           // the cycle holding 18-Oct is signed off and they are not in it

        assertThat(plan(SEP).noRecordMonths()).containsExactly("OCT 2026");
    }

    @Test
    @DisplayName("an open run (it is recomputed on the new CTC), the current cycle with no run yet, and later months are not named")
    void openAndFutureMonthsAreNotNamed() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.COMPUTED, "60000");        // a backlog run still open
        // no run for OCT (the current cycle on 18-Oct) or anything after it

        IncrementArrearsService.Plan plan = plan(AUG);

        assertThat(plan.noRecordMonths()).isEmpty();
    }

    @Test
    @DisplayName("every month covered: nothing to name")
    void everyMonthCovered() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");
        run(OCT, PayrollRunStatus.DRAFT, null);

        assertThat(plan(AUG).noRecordMonths()).isEmpty();
    }

    // ═══ where it is paid ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("paid in the first cycle that can still take it: the open current one")
    void paidInTheOpenCurrentCycle() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");
        // no run yet for the cycle holding 18-Oct (opened 21-Sep): it can still get one
        assertThat(plan(AUG).payInCycleStart()).isEqualTo(OCT);
    }

    @Test
    @DisplayName("if the current cycle is already signed off, the next one that has no run yet")
    void paidInTheNextCycleWhenTheCurrentIsSignedOff() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");
        run(OCT, PayrollRunStatus.PAID, "60000");

        assertThat(plan(AUG).payInCycleStart()).isEqualTo(NOV);
    }

    @Test
    @DisplayName("a past month that never had a run (before OFPS, or skipped) has nothing to pay into and is passed over")
    void pastMonthsWithoutARunArePassedOver() {
        // raise back-dated to January: no run exists for January-June, July and August are paid
        run(LocalDate.of(2026, 6, 21), PayrollRunStatus.PAID, "60000");
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");

        assertThat(payable.firstPayableFrom(LocalDate.of(2025, 12, 21), TODAY)).isEqualTo(OCT);
    }

    @Test
    @DisplayName("an older run left open (a backlog month) is where the arrears go, not skipped over")
    void anOpenBacklogRunTakesThem() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.DRAFT, null);             // started and never finished

        assertThat(plan(AUG).payInCycleStart()).isEqualTo(SEP);
    }

    // ═══ a month whose salary was skipped: a whole month at the new pay ════════════════════

    private IncrementArrearsService.Plan planWithSkipped(LocalDate effective, LocalDate... skipped) {
        return service.plan("EMP-P", OLD, NEW, effective, TODAY, java.util.Set.of(skipped));
    }

    @Test
    @DisplayName("the plan names the months with no payroll both as labels and as cycle starts, so a screen can offer them and the server can check them")
    void theMonthsWithNoPayrollAreOffered() {
        run(SEP, PayrollRunStatus.PAID, "60000");                  // AUG has no run at all

        IncrementArrearsService.Plan plan = plan(AUG);

        assertThat(plan.noRecordMonths()).containsExactly("AUG 2026");
        assertThat(plan.noRecordCycles()).containsExactly(AUG);
    }

    @Test
    @DisplayName("a month marked as skipped is owed a WHOLE month at the new CTC (9,00,000 / 12 = 75,000), with no loss of pay taken off, on top of the difference for the months that were paid")
    void aSkippedMonthIsOwedInFull() {
        run(SEP, PayrollRunStatus.PAID, "60000");
        run(OCT, PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.Plan plan = planWithSkipped(AUG, AUG);

        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::payMonth).containsExactly("AUG 2026", "SEP 2026");
        IncrementArrearsService.CycleArrears august = plan.cycles().get(0);
        assertThat(august.fullMonth()).isTrue();
        assertThat(august.earned()).as("shown as the whole month").isEqualByComparingTo("75000");
        assertThat(august.arrears()).isEqualByComparingTo("75000");
        IncrementArrearsService.CycleArrears september = plan.cycles().get(1);
        assertThat(september.fullMonth()).isFalse();
        assertThat(september.arrears()).as("60,000 x 25%").isEqualByComparingTo("15000");
        assertThat(plan.total()).isEqualByComparingTo("90000");
        assertThat(plan.noRecordMonths()).as("it is no longer one HR has to think about").isEmpty();
        assertThat(plan.noRecordCycles()).isEmpty();
    }

    @Test
    @DisplayName("only the months ticked are owed in full: the others with no payroll stay as they were, named, owed nothing")
    void onlyTheTickedMonthsAreOwedInFull() {
        // JUL and AUG 2026 have no payroll; SEP is paid
        run(SEP, PayrollRunStatus.PAID, "60000");
        LocalDate jul = LocalDate.of(2026, 6, 21);

        IncrementArrearsService.Plan plan = planWithSkipped(jul, AUG);

        assertThat(plan.total()).isEqualByComparingTo("90000");
        assertThat(plan.noRecordMonths()).containsExactly("JUL 2026");
        assertThat(plan.noRecordCycles()).containsExactly(jul);
    }

    @Test
    @DisplayName("a whole month is a whole month whatever the person's attendance was: a paid month's loss of pay is not borrowed for it")
    void noLossOfPayOnASkippedMonth() {
        run(SEP, PayrollRunStatus.PAID, "56129");                  // two days of LOP in the month that WAS paid

        IncrementArrearsService.Plan plan = planWithSkipped(AUG, AUG);

        assertThat(plan.cycles().get(0).arrears()).isEqualByComparingTo("75000");
        assertThat(plan.cycles().get(1).arrears()).as("the paid month keeps its LOP: 56,129 x 25%").isEqualByComparingTo("14032");
    }

    @Test
    @DisplayName("the whole month is rounded to the whole rupee like every payslip line: 10,00,001 / 12")
    void aWholeMonthIsWholeRupees() {
        IncrementArrearsService.Plan plan = service.plan("EMP-P", OLD, new BigDecimal("1000001"), AUG, TODAY, java.util.Set.of(AUG));

        assertThat(plan.cycles().get(0).arrears()).isEqualByComparingTo("83333");
    }

    @Test
    @DisplayName("a month OFPS paid cannot be marked as skipped: it is refused (400), and so is a month the raise does not reach")
    void aPaidMonthCannotBeSkipped() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");

        org.springframework.web.server.ResponseStatusException paid = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class, () -> planWithSkipped(AUG, AUG));
        assertThat(paid.getStatusCode().value()).isEqualTo(400);
        assertThat(paid.getReason()).contains("AUG 2026").contains("is not a month whose salary can be marked as skipped");

        org.springframework.web.server.ResponseStatusException before = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class, () -> planWithSkipped(SEP, LocalDate.of(2026, 6, 21)));
        assertThat(before.getReason()).contains("JUL 2026").contains("is not a month whose salary can be marked as skipped");
    }

    @Test
    @DisplayName("an open month (its run is recomputed on the new CTC) cannot be marked as skipped either")
    void anOpenMonthCannotBeSkipped() {
        run(OCT, PayrollRunStatus.DRAFT, null);

        assertThat(org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> planWithSkipped(OCT, OCT)).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("choosing no months is exactly the plan there always was")
    void noMonthsChosenChangesNothing() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "56129");

        IncrementArrearsService.Plan plain = plan(AUG);
        IncrementArrearsService.Plan withNone = planWithSkipped(AUG);

        assertThat(withNone.total()).isEqualByComparingTo(plain.total());
        assertThat(withNone.cycles()).hasSameSizeAs(plain.cycles());
        assertThat(withNone.noRecordCycles()).isEqualTo(plain.noRecordCycles());
    }

    // ═══ tax follows the year the money is received in ═════════════════════════════════════

    @Test
    @DisplayName("what is owed is split by the financial year of the month it is for; the months of an earlier year than the pay month's are the ones that may qualify for relief")
    void splitByFinancialYear() {
        // JAN, FEB and MAR 2026 pay are 2025-26; APR 2026 on is 2026-27. All paid, raise from MAR 2026, paid with OCT 2026
        run(LocalDate.of(2026, 1, 21), PayrollRunStatus.PAID, "60000");     // FEB 2026 pay: 2025-26
        run(LocalDate.of(2026, 2, 21), PayrollRunStatus.PAID, "60000");     // MAR 2026 pay: 2025-26
        run(LocalDate.of(2026, 3, 21), PayrollRunStatus.PAID, "60000");     // APR 2026 pay: 2026-27
        run(LocalDate.of(2026, 4, 21), PayrollRunStatus.PAID, "60000");     // MAY 2026 pay: 2026-27

        IncrementArrearsService.Plan plan = plan(LocalDate.of(2026, 1, 21));

        assertThat(plan.byFinancialYear()).containsOnlyKeys("2025-26", "2026-27");
        assertThat(plan.byFinancialYear().get("2025-26")).as("FEB and MAR: 2 x 15,000").isEqualByComparingTo("30000");
        assertThat(plan.byFinancialYear().get("2026-27")).as("APR and MAY: 2 x 15,000").isEqualByComparingTo("30000");
        assertThat(plan.payFinancialYear()).as("paid with the month that can take it: OCT 2026").isEqualTo("2026-27");
        assertThat(plan.earlierYearAmount()).isEqualByComparingTo("30000");
    }

    @Test
    @DisplayName("when the arrears are paid in the same financial year as the months they are for, none of it is for an earlier year")
    void sameYearHasNoEarlierYearAmount() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "60000");

        IncrementArrearsService.Plan plan = plan(AUG);

        assertThat(plan.byFinancialYear()).containsOnlyKeys("2026-27");
        assertThat(plan.earlierYearAmount()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a month that is owed nothing is not counted in any year, and a plan with nothing owed has no years")
    void noYearForNothing() {
        assertThat(plan(AUG).byFinancialYear()).isEmpty();
        assertThat(plan(AUG).earlierYearAmount()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a skipped month counts in the year it is for, like a paid one: whole months for a year before the pay month's are earlier-year too")
    void aSkippedMonthIsSplitByItsYearToo() {
        LocalDate mar = LocalDate.of(2026, 2, 21);                 // MAR 2026 pay: 2025-26, no payroll
        run(AUG, PayrollRunStatus.PAID, "60000");

        IncrementArrearsService.Plan plan = service.plan("EMP-P", OLD, NEW, mar, TODAY, java.util.Set.of(mar));

        assertThat(plan.byFinancialYear().get("2025-26")).isEqualByComparingTo("75000");
        assertThat(plan.earlierYearAmount()).isEqualByComparingTo("75000");
    }

    // ═══ which months OFPS holds a payroll record for ═══════════════════════════════════════

    @Test
    @DisplayName("the months a person has a payroll record for are those of the runs holding one for them; a run without them, and an open run without them, do not count")
    void cyclesWithRecord() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, null);                     // a run, but not on it
        run(OCT, PayrollRunStatus.DRAFT, "60000");                 // a record in a run still open is still a record

        assertThat(service.cyclesWithRecord("EMP-P")).containsExactlyInAnyOrder(AUG, OCT);
        assertThat(service.hasPayrollRecord("EMP-P", AUG)).isTrue();
        assertThat(service.hasPayrollRecord("EMP-P", SEP)).isFalse();
        assertThat(service.hasPayrollRecord("EMP-P", NOV)).isFalse();
    }

    @Test
    @DisplayName("someone with no records at all has no months, and asking is not an error")
    void noRecordsAtAll() {
        assertThat(service.cyclesWithRecord("EMP-P")).isEmpty();
        assertThat(service.hasPayrollRecord("EMP-P", AUG)).isFalse();
        assertThat(service.cyclesWithRecord("EMP-NOBODY")).isEmpty();
    }
    // ═══ the figures the Business Requirements Document gives as worked examples (§13.8 and §13.9) ═════════════════════
    // If one of these changes, the document's example is wrong or the rule changed: say which, and change the other.

    @Test
    @DisplayName("BRD §13.8: a promotion from 7,20,000 to 9,00,000 from AUG 2026 pay, SEP with 2 LOP days: 15,000 + 14,032 = 29,032, with OCT pay")
    void brdWorkedExample138() {
        run(AUG, PayrollRunStatus.PAID, "60000");
        run(SEP, PayrollRunStatus.PAID, "56129");              // 60,000 less 2 days of LOP in a 31-day cycle
        run(OCT, PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.Plan plan = service.plan("EMP-P", OLD, NEW, AUG, LocalDate.of(2026, 10, 18));

        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::payMonth).containsExactly("AUG 2026", "SEP 2026");
        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::arrears)
                .usingElementComparator(java.util.Comparator.<BigDecimal>naturalOrder())
                .containsExactly(new BigDecimal("15000"), new BigDecimal("14032"));
        assertThat(plan.total()).isEqualByComparingTo("29032");
        assertThat(plan.payInCycleStart()).as("paid with the OCT 2026 pay").isEqualTo(OCT);
    }

    @Test
    @DisplayName("BRD §13.9: the same raise from MAR 2026 pay approved on 18 May 2026, MAR skipped (HR ticks it), APR paid: 75,000 + 15,000 = 90,000, split by year")
    void brdWorkedExample139() {
        LocalDate mar = LocalDate.of(2026, 2, 21);             // MAR 2026 pay: no payroll in OFPS, its salary was skipped
        run(LocalDate.of(2026, 3, 21), PayrollRunStatus.PAID, "60000");           // APR 2026 pay, paid at the old CTC with no LOP
        PayrollRun may = run(LocalDate.of(2026, 4, 21), PayrollRunStatus.DRAFT, null);   // MAY 2026 pay: the run still open

        IncrementArrearsService.Plan plan = service.plan("EMP-P", OLD, NEW, mar, LocalDate.of(2026, 5, 18), java.util.Set.of(mar));

        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::payMonth).containsExactly("MAR 2026", "APR 2026");
        IncrementArrearsService.CycleArrears skipped = plan.cycles().get(0);
        assertThat(skipped.fullMonth()).isTrue();
        assertThat(skipped.arrears()).as("a whole month at the new pay: 9,00,000 / 12").isEqualByComparingTo("75000");
        assertThat(plan.cycles().get(1).arrears()).as("60,000 x 25%").isEqualByComparingTo("15000");
        assertThat(plan.total()).isEqualByComparingTo("90000");
        assertThat(plan.payInCycleStart()).as("paid with the MAY 2026 pay").isEqualTo(may.getCycleStart());
        assertThat(plan.byFinancialYear().get("2025-26")).as("MAR 2026 pay").isEqualByComparingTo("75000");
        assertThat(plan.byFinancialYear().get("2026-27")).as("APR 2026 pay").isEqualByComparingTo("15000");
        assertThat(plan.payFinancialYear()).isEqualTo("2026-27");
        assertThat(plan.earlierYearAmount()).as("what may qualify for relief: the part for 2025-26").isEqualByComparingTo("75000");
    }

    // ═══ the CTC rule of 2026-12-10 (CTC = gross + employer PF + Rs 1,000) ═════════════════

    /** Priya re-worked under the rule from the OCT 2026 pay: 60,000 a month on 7,20,000 before, 57,200 from then on. */
    private void reworkedFromOctober() {
        Employee priya = new Employee();
        priya.setEmployeeId("EMP-P");
        priya.setEmploymentType("Full-Time");
        priya.setSalary(new BigDecimal("57200"));
        priya.setAnnualCtc(OLD);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        when(employees.findByEmployeeId("EMP-P")).thenReturn(Optional.of(priya));
        ReflectionTestUtils.setField(service, "employeeRepository", employees);
        com.ofps.model.SalaryRevision rework = new com.ofps.model.SalaryRevision();
        rework.setEmployeeId("EMP-P");
        rework.setSource(com.ofps.model.SalaryRevision.SOURCE_STRUCTURE_RULE);
        rework.setEffectiveFrom(LocalDate.of(2026, 9, 21));
        rework.setOldSalary(new BigDecimal("60000"));
        rework.setOldAnnualCtc(OLD);
        com.ofps.repository.SalaryRevisionRepository revisions = mock(com.ofps.repository.SalaryRevisionRepository.class);
        when(revisions.findFirstByEmployeeIdAndSourceAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(any(), any(), any()))
                .thenReturn(Optional.of(rework));
        ReflectionTestUtils.setField(service, "revisionRepository", revisions);
    }

    @Test
    @DisplayName("a month paid under the CTC rule is owed the difference in Monthly Gross: 7,20,000 -> 9,00,000 is 57,200 -> 72,200, so 15,000 a whole month")
    void aMonthUnderTheRuleIsOwedTheGrossDifference() {
        reworkedFromOctober();
        PayrollRun oct = run(LocalDate.of(2026, 9, 21), PayrollRunStatus.PAID, "57200");
        priyasRecords.get(priyasRecords.size() - 1).setFullMonthGross(new BigDecimal("57200"));
        run(LocalDate.of(2026, 10, 21), PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.CycleArrears october = service.plan("EMP-P", OLD, NEW, oct.getCycleStart(), LocalDate.of(2026, 11, 1))
                .cycles().get(0);

        // in proportion it would be 57,200 x 25% = 14,300: under the rule the company's PF and insurance do not grow with the CTC
        assertThat(october.arrears()).isEqualByComparingTo("15000");
        assertThat(october.paidAt()).isNull();
    }

    // ═══ pay set under the CTC rule from the start (no re-working on record) ═══════════════════
    // A raise of 30% on CTC: 2,63,520 -> 3,42,576. Under the rule the Monthly Gross goes 20,000 -> 26,286 (PF and the Rs 1,000
    // insurance do not grow with the CTC), so a month paid at 20,000 is owed 6,286, not 30% of 20,000 = 6,000.

    private static final BigDecimal RULE_OLD = new BigDecimal("263520");
    private static final BigDecimal RULE_NEW = new BigDecimal("342576");

    /** Rita: Monthly Gross 20,000 on a CTC of 2,63,520, as the rule has it, and no re-working record (the rule applied from her joining). */
    private Employee ritaOnTheRule() {
        Employee rita = new Employee();
        rita.setEmployeeId("EMP-P");
        rita.setEmploymentType("Full-Time");
        rita.setSalary(new BigDecimal("20000"));
        rita.setAnnualCtc(RULE_OLD);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        when(employees.findByEmployeeId("EMP-P")).thenReturn(Optional.of(rita));
        ReflectionTestUtils.setField(service, "employeeRepository", employees);
        return rita;
    }

    /** A paid month for Rita: she earned {@code earned} of a full-month gross of {@code gross}. */
    private PayrollRun paidMonth(LocalDate start, String gross, String earned) {
        PayrollRun run = run(start, PayrollRunStatus.PAID, earned);
        priyasRecords.get(priyasRecords.size() - 1).setFullMonthGross(new BigDecimal(gross));
        return run;
    }

    @Test
    @DisplayName("a month paid under the rule from the start is owed the Monthly Gross difference: 20,000 -> 26,286 is 6,286, not 30% = 6,000")
    void aMonthOnTheRuleFromTheStartIsOwedTheGrossDifference() {
        ritaOnTheRule();
        PayrollRun may = paidMonth(LocalDate.of(2026, 4, 26), "20000", "20000");
        run(LocalDate.of(2026, 5, 26), PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.CycleArrears cycle = service.plan("EMP-P", RULE_OLD, RULE_NEW, may.getCycleStart(), LocalDate.of(2026, 6, 10))
                .cycles().get(0);

        assertThat(cycle.arrears()).isEqualByComparingTo("6286");
        assertThat(cycle.paidAt()).as("it was paid at the CTC the raise starts from").isNull();
    }

    @Test
    @DisplayName("loss of pay still scales it: 19,677 earned of 20,000 -> 19,677 x 6,286 / 20,000 = 6,184")
    void aMonthWithLossOfPayOnTheRuleIsOwedItsShare() {
        ritaOnTheRule();
        PayrollRun may = paidMonth(LocalDate.of(2026, 4, 26), "20000", "20000");
        paidMonth(LocalDate.of(2026, 5, 26), "20000", "19677");
        run(LocalDate.of(2026, 6, 26), PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.Plan plan = service.plan("EMP-P", RULE_OLD, RULE_NEW, may.getCycleStart(), LocalDate.of(2026, 7, 10));

        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::arrears)
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("6286"), new BigDecimal("6184"));
        assertThat(plan.total()).isEqualByComparingTo("12470");
    }

    @Test
    @DisplayName("a month paid with pay = CTC / 12 (the rule before 10-Dec) keeps the proportion: 20,000 on 2,40,000 -> 3,12,000 is 6,000")
    void aMonthOnTheOldProportionIsUnchanged() {
        Employee old = ritaOnTheRule();
        old.setAnnualCtc(new BigDecimal("240000"));
        PayrollRun may = paidMonth(LocalDate.of(2026, 4, 26), "20000", "20000");
        run(LocalDate.of(2026, 5, 26), PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.CycleArrears cycle = service
                .plan("EMP-P", new BigDecimal("240000"), new BigDecimal("312000"), may.getCycleStart(), LocalDate.of(2026, 6, 10)).cycles().get(0);

        assertThat(cycle.arrears()).isEqualByComparingTo("6000");
    }

    @Test
    @DisplayName("a whole skipped month on the rule is the Monthly Gross the new CTC gives, 26,286, not 20,000 x 130% = 26,000")
    void aSkippedMonthOnTheRuleIsTheRuleGross() {
        Employee rita = ritaOnTheRule();

        assertThat(service.wholeMonthAmount(rita, RULE_NEW, LocalDate.of(2026, 4, 26))).isEqualByComparingTo("26286");

        rita.setAnnualCtc(new BigDecimal("240000"));
        assertThat(service.wholeMonthAmount(rita, new BigDecimal("312000"), LocalDate.of(2026, 4, 26)))
                .as("pay = CTC / 12 keeps its own proportion").isEqualByComparingTo("26000");
    }

    @Test
    @DisplayName("a month paid before the re-working keeps the old proportion, 60,000 x 25%, and a whole skipped month then is 75,000")
    void aMonthBeforeTheReworkingKeepsTheProportion() {
        reworkedFromOctober();
        LocalDate jul = LocalDate.of(2026, 6, 21);
        run(LocalDate.of(2026, 7, 21), PayrollRunStatus.PAID, "60000");
        priyasRecords.get(priyasRecords.size() - 1).setFullMonthGross(new BigDecimal("60000"));
        run(LocalDate.of(2026, 8, 21), PayrollRunStatus.DRAFT, null);

        IncrementArrearsService.Plan plan = service.plan("EMP-P", OLD, NEW, jul, LocalDate.of(2026, 9, 1), java.util.Set.of(jul));

        assertThat(plan.cycles()).extracting(IncrementArrearsService.CycleArrears::arrears)
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("75000"), new BigDecimal("15000"));
    }
}
