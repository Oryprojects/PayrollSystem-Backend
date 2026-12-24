package com.ofps.service;

import com.ofps.model.IncomeTaxConfig;
import com.ofps.model.IncomeTaxSlab;
import com.ofps.model.TaxDeclaration;
import com.ofps.dto.TaxCalculationResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The safety gate for moving income-tax rates out of Java literals and into the database.
 *
 * <p>Seeding the tables reproduces the engine's existing behaviour exactly, so pointing the
 * engine at those rows must change no figure. This asserts that directly: the same salary,
 * computed with the configuration present and with it absent, must produce an identical
 * result. If these ever diverge, the DB path has altered payroll arithmetic rather than
 * just relocating where the numbers are stored — which is a pay defect, not a refactor.
 *
 * <p>Deliberately sweeps the ₹12L–₹14L band, where the old Taxes-page implementation
 * disagreed with the engine by as much as ₹62,400 because it applied §87A against gross
 * income and skipped marginal relief.
 */
class IncomeTaxDbParityTest {

    private static final String FY = IncomeTaxConfigService.financialYearOf(LocalDate.now());

    /** Engine with no configuration available — uses the hardcoded statutory literals. */
    private TaxCalculationService bare() {
        return new TaxCalculationService();
    }

    /** Engine backed by configuration seeded to the same FY 2025-26 statutory values. */
    private TaxCalculationService configured() {
        IncomeTaxConfigService cfgSvc = mock(IncomeTaxConfigService.class);

        when(cfgSvc.getSlabs(anyString(), anyString())).thenAnswer(inv -> {
            String regime = inv.getArgument(0);
            return IncomeTaxConfigService.NEW_REGIME.equals(regime) ? newSlabs() : oldSlabs();
        });
        when(cfgSvc.getConfig(anyString(), anyString())).thenAnswer(inv -> {
            String regime = inv.getArgument(0);
            return IncomeTaxConfigService.NEW_REGIME.equals(regime) ? newConfig() : oldConfig();
        });

        TaxCalculationService svc = new TaxCalculationService();
        ReflectionTestUtils.setField(svc, "taxConfigService", cfgSvc);
        return svc;
    }

    private IncomeTaxSlab slab(long from, Long to, long rate) {
        IncomeTaxSlab s = new IncomeTaxSlab();
        s.setMinIncome(BigDecimal.valueOf(from));
        s.setMaxIncome(to == null ? null : BigDecimal.valueOf(to));
        s.setRatePercent(BigDecimal.valueOf(rate));
        return s;
    }

    private List<IncomeTaxSlab> newSlabs() {
        return List.of(
                slab(0, 400_000L, 0), slab(400_001, 800_000L, 5), slab(800_001, 1_200_000L, 10),
                slab(1_200_001, 1_600_000L, 15), slab(1_600_001, 2_000_000L, 20),
                slab(2_000_001, 2_400_000L, 25), slab(2_400_001, null, 30));
    }

    private List<IncomeTaxSlab> oldSlabs() {
        return List.of(
                slab(0, 250_000L, 0), slab(250_001, 500_000L, 5),
                slab(500_001, 1_000_000L, 20), slab(1_000_001, null, 30));
    }

    private IncomeTaxConfig cfg(long stdDed, long rebate, long ceiling, boolean relief) {
        IncomeTaxConfig c = new IncomeTaxConfig();
        c.setStandardDeduction(BigDecimal.valueOf(stdDed));
        c.setRebateMax(BigDecimal.valueOf(rebate));
        c.setRebateCeiling(BigDecimal.valueOf(ceiling));
        c.setRebateBasis("TAXABLE");
        c.setMarginalRelief(relief);
        c.setCessPercent(new BigDecimal("4.00"));
        return c;
    }

    private IncomeTaxConfig newConfig() { return cfg(75_000, 60_000, 1_200_000, true); }
    private IncomeTaxConfig oldConfig() { return cfg(50_000, 12_500,   500_000, false); }

    private TaxCalculationResult run(TaxCalculationService svc, double gross, String regime) {
        TaxDeclaration none = new TaxDeclaration();
        return svc.calculate(gross, regime, none, gross * 0.40, gross * 0.20);
    }

    @ParameterizedTest(name = "NEW regime · gross ₹{0} · DB path == literal path")
    @DisplayName("NEW regime: configured rates reproduce the hardcoded engine exactly")
    @ValueSource(doubles = {
            300_000, 600_000, 900_000, 1_200_000,
            1_250_000, 1_275_000, 1_300_000,   // the band the old page got wrong
            1_400_000, 1_600_000, 2_500_000, 5_000_000
    })
    void newRegimeParity(double gross) {
        TaxCalculationResult literal    = run(bare(),       gross, "NEW_REGIME");
        TaxCalculationResult fromConfig = run(configured(), gross, "NEW_REGIME");

        assertThat(fromConfig.getAnnualTax()).isEqualByComparingTo(literal.getAnnualTax());
        assertThat(fromConfig.getMonthlyTds()).isEqualByComparingTo(literal.getMonthlyTds());
        assertThat(fromConfig.getAnnualTaxableIncome()).isEqualByComparingTo(literal.getAnnualTaxableIncome());
    }

    @ParameterizedTest(name = "OLD regime · gross ₹{0} · DB path == literal path")
    @DisplayName("OLD regime: configured rates reproduce the hardcoded engine exactly")
    @ValueSource(doubles = { 300_000, 500_000, 700_000, 900_000, 1_200_000, 2_000_000 })
    void oldRegimeParity(double gross) {
        TaxCalculationResult literal    = run(bare(),       gross, "OLD_REGIME");
        TaxCalculationResult fromConfig = run(configured(), gross, "OLD_REGIME");

        assertThat(fromConfig.getAnnualTax()).isEqualByComparingTo(literal.getAnnualTax());
        assertThat(fromConfig.getMonthlyTds()).isEqualByComparingTo(literal.getMonthlyTds());
        assertThat(fromConfig.getAnnualTaxableIncome()).isEqualByComparingTo(literal.getAnnualTaxableIncome());
    }
}
