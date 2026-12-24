package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.repository.CompensationRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link CompensationResolver}: the CTC that applied to a pay cycle. Payroll used to read the employee row's CTC as it is today;
 * an approved increment changes that row at once but only takes effect from its own cycle.
 */
class CompensationResolverTest {

    private static final LocalDate AUG_CYCLE = LocalDate.of(2026, 7, 21);     // pay month August
    private static final LocalDate SEP_CYCLE = LocalDate.of(2026, 8, 21);     // pay month September

    private CompensationRequestRepository requests;
    private CompensationResolver resolver;

    @BeforeEach
    void setUp() {
        requests = mock(CompensationRequestRepository.class);
        resolver = new CompensationResolver(requests);
    }

    private Employee employee(String ctc, String salary) {
        Employee e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setAnnualCtc(ctc == null ? null : new BigDecimal(ctc));
        e.setSalary(salary == null ? null : new BigDecimal(salary));
        return e;
    }

    /** An approved increment 720,000 -> 900,000 from the September cycle. */
    private void raiseFromSeptember() {
        CompensationRequest raise = new CompensationRequest();
        raise.setKind(CompensationRequest.Kind.INCREMENT);
        raise.setOldAnnualCtc(new BigDecimal("720000"));
        raise.setNewAnnualCtc(new BigDecimal("900000"));
        raise.setEffectiveFrom(SEP_CYCLE);
        // the repository answers "the earliest approved increment that takes effect AFTER this cycle began"
        when(requests.firstApprovedIncrementAfter("EMP-1", AUG_CYCLE)).thenReturn(Optional.of(raise));
        when(requests.firstApprovedIncrementAfter("EMP-1", SEP_CYCLE)).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("with no increment waiting, the employee row's CTC is the answer for every cycle")
    void noIncrement_usesTheEmployeeRow() {
        assertThat(resolver.annualCtcFor(employee("900000", "75000"), AUG_CYCLE)).isEqualByComparingTo("900000");
    }

    @Test
    @DisplayName("a cycle that opened before the increment's effective cycle gets the CTC from before it")
    void cycleBeforeTheIncrement_getsTheOldCtc() {
        raiseFromSeptember();
        // the row already carries the raise (it is flipped at approval)
        assertThat(resolver.annualCtcFor(employee("900000", "75000"), AUG_CYCLE)).isEqualByComparingTo("720000");
    }

    @Test
    @DisplayName("the effective cycle itself, and every later one, get the new CTC")
    void theEffectiveCycleAndAfter_getTheNewCtc() {
        raiseFromSeptember();
        assertThat(resolver.annualCtcFor(employee("900000", "75000"), SEP_CYCLE)).isEqualByComparingTo("900000");
        assertThat(resolver.annualCtcFor(employee("900000", "75000"), LocalDate.of(2026, 9, 21))).isEqualByComparingTo("900000");
    }

    @Test
    @DisplayName("Bug-013: a row with no CTC gives 12 x its Monthly Gross, never the monthly figure as an annual one")
    void noCtc_isTwelveTimesTheMonthlyGross() {
        assertThat(resolver.annualCtcFor(employee(null, "38000"), AUG_CYCLE)).isEqualByComparingTo("456000");
        assertThat(resolver.annualCtcFor(employee("0", "38000"), AUG_CYCLE)).isEqualByComparingTo("456000");
        assertThat(CompensationResolver.currentAnnualCtc(employee(null, null))).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("no cycle start means 'now': the row's figure, and the repository is never asked")
    void nullCycle_isTheCurrentFigure() {
        raiseFromSeptember();
        assertThat(resolver.annualCtcFor(employee("900000", "75000"), null)).isEqualByComparingTo("900000");
        org.mockito.Mockito.verifyNoInteractions(requests);
    }

    @Test
    @DisplayName("monthly gross for screens that read the salary: unchanged unless a later raise means the cycle was paid at the old CTC")
    void monthlyGross() {
        Employee e = employee("900000", "75000");
        assertThat(resolver.monthlyGrossFor(e, AUG_CYCLE)).isEqualByComparingTo("75000");        // no raise waiting: the salary on record

        raiseFromSeptember();
        assertThat(resolver.monthlyGrossFor(e, AUG_CYCLE)).isEqualByComparingTo("60000");        // 720,000 / 12
        assertThat(resolver.monthlyGrossFor(e, SEP_CYCLE)).isEqualByComparingTo("75000");
    }

    @Test
    @DisplayName("an increment with no old CTC on it (should not exist) cannot blank the answer")
    void incrementWithoutOldCtc_isIgnoredNotNull() {
        CompensationRequest broken = new CompensationRequest();
        broken.setEffectiveFrom(SEP_CYCLE);
        when(requests.firstApprovedIncrementAfter("EMP-1", AUG_CYCLE)).thenReturn(Optional.of(broken));

        assertThat(resolver.annualCtcFor(employee("900000", "75000"), AUG_CYCLE)).isEqualByComparingTo("900000");
    }
}
