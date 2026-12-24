package com.ofps.service;

import com.ofps.dto.TaxCalculationResult;
import com.ofps.model.TaxDeclaration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Golden-number tests for {@link TaxCalculationService} — FY 2025-26 (AY 2026-27).
 *
 * NEW regime: 0–4L nil · 4–8L 5% · 8–12L 10% · 12–16L 15% · 16–20L 20% ·
 * 20–24L 25% · >24L 30%; standard deduction ₹75,000; §87A rebate up to ₹60,000
 * for taxable income ≤ ₹12L with marginal relief just above ₹12L.
 * OLD regime unchanged (2.5L/5L/10L; std ded 50,000; §87A ₹12,500 ≤5L).
 * Cess 4% on tax after rebate. Monthly TDS = annual ÷ 12.
 *
 * Pure function (no Spring/DB) — runs everywhere, including the Docker-less sandbox.
 */
class TaxCalculationCharacterizationTest {

    private final TaxCalculationService svc = new TaxCalculationService();

    // ── NEW regime (FY 2025-26) ───────────────────────────────────────────────

    @Test
    @DisplayName("NEW regime, ₹9,00,000 gross → taxable 8.25L ≤ 12L → 87A rebate → tax 0")
    void newRegime_900k_rebateZero() {
        TaxCalculationResult r = svc.calculate(900_000, "NEW_REGIME", null, 360_000, 180_000);

        assertThat(r.getRegime()).isEqualTo("NEW_REGIME");
        assertThat(r.getStandardDeduction()).isEqualByComparingTo("75000.00");
        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("825000.00"); // 900k − 75k std
        // FY 2025-26 new regime: slab tax 22,500 fully wiped by §87A rebate (taxable ≤ ₹12L)
        assertThat(r.getAnnualTax()).isEqualByComparingTo("0.00");
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("0.00");
        assertThat(r.getTotalChapter6Deductions()).isEqualByComparingTo("0.00");
        assertThat(r.getHraExemption()).isEqualByComparingTo("0.00");
        assertThat(r.getEffectiveRatePct()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("NEW regime, ₹6,00,000 gross → 87A rebate makes tax 0")
    void newRegime_600k_rebate87A() {
        TaxCalculationResult r = svc.calculate(600_000, "NEW_REGIME", null, 240_000, 120_000);

        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("525000.00"); // ≤ 12L → §87A rebate
        assertThat(r.getAnnualTax()).isEqualByComparingTo("0.00");
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("0.00");
        assertThat(r.getEffectiveRatePct()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("NEW regime: taxable exactly ₹12,00,000 → slab 60,000 fully rebated → 0")
    void newRegime_taxable12L_zeroAfterRebate() {
        // gross 12.75L − 75k std = 12.00L taxable
        TaxCalculationResult r = svc.calculate(1_275_000, "NEW_REGIME", null, 510_000, 255_000);

        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("1200000.00");
        assertThat(r.getAnnualTax()).isEqualByComparingTo("0.00");
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("NEW regime marginal relief: taxable ₹12,10,000 → tax capped at 10,000 (+cess)")
    void newRegime_marginalRelief_justAbove12L() {
        // gross 12.85L − 75k = 12.10L taxable; slab tax 61,500 > excess 10,000 → relief
        TaxCalculationResult r = svc.calculate(1_285_000, "NEW_REGIME", null, 514_000, 257_000);

        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("1210000.00");
        assertThat(r.getAnnualTax()).isEqualByComparingTo("10400.00");  // 10,000 + 4% cess
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("867.00");   // round(10,400/12)
    }

    @Test
    @DisplayName("NEW regime spot check: taxable ₹13,00,000 → tax 75,000 → 78,000 with cess / monthly 6,500")
    void newRegime_taxable13L() {
        // gross 13.75L − 75k = 13.00L taxable; slab = 20k + 40k + 15k = 75k; relief min(75k, 1L) = 75k
        TaxCalculationResult r = svc.calculate(1_375_000, "NEW_REGIME", null, 550_000, 275_000);

        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("1300000.00");
        assertThat(r.getAnnualTax()).isEqualByComparingTo("78000.00");
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("6500.00");
    }

    @Test
    @DisplayName("NEW regime spot check: taxable ₹25,00,000 → slab 3,30,000 → 3,43,200 with cess / monthly 28,600")
    void newRegime_taxable25L() {
        // gross 25.75L − 75k = 25.00L taxable
        // slab: 20k (4-8) + 40k (8-12) + 60k (12-16) + 80k (16-20) + 100k (20-24) + 30k (24-25) = 330k
        TaxCalculationResult r = svc.calculate(2_575_000, "NEW_REGIME", null, 1_030_000, 515_000);

        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("2500000.00");
        assertThat(r.getAnnualTax()).isEqualByComparingTo("343200.00");
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("28600.00");
        assertThat(r.getEffectiveRatePct()).isCloseTo(13.33, within(0.01));
    }

    // ── OLD regime (unchanged) ────────────────────────────────────────────────

    @Test
    @DisplayName("OLD regime, ₹9,00,000 gross, no declaration → tax 85,800 / monthly 7,150")
    void oldRegime_900k_noDeclaration() {
        TaxCalculationResult r = svc.calculate(900_000, "OLD_REGIME", null, 360_000, 180_000);

        assertThat(r.getRegime()).isEqualTo("OLD_REGIME");
        assertThat(r.getStandardDeduction()).isEqualByComparingTo("50000.00");
        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("850000.00"); // 900k − 50k std
        assertThat(r.getAnnualTax()).isEqualByComparingTo("85800.00");            // 82,500 slab + 4% cess
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("7150.00");
        assertThat(r.getEffectiveRatePct()).isCloseTo(9.53, within(0.001));
    }

    @Test
    @DisplayName("OLD regime with 80C ₹1.5L + 80D ₹25k → taxable 6,75,000 / tax 49,400")
    void oldRegime_900k_with80C80D() {
        TaxDeclaration d = new TaxDeclaration();
        d.setSection80c(new java.math.BigDecimal("150000"));
        d.setSection80d(new java.math.BigDecimal("25000"));

        TaxCalculationResult r = svc.calculate(900_000, "OLD_REGIME", d, 360_000, 180_000);

        assertThat(r.getTotalChapter6Deductions()).isEqualByComparingTo("175000.00");
        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("675000.00"); // 850k − 175k
        assertThat(r.getAnnualTax()).isEqualByComparingTo("49400.00");            // 47,500 slab + 4% cess
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("4117.00");
        assertThat(r.getEffectiveRatePct()).isCloseTo(5.49, within(0.001));
    }

    @Test
    @DisplayName("OLD regime §87A: taxable ≤ ₹5,00,000 → tax 0")
    void oldRegime_rebate87A() {
        // gross 5.5L − 50k std = 5.0L taxable → slab 12,500 − rebate 12,500 = 0
        TaxCalculationResult r = svc.calculate(550_000, "OLD_REGIME", null, 220_000, 110_000);

        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("500000.00");
        assertThat(r.getAnnualTax()).isEqualByComparingTo("0.00");
        assertThat(r.getMonthlyTds()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("80C is capped at ₹1,50,000 even if a larger amount is declared")
    void oldRegime_80C_cappedAt150k() {
        TaxDeclaration over = new TaxDeclaration();
        over.setSection80c(new java.math.BigDecimal("500000")); // way over the cap

        TaxCalculationResult r = svc.calculate(900_000, "OLD_REGIME", over, 360_000, 180_000);

        // Only ₹1.5L of the ₹5L 80C is allowed → same taxable as the 80C=1.5L (no 80D) case
        assertThat(r.getTotalChapter6Deductions()).isEqualByComparingTo("150000.00");
        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("700000.00"); // 850k − 150k
    }

    // ── a negative declared amount is a typing slip: it counts as 0 (it used to RAISE the tax) ─────────────

    private static TaxDeclaration declaration(java.util.function.Consumer<TaxDeclaration> fill) {
        TaxDeclaration d = new TaxDeclaration();
        fill.accept(d);
        return d;
    }

    @Test
    @DisplayName("OLD regime: a negative amount in any deduction box gives exactly the figures of an empty box")
    void oldRegime_negativeAmountsCountAsZero() {
        TaxCalculationResult none = svc.calculate(900_000, "OLD_REGIME", new TaxDeclaration(), 360_000, 180_000);
        java.util.List<java.util.function.Consumer<TaxDeclaration>> typingSlips = java.util.List.of(
                d -> d.setSection80c(java.math.BigDecimal.valueOf(-50_000)),
                d -> d.setSection80d(java.math.BigDecimal.valueOf(-10_000)),
                d -> d.setNps80ccd(java.math.BigDecimal.valueOf(-20_000)),
                d -> d.setHomeLoanInterest24b(java.math.BigDecimal.valueOf(-100_000)),
                d -> d.setSection80e(java.math.BigDecimal.valueOf(-40_000)),
                d -> d.setOtherDeductions(java.math.BigDecimal.valueOf(-9_000)),
                d -> { d.setHraRentPaid(java.math.BigDecimal.valueOf(-5_000)); d.setIsMetroCity(true); });

        for (java.util.function.Consumer<TaxDeclaration> slip : typingSlips) {
            TaxCalculationResult r = svc.calculate(900_000, "OLD_REGIME", declaration(slip), 360_000, 180_000);
            assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo(none.getAnnualTaxableIncome());
            assertThat(r.getMonthlyTds()).isEqualByComparingTo(none.getMonthlyTds());
            assertThat(r.getTotalChapter6Deductions()).isEqualByComparingTo("0.00");
            assertThat(r.getHraExemption()).isEqualByComparingTo("0.00");
        }
    }

    @Test
    @DisplayName("NEW regime: a negative employer NPS amount is 0, not extra taxable income")
    void newRegime_negativeEmployerNpsCountsAsZero() {
        TaxCalculationResult none = svc.calculate(900_000, "NEW_REGIME", new TaxDeclaration(), 360_000, 180_000);
        TaxCalculationResult slip = svc.calculate(900_000, "NEW_REGIME",
                declaration(d -> d.setEmployerNps80ccd2(java.math.BigDecimal.valueOf(-30_000))), 360_000, 180_000);

        assertThat(slip.getAnnualTaxableIncome()).isEqualByComparingTo(none.getAnnualTaxableIncome());
        assertThat(slip.getTotalChapter6Deductions()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("a negative amount does not cancel a real one: only the box with the slip is zeroed")
    void negativeAmount_doesNotCancelAnotherDeduction() {
        TaxCalculationResult r = svc.calculate(900_000, "OLD_REGIME", declaration(d -> {
            d.setSection80c(java.math.BigDecimal.valueOf(100_000));
            d.setSection80d(java.math.BigDecimal.valueOf(-25_000));      // would have taken 25,000 back off the 80C
        }), 360_000, 180_000);

        assertThat(r.getTotalChapter6Deductions()).isEqualByComparingTo("100000.00");
        assertThat(r.getAnnualTaxableIncome()).isEqualByComparingTo("750000.00");   // 900,000 - 50,000 - 100,000
    }
}
