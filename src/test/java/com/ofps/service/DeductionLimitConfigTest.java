package com.ofps.service;

import com.ofps.model.IncomeTaxDeduction;
import com.ofps.model.TaxDeclaration;
import com.ofps.repository.IncomeTaxConfigRepository;
import com.ofps.repository.IncomeTaxDeductionRepository;
import com.ofps.repository.IncomeTaxSlabRepository;
import com.ofps.dto.TaxCalculationResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Old-Regime deduction limits moved out of Java literals and into editable configuration.
 *
 * <p>They were {@code Math.min(declared, 1_50_000)} and friends inside
 * {@link TaxCalculationService}, and hardcoded a second time in the Taxes page for display.
 * They are Finance Act figures the engine actually applies, so a raise to the 80C limit
 * meant a code change and a deploy.
 *
 * <p>The load-bearing test here is {@link #configuredLimitsMatchTheLiteralsTheyReplaced()}:
 * moving a number from code to a table has to be a change of storage, not of arithmetic.
 */
class DeductionLimitConfigTest {

    private static final String FY = IncomeTaxConfigService.financialYearOf(java.time.LocalDate.now());

    private IncomeTaxDeductionRepository deductionRepo;
    private IncomeTaxConfigService cfgService;

    @BeforeEach
    void setUp() {
        deductionRepo = mock(IncomeTaxDeductionRepository.class);
        cfgService = new IncomeTaxConfigService(
                mock(IncomeTaxSlabRepository.class), mock(IncomeTaxConfigRepository.class),
                deductionRepo, mock(TaxYearLockService.class), mock(TaxAuditService.class));
    }

    private IncomeTaxDeduction row(String section, BigDecimal limit) {
        IncomeTaxDeduction d = new IncomeTaxDeduction();
        d.setSection(section);
        d.setLabel(section + " deduction");
        d.setLimitAmount(limit);
        d.setFinancialYear(FY);
        return d;
    }

    /** The statutory FY 2025-26 set, exactly as the literals had them. */
    private List<IncomeTaxDeduction> statutorySet() {
        return List.of(
                row("80C",     BigDecimal.valueOf(150_000)),
                row("80D",     BigDecimal.valueOf(25_000)),
                row("80CCD1B", BigDecimal.valueOf(50_000)),
                row("24B",     BigDecimal.valueOf(200_000)),
                row("80E",     null));                  // uncapped, deliberately not zero
    }

    private void configured(List<IncomeTaxDeduction> rows) {
        when(deductionRepo.findByFinancialYearAndActiveOrderByDisplayOrderAsc(anyString(), any()))
                .thenReturn(rows);
    }

    private TaxDeclaration bigDeclaration() {
        // Declares far more than every cap, so each limit visibly bites.
        TaxDeclaration d = new TaxDeclaration();
        d.setSection80c(BigDecimal.valueOf(500_000));
        d.setSection80d(BigDecimal.valueOf(100_000));
        d.setNps80ccd(BigDecimal.valueOf(200_000));
        d.setHomeLoanInterest24b(BigDecimal.valueOf(900_000));
        d.setSection80e(BigDecimal.valueOf(80_000));
        return d;
    }

    private TaxCalculationResult calcWith(List<IncomeTaxDeduction> rows) {
        TaxCalculationService engine = new TaxCalculationService();
        if (rows != null) {
            configured(rows);
            ReflectionTestUtils.setField(engine, "taxConfigService", cfgService);
        }
        return engine.calculate(2_000_000, "OLD_REGIME", bigDeclaration(), 800_000, 400_000);
    }

    // ── The parity that makes the move safe ───────────────────────────────────

    @Test
    @DisplayName("configured limits produce exactly what the hardcoded literals did")
    void configuredLimitsMatchTheLiteralsTheyReplaced() {
        TaxCalculationResult fromLiterals = calcWith(null);            // no config → fallback
        TaxCalculationResult fromDatabase = calcWith(statutorySet());  // configured, same values

        assertThat(fromDatabase.getTotalChapter6Deductions())
                .isEqualByComparingTo(fromLiterals.getTotalChapter6Deductions());
        assertThat(fromDatabase.getAnnualTax())
                .isEqualByComparingTo(fromLiterals.getAnnualTax());
        assertThat(fromDatabase.getMonthlyTds())
                .isEqualByComparingTo(fromLiterals.getMonthlyTds());

        // And the caps really did bite: 150000+25000+50000+200000 capped, +80000 uncapped 80E.
        assertThat(fromDatabase.getTotalChapter6Deductions())
                .isEqualByComparingTo(BigDecimal.valueOf(505_000));
    }

    @Test
    @DisplayName("raising the 80C limit changes the tax — the config is genuinely wired in")
    void raisingALimitMovesTheTax() {
        List<IncomeTaxDeduction> raised = new ArrayList<>(statutorySet());
        raised.set(0, row("80C", BigDecimal.valueOf(250_000)));   // 1.5L → 2.5L

        BigDecimal before = calcWith(statutorySet()).getAnnualTax();
        BigDecimal after  = calcWith(raised).getAnnualTax();

        assertThat(after).isLessThan(before);
        // ₹1,00,000 more deducted at the 30% band, plus 4% cess.
        assertThat(before.subtract(after).doubleValue())
                .isCloseTo(100_000 * 0.30 * 1.04, org.assertj.core.data.Offset.offset(1.0));
    }

    @Test
    @DisplayName("a missing section falls back to its statutory cap rather than becoming uncapped")
    void missingSectionIsNotTreatedAsUncapped() {
        // Only 80D is configured; 80C has no row at all.
        TaxCalculationResult r = calcWith(List.of(row("80D", BigDecimal.valueOf(25_000))));

        // 80C must still be capped at the 1.5L fallback, not admit the declared ₹5,00,000.
        // Uncapped-by-omission would silently hand every employee a large deduction.
        assertThat(r.getTotalChapter6Deductions()).isEqualByComparingTo(BigDecimal.valueOf(505_000));
    }

    @Test
    @DisplayName("a NULL limit means uncapped, which is not the same as zero")
    void nullLimitMeansUncapped() {
        List<IncomeTaxDeduction> uncapped80c = new ArrayList<>(statutorySet());
        uncapped80c.set(0, row("80C", null));

        // The full ₹5,00,000 declared under 80C is now allowed.
        assertThat(calcWith(uncapped80c).getTotalChapter6Deductions())
                .isEqualByComparingTo(BigDecimal.valueOf(505_000 - 150_000 + 500_000));

        List<IncomeTaxDeduction> zero80c = new ArrayList<>(statutorySet());
        zero80c.set(0, row("80C", BigDecimal.ZERO));
        assertThat(calcWith(zero80c).getTotalChapter6Deductions())
                .isEqualByComparingTo(BigDecimal.valueOf(505_000 - 150_000));
    }

    // ── Validation, with the TAX-003 guarantee ────────────────────────────────

    @Test
    @DisplayName("a duplicate section is rejected and the stored limits are preserved")
    void duplicateSectionRejectedAndPreserved() {
        List<IncomeTaxDeduction> stored = new ArrayList<>(statutorySet());
        configured(stored);

        assertThatThrownBy(() -> cfgService.replaceDeductions(
                FY, Arrays.asList(row("80C", BigDecimal.valueOf(150_000)),
                                  row("80C", BigDecimal.valueOf(200_000))), "admin", false))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("appears more than once");

        verify(deductionRepo, never()).deleteAll(any());
        verify(deductionRepo, never()).saveAll(any());
        assertThat(cfgService.getDeductions(FY)).hasSize(5);
    }

    @Test
    @DisplayName("a negative limit is rejected — blank, not minus, means no cap")
    void negativeLimitRejected() {
        configured(new ArrayList<>(statutorySet()));
        assertThatThrownBy(() -> cfgService.replaceDeductions(
                FY, List.of(row("80C", BigDecimal.valueOf(-1))), "admin", false))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("cannot be negative");
        verify(deductionRepo, never()).deleteAll(any());
    }

    @Test
    @DisplayName("a blank section code is rejected")
    void blankSectionRejected() {
        configured(new ArrayList<>(statutorySet()));
        assertThatThrownBy(() -> cfgService.replaceDeductions(
                FY, List.of(row("  ", BigDecimal.TEN)), "admin", false))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("section code is required");
    }

    @Test
    @DisplayName("a valid set saves and is written to the selected year")
    void validSetSaves() {
        configured(new ArrayList<>(statutorySet()));
        when(deductionRepo.saveAll(any())).thenAnswer(i -> i.getArgument(0));

        List<IncomeTaxDeduction> incoming = new ArrayList<>(List.of(
                row("80C", BigDecimal.valueOf(200_000)),
                row("80D", BigDecimal.valueOf(50_000))));

        cfgService.replaceDeductions("2027-28", incoming, "admin", false);

        verify(deductionRepo).saveAll(any());
        assertThat(incoming).allSatisfy(d ->
                assertThat(d.getFinancialYear()).isEqualTo("2027-28"));
    }
}
