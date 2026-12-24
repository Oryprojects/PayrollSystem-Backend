package com.ofps.service;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Which pay cycles can still take a payment: the one rule that arrears from a raise and a manager's queued bonus share.
 *
 * <p>"Today" is 18-Oct-2026, in the cycle that opened 21-Sep (the OCTOBER pay month's).
 */
class PayableCyclesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 18);
    private static final LocalDate AUG = LocalDate.of(2026, 7, 21);
    private static final LocalDate SEP = LocalDate.of(2026, 8, 21);
    private static final LocalDate OCT = LocalDate.of(2026, 9, 21);
    private static final LocalDate NOV = LocalDate.of(2026, 10, 21);

    private PayableCycles cycles;
    private final List<PayrollRun> runs = new ArrayList<>();

    @BeforeEach
    void setUp() {
        PayrollRunRepository repo = mock(PayrollRunRepository.class);
        when(repo.findAll()).thenReturn(runs);
        cycles = new PayableCycles();
        ReflectionTestUtils.setField(cycles, "runRepository", repo);
        ReflectionTestUtils.setField(cycles, "payPeriodCalculator", new PayPeriodCalculator());
    }

    private void run(LocalDate cycleStart, PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(UUID.randomUUID());
        r.setCycleStart(cycleStart);
        r.setStatus(status);
        runs.add(r);
    }

    @Test
    @DisplayName("a run before sign-off can take a payment, whatever stage it is at")
    void openRunsTakePayments() {
        for (PayrollRunStatus status : List.of(PayrollRunStatus.DRAFT, PayrollRunStatus.ATTENDANCE_REVIEW,
                PayrollRunStatus.ATTENDANCE_LOCKED, PayrollRunStatus.PROCESSING, PayrollRunStatus.COMPUTED,
                PayrollRunStatus.MANAGER_REVIEW)) {
            runs.clear();
            run(OCT, status);
            assertThat(cycles.canTakePayment(OCT, TODAY)).as(status.name()).isTrue();
        }
    }

    @Test
    @DisplayName("a signed-off run is final: APPROVED, PAYMENT_INITIATED and PAID take nothing more")
    void signedOffRunsAreFinal() {
        for (PayrollRunStatus status : List.of(PayrollRunStatus.APPROVED, PayrollRunStatus.PAYMENT_INITIATED, PayrollRunStatus.PAID)) {
            runs.clear();
            run(OCT, status);
            assertThat(cycles.canTakePayment(OCT, TODAY)).as(status.name()).isFalse();
            assertThat(PayableCycles.isSignedOff(runs.get(0))).as(status.name()).isTrue();
        }
        assertThat(PayableCycles.isSignedOff(null)).isFalse();
    }

    @Test
    @DisplayName("with no run yet, the current and later cycles can take a payment and a cycle that has gone by cannot")
    void noRunYet() {
        assertThat(cycles.canTakePayment(AUG, TODAY)).as("two cycles ago").isFalse();
        assertThat(cycles.canTakePayment(SEP, TODAY)).as("last cycle").isFalse();
        assertThat(cycles.canTakePayment(OCT, TODAY)).as("the cycle today is in").isTrue();
        assertThat(cycles.canTakePayment(NOV, TODAY)).as("next cycle").isTrue();
        assertThat(cycles.canTakePayment(NOV.plusMonths(5), TODAY)).isTrue();
    }

    @Test
    @DisplayName("a past month with no run after the company's first run is owed, not gone: its run is still to come, in order")
    void aMonthNotRunYetIsOwed() {
        run(AUG, PayrollRunStatus.PAID);            // the company's first run; SEP has none yet although its cycle has gone by

        assertThat(cycles.canTakePayment(SEP, TODAY)).isTrue();
        assertThat(cycles.stateOf(SEP, TODAY, cycles.runsByCycleStart())).isEqualTo(PayableCycles.CycleState.OPEN);
        assertThat(cycles.firstPayableFrom(AUG, TODAY)).as("AUG is paid, SEP is owed").isEqualTo(SEP);
        // a month before the first run is the company's history before OFPS: nothing to pay into
        assertThat(cycles.canTakePayment(AUG.minusMonths(1), TODAY)).isFalse();
    }

    @Test
    @DisplayName("a past cycle that has an open run (reprocessed or late) can still take one")
    void aLateOpenRun() {
        run(SEP, PayrollRunStatus.DRAFT);

        assertThat(cycles.canTakePayment(SEP, TODAY)).isTrue();
    }

    @Test
    @DisplayName("the first payable cycle from a date skips signed-off and gone-by ones")
    void firstPayableFrom() {
        run(SEP, PayrollRunStatus.PAID);
        run(OCT, PayrollRunStatus.APPROVED);

        assertThat(cycles.firstPayableFrom(AUG, TODAY)).as("AUG has no run and is past, SEP and OCT are signed off").isEqualTo(NOV);
        assertThat(cycles.firstPayableFrom(NOV, TODAY)).isEqualTo(NOV);
    }

    @Test
    @DisplayName("a cycle that is itself payable is its own answer")
    void payableIsItsOwnAnswer() {
        run(OCT, PayrollRunStatus.MANAGER_REVIEW);

        assertThat(cycles.firstPayableFrom(OCT, TODAY)).isEqualTo(OCT);
    }

    @Test
    @DisplayName("runs are keyed by the start of their cycle; a run with no cycle is ignored, and a duplicate does not break the map")
    void runsByCycleStart() {
        run(OCT, PayrollRunStatus.COMPUTED);
        run(OCT, PayrollRunStatus.DRAFT);
        PayrollRun noCycle = new PayrollRun();
        noCycle.setId(UUID.randomUUID());
        runs.add(noCycle);

        assertThat(cycles.runsByCycleStart()).containsOnlyKeys(OCT);
    }
    @Test
    @DisplayName("stateOf: an open run or a cycle not started is OPEN; APPROVED and PAYMENT_INITIATED are SIGNED_OFF; PAID is PAID; a past cycle with no run is NO_RUN")
    void stateOfACycle() {
        run(AUG, PayrollRunStatus.PAID);
        run(SEP, PayrollRunStatus.APPROVED);
        run(OCT, PayrollRunStatus.MANAGER_REVIEW);
        java.util.Map<LocalDate, PayrollRun> byStart = cycles.runsByCycleStart();

        assertThat(cycles.stateOf(AUG, TODAY, byStart)).isEqualTo(PayableCycles.CycleState.PAID);
        assertThat(cycles.stateOf(SEP, TODAY, byStart)).isEqualTo(PayableCycles.CycleState.SIGNED_OFF);
        assertThat(cycles.stateOf(OCT, TODAY, byStart)).isEqualTo(PayableCycles.CycleState.OPEN);
        assertThat(cycles.stateOf(NOV, TODAY, byStart)).as("no run yet, not in the past").isEqualTo(PayableCycles.CycleState.OPEN);
        assertThat(cycles.stateOf(LocalDate.of(2026, 5, 21), TODAY, byStart)).as("gone by, never had a run")
                .isEqualTo(PayableCycles.CycleState.NO_RUN);
    }

    @Test
    @DisplayName("PAYMENT_INITIATED is signed off, not paid: the money has not been confirmed moved")
    void paymentInitiatedIsNotPaid() {
        run(SEP, PayrollRunStatus.PAYMENT_INITIATED);

        assertThat(cycles.stateOf(SEP, TODAY, cycles.runsByCycleStart())).isEqualTo(PayableCycles.CycleState.SIGNED_OFF);
    }
}
