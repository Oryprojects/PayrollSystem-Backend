package com.ofps.service;

import com.ofps.dto.HraWorking;
import com.ofps.dto.TaxCalculationResult;
import com.ofps.model.TaxDeclaration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BUG-007: "Monthly TDS does not change when Metro City is switched". The HRA exemption is the
 * LEAST of three amounts - actual HRA received, rent paid minus 10% of basic, and 50% (metro) /
 * 40% (non-metro) of basic. The metro switch only moves the third one, so it changes the exemption
 * (and the TDS) only when that third amount is the binding one, i.e. when the rent is high enough.
 * These tests pin that rule with the figures of an employee on a monthly gross of 71,757
 * (the calculator derives basic = 40% and HRA = 20% of gross).
 */
class TaxHraMetroTest {

    private static final double MONTHLY_GROSS = 71_757.0;
    private static final double ANNUAL_GROSS = MONTHLY_GROSS * 12;
    private static final double ANNUAL_BASIC = ANNUAL_GROSS * 0.40;   // 344,433.6
    private static final double ANNUAL_HRA = ANNUAL_GROSS * 0.20;     // 172,216.8

    private final TaxCalculationService svc = new TaxCalculationService();

    private TaxCalculationResult oldRegime(double monthlyRent, boolean metro) {
        TaxDeclaration d = new TaxDeclaration();
        d.setRegime("OLD_REGIME");
        d.setHraRentPaid(BigDecimal.valueOf(monthlyRent));
        d.setIsMetroCity(metro);
        return svc.calculate(ANNUAL_GROSS, "OLD_REGIME", d, ANNUAL_BASIC, ANNUAL_HRA);
    }

    @Test
    @DisplayName("Rent 10,000: rent minus 10% of basic (85,557) is the smallest in BOTH cases, so metro makes no difference")
    void lowRent_metroSwitchChangesNothing() {
        TaxCalculationResult nonMetro = oldRegime(10_000, false);
        TaxCalculationResult metro = oldRegime(10_000, true);

        assertThat(nonMetro.getHraExemption()).isEqualByComparingTo("85557");
        assertThat(metro.getHraExemption()).isEqualByComparingTo("85557");
        assertThat(metro.getMonthlyTds()).isEqualByComparingTo(nonMetro.getMonthlyTds());
    }

    @Test
    @DisplayName("Rent 20,000: the basic-percentage limit binds, so metro (50%) exempts more than non-metro (40%) and TDS drops")
    void highRent_metroSwitchChangesExemptionAndTds() {
        TaxCalculationResult nonMetro = oldRegime(20_000, false);
        TaxCalculationResult metro = oldRegime(20_000, true);

        assertThat(nonMetro.getHraExemption()).isEqualByComparingTo("137773");   // 40% of basic
        assertThat(metro.getHraExemption()).isEqualByComparingTo("172217");      // 50% of basic, capped by the HRA received
        assertThat(metro.getMonthlyTds()).isLessThan(nonMetro.getMonthlyTds());
    }

    @Test
    @DisplayName("The switch starts to matter just above rent = 50% of monthly basic (about 14,352)")
    void thresholdRent() {
        double monthlyBasic = ANNUAL_BASIC / 12;                 // 28,702.8
        double half = monthlyBasic * 0.50;                       // 14,351.4
        assertThat(oldRegime(half - 100, true).getHraExemption())
                .isEqualByComparingTo(oldRegime(half - 100, false).getHraExemption());
        assertThat(oldRegime(half + 1_000, true).getHraExemption())
                .isGreaterThan(oldRegime(half + 1_000, false).getHraExemption());
    }

    @Test
    @DisplayName("New regime has no HRA exemption at all, so the switch can never change TDS there")
    void newRegime_noHraExemption() {
        TaxDeclaration d = new TaxDeclaration();
        d.setRegime("NEW_REGIME");
        d.setHraRentPaid(BigDecimal.valueOf(20_000));
        d.setIsMetroCity(true);
        TaxDeclaration d2 = new TaxDeclaration();
        d2.setRegime("NEW_REGIME");
        d2.setHraRentPaid(BigDecimal.valueOf(20_000));
        d2.setIsMetroCity(false);

        TaxCalculationResult a = svc.calculate(ANNUAL_GROSS, "NEW_REGIME", d, ANNUAL_BASIC, ANNUAL_HRA);
        TaxCalculationResult b = svc.calculate(ANNUAL_GROSS, "NEW_REGIME", d2, ANNUAL_BASIC, ANNUAL_HRA);

        assertThat(a.getHraExemption()).isEqualByComparingTo("0");
        assertThat(a.getMonthlyTds()).isEqualByComparingTo(b.getMonthlyTds());
        assertThat(a.getHraWorking()).isNull();
    }

    // ── The working the screen shows (BUG-007, reopened: "same TDS after toggling metro") ─────────────────────

    @Test
    @DisplayName("Rent 10,000: the working says rent minus 10% of basic is the smallest under BOTH settings, and from what rent metro starts to matter")
    void working_lowRent_saysMetroMakesNoDifference() {
        for (boolean metro : new boolean[]{false, true}) {
            HraWorking w = oldRegime(10_000, metro).getHraWorking();

            assertThat(w.isMetro()).isEqualTo(metro);
            assertThat(w.getHraReceived()).isEqualByComparingTo("172217");
            assertThat(w.getRentMinus10PctBasic()).isEqualByComparingTo("85557");
            assertThat(w.getPctOfBasic()).isEqualTo(metro ? 50 : 40);
            assertThat(w.getPctOfBasicLimit()).isEqualByComparingTo(metro ? "172217" : "137773");
            assertThat(w.getExemption()).isEqualByComparingTo("85557");
            assertThat(w.getLimitingFactor()).isEqualTo(HraWorking.RENT_MINUS_10_PCT_BASIC);
            assertThat(w.getExemptionIfMetro()).isEqualByComparingTo(w.getExemptionIfNonMetro());
            assertThat(w.getMetroMattersAboveMonthlyRent()).isEqualByComparingTo("14351");   // 50% of monthly basic, rounded down
        }
    }

    @Test
    @DisplayName("Rent 20,000: non-metro is limited by 40% of basic, metro by the HRA received - and the working shows both outcomes")
    void working_highRent_showsBothOutcomes() {
        HraWorking nonMetro = oldRegime(20_000, false).getHraWorking();
        HraWorking metro = oldRegime(20_000, true).getHraWorking();

        assertThat(nonMetro.getLimitingFactor()).isEqualTo(HraWorking.PCT_OF_BASIC);
        assertThat(nonMetro.getExemption()).isEqualByComparingTo("137773");
        assertThat(metro.getLimitingFactor()).isEqualTo(HraWorking.HRA_RECEIVED);   // 50% of basic = the HRA received here
        assertThat(metro.getExemption()).isEqualByComparingTo("172217");
        // the same two numbers whichever setting is current
        for (HraWorking w : new HraWorking[]{nonMetro, metro}) {
            assertThat(w.getExemptionIfNonMetro()).isEqualByComparingTo("137773");
            assertThat(w.getExemptionIfMetro()).isEqualByComparingTo("172217");
        }
    }

    @Test
    @DisplayName("The working's exemption is exactly the exemption used in the tax, for every rent and both settings")
    void working_neverDisagreesWithTheExemptionUsed() {
        for (double rent = 1_000; rent <= 60_000; rent += 1_000) {
            for (boolean metro : new boolean[]{false, true}) {
                TaxCalculationResult r = oldRegime(rent, metro);
                assertThat(r.getHraWorking().getExemption())
                        .as("rent %s metro %s", rent, metro)
                        .isEqualByComparingTo(r.getHraExemption());
                // and the "other setting" figure is what that setting really gives
                TaxCalculationResult other = oldRegime(rent, !metro);
                BigDecimal ifOther = metro ? r.getHraWorking().getExemptionIfNonMetro() : r.getHraWorking().getExemptionIfMetro();
                assertThat(ifOther).as("rent %s, other setting", rent).isEqualByComparingTo(other.getHraExemption());
            }
        }
    }

    @Test
    @DisplayName("Just above the stated rent the two settings really differ; at or below it they do not")
    void working_thresholdIsExact() {
        BigDecimal threshold = oldRegime(10_000, false).getHraWorking().getMetroMattersAboveMonthlyRent();   // 14,351
        double t = threshold.doubleValue();

        assertThat(oldRegime(t, true).getHraExemption()).isEqualByComparingTo(oldRegime(t, false).getHraExemption());
        assertThat(oldRegime(t + 1, true).getHraExemption()).isGreaterThan(oldRegime(t + 1, false).getHraExemption());
    }

    @Test
    @DisplayName("No rent declared, or the New Regime: there is no HRA working at all")
    void working_absentWithoutRentOrInTheNewRegime() {
        assertThat(oldRegime(0, true).getHraWorking()).isNull();

        TaxDeclaration d = new TaxDeclaration();
        d.setRegime("NEW_REGIME");
        d.setHraRentPaid(BigDecimal.valueOf(20_000));
        assertThat(svc.calculate(ANNUAL_GROSS, "NEW_REGIME", d, ANNUAL_BASIC, ANNUAL_HRA).getHraWorking()).isNull();
    }

    @Test
    @DisplayName("When the HRA received is already at or below the non-metro limit, the metro setting can never matter (threshold is null)")
    void working_metroNeverMatters_whenHraReceivedIsBelowTheNonMetroLimit() {
        TaxDeclaration d = new TaxDeclaration();
        d.setRegime("OLD_REGIME");
        d.setHraRentPaid(BigDecimal.valueOf(50_000));
        d.setIsMetroCity(false);
        // HRA received is only 30% of basic here, below both percentage limits
        TaxCalculationResult r = svc.calculate(ANNUAL_GROSS, "OLD_REGIME", d, ANNUAL_BASIC, ANNUAL_BASIC * 0.30);

        assertThat(r.getHraWorking().getMetroMattersAboveMonthlyRent()).isNull();
        assertThat(r.getHraWorking().getLimitingFactor()).isEqualTo(HraWorking.HRA_RECEIVED);
        assertThat(r.getHraWorking().getExemptionIfMetro()).isEqualByComparingTo(r.getHraWorking().getExemptionIfNonMetro());
    }

    @Test
    @DisplayName("The working carries the Monthly TDS under BOTH settings, identical whichever one is current, and equal to a real run")
    void working_carriesMonthlyTdsForBothSettings() {
        for (double rent : new double[]{10_000, 20_000}) {
            TaxCalculationResult nonMetro = oldRegime(rent, false);
            TaxCalculationResult metro = oldRegime(rent, true);
            for (HraWorking w : new HraWorking[]{nonMetro.getHraWorking(), metro.getHraWorking()}) {
                assertThat(w.getMonthlyTdsIfNonMetro()).isEqualByComparingTo(nonMetro.getMonthlyTds());
                assertThat(w.getMonthlyTdsIfMetro()).isEqualByComparingTo(metro.getMonthlyTds());
            }
        }
        // low rent: the two figures are the same, high rent: metro is lower - what the screen has to be able to say
        HraWorking low = oldRegime(10_000, false).getHraWorking();
        assertThat(low.getMonthlyTdsIfMetro()).isEqualByComparingTo(low.getMonthlyTdsIfNonMetro());
        HraWorking high = oldRegime(20_000, false).getHraWorking();
        assertThat(high.getMonthlyTdsIfMetro()).isLessThan(high.getMonthlyTdsIfNonMetro());
    }

    @Test
    @DisplayName("Working out the other setting leaves the caller's declaration untouched")
    void comparingMetro_doesNotMutateTheDeclaration() {
        TaxDeclaration d = new TaxDeclaration();
        d.setRegime("OLD_REGIME");
        d.setHraRentPaid(BigDecimal.valueOf(20_000));
        d.setIsMetroCity(false);
        svc.calculate(ANNUAL_GROSS, "OLD_REGIME", d, ANNUAL_BASIC, ANNUAL_HRA);
        assertThat(d.getIsMetroCity()).isFalse();
    }
}
