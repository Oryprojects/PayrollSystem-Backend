package com.ofps.service;

import com.ofps.dto.HraWorking;
import com.ofps.dto.TaxCalculationResult;
import com.ofps.model.TaxDeclaration;
import org.springframework.stereotype.Service;

/**
 * Regime-aware income tax calculator (FY 2025-26 / AY 2026-27).
 *
 * NEW REGIME slabs (FY 2025-26, post Budget 2025):
 *   0 – 4 L    → 0%
 *   4 – 8 L    → 5%
 *   8 – 12 L   → 10%
 *   12 – 16 L  → 15%
 *   16 – 20 L  → 20%
 *   20 – 24 L  → 25%
 *   > 24 L     → 30%
 *   Standard deduction: ₹75,000
 *   Rebate 87A: up to ₹60,000 where taxable income ≤ ₹12,00,000,
 *   with marginal relief just above ₹12L (tax payable capped at income − ₹12L).
 *
 * OLD REGIME slabs (unchanged):
 *   0 – 2.5 L → 0%
 *   2.5 – 5 L → 5%
 *   5 – 10 L  → 20%
 *   > 10 L    → 30%
 *   Standard deduction: ₹50,000
 *   Rebate 87A: ₹12,500 where taxable income ≤ ₹5 L
 *   Deductions: 80C (≤1.5L), 80D (≤25K), HRA, 80CCD(1B) NPS (≤50K), 24(b) (≤2L), 80E
 *
 * Both: health & education cess 4% on tax after rebate. Monthly TDS = annual ÷ 12.
 */
@Service
public class TaxCalculationService {

    /**
     * Editable rates, when configured. Optional on purpose: this service is constructed
     * bare in unit tests, and a missing/empty configuration must never mean "no tax" — it
     * falls back to the literals below, which are the FY 2025-26 statutory values and the
     * behaviour {@code TaxCalculationCharacterizationTest} pins.
     *
     * <p>{@code IncomeTaxDbParityTest} asserts the two paths produce identical figures, so
     * the database path is a swap of storage, not of arithmetic.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private IncomeTaxConfigService taxConfigService;

    /**
     * A complete configured rate set — ladder AND scalars, resolved for the same year.
     *
     * <p>They are resolved together on purpose. Taking the standard deduction from the
     * database while falling back to hardcoded slabs (or vice versa) produces a hybrid that
     * matches neither source and is nobody's intended rates; an early version of this did
     * exactly that when the calendar rolled into an unconfigured financial year.
     */
    private record RateSet(java.util.List<com.ofps.model.IncomeTaxSlab> slabs,
                           com.ofps.model.IncomeTaxConfig config) {
        boolean usable() { return slabs != null && !slabs.isEmpty() && config != null; }
    }

    /** Configured rates for the regime, or an unusable set meaning "use the literals". */
    private RateSet rateSet(boolean isNew) {
        // Slabs and config are global: read once per request/payroll computation, not once per employee per use.
        return com.ofps.common.ConfigScope.memo("tax.rateSet." + isNew, () -> loadRateSet(isNew));
    }

    private RateSet loadRateSet(boolean isNew) {
        if (taxConfigService == null) return new RateSet(java.util.List.of(), null);
        try {
            String regime = isNew ? IncomeTaxConfigService.NEW_REGIME : IncomeTaxConfigService.OLD_REGIME;
            String fy = taxConfigService.effectiveYear(
                    IncomeTaxConfigService.financialYearOf(java.time.LocalDate.now()));
            return new RateSet(taxConfigService.getSlabs(regime, fy),
                               taxConfigService.getConfig(regime, fy));
        } catch (Exception e) {
            return new RateSet(java.util.List.of(), null);   // never let a lookup failure block payroll
        }
    }

    /**
     * The most that may be declared under a section this financial year: the configured cap, or - when no row is configured
     * - the Finance Act FY 2025-26 figure this replaced, because a missing row must never silently mean "uncapped". A
     * configured row with a NULL limit genuinely means no upper limit (80E education-loan interest); so does a section that
     * has no fallback. {@code null} = no limit.
     *
     * <p>The tax uses this ({@link #capped}) and the declaration screen and its save use the same figure, so what the page
     * says the limit is and what the tax counts cannot differ.
     */
    public Double declarationLimit(String section) {
        java.math.BigDecimal configured = deductionLimit(section);
        if (configured != null) return configured.doubleValue();
        if (hasConfiguredRow(section)) return null;      // configured as uncapped
        return switch (section.toUpperCase(java.util.Locale.ENGLISH)) {
            case "80C"     -> 1_50_000.0;
            case "80D"     -> 25_000.0;
            case "80CCD1B" -> 50_000.0;
            case "24B"     -> 2_00_000.0;
            default        -> null;                      // 80E: no ceiling
        };
    }

    /** Employer NPS under 80CCD(2) - the New regime's only investment deduction - counts up to this share of basic salary. */
    public static final double EMPLOYER_NPS_SHARE_OF_BASIC = 0.10;

    /**
     * The most employer NPS the tax counts for someone whose annual basic salary is {@code annualBasic}, in whole rupees rounded
     * down so an amount at the stated limit is never above the exact share. {@code null} when there is no basic to take a share of.
     * The engine applies {@link #EMPLOYER_NPS_SHARE_OF_BASIC} to the same figure, and the declaration screen and its save use this.
     */
    public Double employerNpsLimit(java.math.BigDecimal annualBasic) {
        if (annualBasic == null || annualBasic.signum() <= 0) return null;
        return annualBasic.multiply(java.math.BigDecimal.valueOf(EMPLOYER_NPS_SHARE_OF_BASIC))
                .setScale(0, java.math.RoundingMode.FLOOR).doubleValue();
    }

    /** What the employee declared, capped at the section's limit (see {@link #declarationLimit}). */
    private double capped(java.math.BigDecimal declared, String section) {
        double value = nvl(declared);
        Double limit = declarationLimit(section);
        return limit == null ? value : Math.min(value, limit);
    }

    private java.util.List<com.ofps.model.IncomeTaxDeduction> deductionRows() {
        return com.ofps.common.ConfigScope.memo("tax.deductionRows", this::loadDeductionRows);
    }

    private java.util.List<com.ofps.model.IncomeTaxDeduction> loadDeductionRows() {
        if (taxConfigService == null) return java.util.List.of();
        try {
            return taxConfigService.getDeductions(
                    IncomeTaxConfigService.financialYearOf(java.time.LocalDate.now()));
        } catch (Exception e) {
            return java.util.List.of();
        }
    }

    private java.math.BigDecimal deductionLimit(String section) {
        // findFirst() AFTER filtering, then map — not the other way round. Mapping to
        // getLimitAmount() first puts a null into the stream, and Stream.findFirst() throws
        // NullPointerException on a null element. An uncapped section (80E) is seeded with
        // exactly that null, so the wrong order crashes the tax engine for every old-regime
        // employee rather than returning "no cap".
        return deductionRows().stream()
                .filter(d -> section.equalsIgnoreCase(d.getSection()))
                .findFirst()
                .map(com.ofps.model.IncomeTaxDeduction::getLimitAmount)
                .orElse(null);
    }

    private boolean hasConfiguredRow(String section) {
        return deductionRows().stream().anyMatch(d -> section.equalsIgnoreCase(d.getSection()));
    }

    /** Configured standard deduction, used only when the whole rate set is usable. */
    private double configuredStandardDeduction(boolean isNew, double fallback) {
        RateSet rs = rateSet(isNew);
        return (rs.usable() && rs.config().getStandardDeduction() != null)
                ? rs.config().getStandardDeduction().doubleValue()
                : fallback;
    }

    /**
     * Walk a configured ladder, then apply §87A and (if enabled) marginal relief.
     * Mirrors the hardcoded methods exactly — same banding, same rebate, same relief.
     */
    private double slabTaxFromConfig(double taxableIncome,
                                     java.util.List<com.ofps.model.IncomeTaxSlab> slabs,
                                     com.ofps.model.IncomeTaxConfig cfg) {
        double tax = 0;
        for (com.ofps.model.IncomeTaxSlab s : slabs) {
            double min = s.getMinIncome().doubleValue();
            // A slab covers [min, max] inclusive, so min is the FIRST rupee taxed at this
            // rate — the band therefore starts one rupee below it. Measuring from `min`
            // instead makes every band a rupee too narrow, which the parity gate caught as
            // ₹319,799 against the engine's ₹319,800 at a ₹25 L salary.
            double lower = min > 0 ? min - 1 : 0;
            double upper = s.getMaxIncome() != null ? s.getMaxIncome().doubleValue() : Double.MAX_VALUE;
            if (taxableIncome <= lower) continue;
            double band = Math.min(taxableIncome, upper) - lower;
            if (band > 0) tax += band * (s.getRatePercent().doubleValue() / 100.0);
        }

        double ceiling = cfg.getRebateCeiling().doubleValue();
        double maxRebate = cfg.getRebateMax().doubleValue();
        // rebate_basis is stored because the engine and the old page measured this against
        // different quantities; here it is an explicit, single answer.
        double basis = taxableIncome;   // TAXABLE — GROSS is handled by the caller's input
        if (basis <= ceiling) {
            tax = Math.max(0, tax - maxRebate);
        } else if (Boolean.TRUE.equals(cfg.getMarginalRelief())) {
            tax = Math.min(tax, basis - ceiling);
        }
        return tax;
    }

    // ── Public entry point ────────────────────────────────────────────────────

    /**
     * @param annualGross   Annual gross salary (before any deductions)
     * @param regime        "OLD_REGIME" or "NEW_REGIME"
     * @param declaration   Employee's investment declaration (may be null)
     * @param annualBasic   Annual basic salary (for HRA and 80CCD(2) cap)
     * @param annualHRA     Annual HRA received (for HRA exemption in old regime)
     */
    public TaxCalculationResult calculate(
            double annualGross,
            String regime,
            TaxDeclaration declaration,
            double annualBasic,
            double annualHRA) {
        return compute(annualGross, regime, declaration, annualBasic, annualHRA, true);
    }

    /**
     * @param compareMetro when true and an HRA working exists, also work out the Monthly TDS the OTHER metro setting would
     *                     give (one extra pass with {@code compareMetro=false}, so it cannot recurse).
     */
    private TaxCalculationResult compute(
            double annualGross,
            String regime,
            TaxDeclaration declaration,
            double annualBasic,
            double annualHRA,
            boolean compareMetro) {

        boolean isNew = !"OLD_REGIME".equalsIgnoreCase(regime);
        String effectiveRegime = isNew ? "NEW_REGIME" : "OLD_REGIME";

        double standardDeduction;
        double hraExemption         = 0;
        HraWorking hraWorking       = null;
        double totalChapter6Deductions = 0;
        double taxableIncome;

        if (isNew) {
            standardDeduction = configuredStandardDeduction(true, 75_000);
            taxableIncome = Math.max(0, annualGross - standardDeduction);

            // Only 80CCD(2) — employer NPS contribution — is allowed in new regime
            if (declaration != null && declaration.getEmployerNps80ccd2() != null) {
                double empNps = Math.min(
                        nvl(declaration.getEmployerNps80ccd2()),
                        annualBasic * EMPLOYER_NPS_SHARE_OF_BASIC);   // cap = 10% of basic+DA
                taxableIncome = Math.max(0, taxableIncome - empNps);
                totalChapter6Deductions = empNps;
            }

        } else {
            // ── OLD REGIME ────────────────────────────────────────────────────
            standardDeduction = configuredStandardDeduction(false, 50_000);
            taxableIncome = Math.max(0, annualGross - standardDeduction);

            if (declaration != null) {
                // Caps come from income_tax_deductions, falling back to the Finance Act
                // FY 2025-26 figures if nothing is configured. They were literals here until
                // a raise to the 80C limit meant editing this line and deploying.
                double c80C  = capped(declaration.getSection80c(),  "80C");
                double c80D  = capped(declaration.getSection80d(),  "80D");
                double nps   = capped(declaration.getNps80ccd(),    "80CCD1B");
                double hl24b = capped(declaration.getHomeLoanInterest24b(), "24B");
                double edu   = capped(declaration.getSection80e(),  "80E");
                double other = nvl(declaration.getOtherDeductions());

                // HRA exemption = min(actual HRA, 50/40% of basic, rent − 10% of basic)
                double monthlyRent = nvl(declaration.getHraRentPaid());
                if (monthlyRent > 0 && annualHRA > 0) {
                    double annualRent  = monthlyRent * 12;
                    boolean metro      = Boolean.TRUE.equals(declaration.getIsMetroCity());
                    double pctBasic    = annualBasic * (metro ? 0.50 : 0.40);
                    double rentMinus10 = Math.max(0, annualRent - annualBasic * 0.10);
                    hraExemption = Math.min(annualHRA, Math.min(pctBasic, rentMinus10));
                    hraWorking = hraWorking(metro, annualHRA, annualBasic, monthlyRent);
                }

                totalChapter6Deductions = c80C + c80D + nps + hl24b + edu + other;
                taxableIncome = Math.max(0,
                        taxableIncome - hraExemption - totalChapter6Deductions);
            }
        }

        // ── Slab tax ──────────────────────────────────────────────────────────
        // Configured rates win; the literals below remain the fallback so a missing
        // configuration can never silently mean "no tax".
        RateSet rates = rateSet(isNew);

        double tax = rates.usable()
                ? slabTaxFromConfig(taxableIncome, rates.slabs(), rates.config())
                : (isNew ? newRegimeTax(taxableIncome) : oldRegimeTax(taxableIncome));

        // Health & education cess (on tax after rebate) — 4% unless configured otherwise.
        double cessRate = (rates.usable() && rates.config().getCessPercent() != null)
                ? rates.config().getCessPercent().doubleValue() / 100.0
                : 0.04;
        double taxWithCess = Math.round(tax * (1 + cessRate));

        double monthlyTds     = Math.round(taxWithCess / 12.0);

        if (hraWorking != null && compareMetro && declaration != null) {
            boolean metroNow = Boolean.TRUE.equals(declaration.getIsMetroCity());
            double otherTds = compute(annualGross, regime, withMetro(declaration, !metroNow), annualBasic, annualHRA, false)
                    .getMonthlyTds().doubleValue();
            hraWorking.setMonthlyTdsIfMetro(rupees(metroNow ? monthlyTds : otherTds));
            hraWorking.setMonthlyTdsIfNonMetro(rupees(metroNow ? otherTds : monthlyTds));
        }
        double effectiveRate  = annualGross > 0
                ? Math.round((taxWithCess / annualGross) * 10000.0) / 100.0
                : 0;

        return new TaxCalculationResult(
                com.ofps.common.Money.of(java.math.BigDecimal.valueOf(Math.round(annualGross))),
                com.ofps.common.Money.of(java.math.BigDecimal.valueOf(Math.round(taxableIncome))),
                com.ofps.common.Money.of(java.math.BigDecimal.valueOf(taxWithCess)),
                com.ofps.common.Money.of(java.math.BigDecimal.valueOf(monthlyTds)),
                effectiveRegime,
                effectiveRate,
                com.ofps.common.Money.of(java.math.BigDecimal.valueOf(standardDeduction)),
                com.ofps.common.Money.of(java.math.BigDecimal.valueOf(totalChapter6Deductions)),
                com.ofps.common.Money.of(java.math.BigDecimal.valueOf(Math.round(hraExemption))),
                hraWorking
        );
    }

    /**
     * The three yearly HRA limits, which one is the smallest, and what each metro setting would give - for the screen
     * (BUG-007). The exemption itself is still worked out in {@link #calculate}; this only describes it.
     */
    static HraWorking hraWorking(boolean metro, double annualHra, double annualBasic, double monthlyRent) {
        double rentMinus10 = Math.max(0, monthlyRent * 12 - annualBasic * 0.10);
        double metroLimit = annualBasic * 0.50;
        double nonMetroLimit = annualBasic * 0.40;
        double pctLimit = metro ? metroLimit : nonMetroLimit;
        double exemption = Math.min(annualHra, Math.min(pctLimit, rentMinus10));

        // Ties go to the plainer reason: the rent itself, then the HRA received, then the percentage of basic.
        String limiting;
        if (rentMinus10 <= annualHra && rentMinus10 <= pctLimit) limiting = HraWorking.RENT_MINUS_10_PCT_BASIC;
        else if (pctLimit < annualHra) limiting = HraWorking.PCT_OF_BASIC;
        else limiting = HraWorking.HRA_RECEIVED;

        // The setting matters only above the rent where "rent minus 10% of basic" overtakes the non-metro limit, and
        // only if that limit is below the HRA received (otherwise the HRA received caps both settings alike).
        Double matters = nonMetroLimit < annualHra ? Math.floor((nonMetroLimit + annualBasic * 0.10) / 12.0) : null;

        return new HraWorking(
                metro,
                rupees(annualHra),
                rupees(rentMinus10),
                metro ? 50 : 40,
                rupees(pctLimit),
                rupees(exemption),
                limiting,
                rupees(Math.min(annualHra, Math.min(metroLimit, rentMinus10))),
                rupees(Math.min(annualHra, Math.min(nonMetroLimit, rentMinus10))),
                null, null,   // monthlyTdsIfMetro / IfNonMetro: filled in by compute() with a second pass
                matters == null ? null : rupees(matters));
    }

    /** A copy of the declaration with only the metro setting changed (the entity is never modified). */
    private static TaxDeclaration withMetro(TaxDeclaration d, boolean metro) {
        TaxDeclaration c = new TaxDeclaration();
        c.setEmployeeId(d.getEmployeeId());
        c.setFinancialYear(d.getFinancialYear());
        c.setRegime(d.getRegime());
        c.setSection80c(d.getSection80c());
        c.setSection80d(d.getSection80d());
        c.setHraRentPaid(d.getHraRentPaid());
        c.setNps80ccd(d.getNps80ccd());
        c.setHomeLoanInterest24b(d.getHomeLoanInterest24b());
        c.setSection80e(d.getSection80e());
        c.setOtherDeductions(d.getOtherDeductions());
        c.setEmployerNps80ccd2(d.getEmployerNps80ccd2());
        c.setIsMetroCity(metro);
        return c;
    }

    private static java.math.BigDecimal rupees(double amount) {
        return com.ofps.common.Money.of(java.math.BigDecimal.valueOf(Math.round(amount)));
    }

    // ── Slab calculators ──────────────────────────────────────────────────────

    /** FY 2025-26 new-regime slab tax with §87A rebate (≤12L) and marginal relief. */
    private double newRegimeTax(double income) {
        double tax = 0;
        double rem = income;

        if (rem > 24_00_000) { tax += (rem - 24_00_000) * 0.30; rem = 24_00_000; }
        if (rem > 20_00_000) { tax += (rem - 20_00_000) * 0.25; rem = 20_00_000; }
        if (rem > 16_00_000) { tax += (rem - 16_00_000) * 0.20; rem = 16_00_000; }
        if (rem > 12_00_000) { tax += (rem - 12_00_000) * 0.15; rem = 12_00_000; }
        if (rem >  8_00_000) { tax += (rem -  8_00_000) * 0.10; rem =  8_00_000; }
        if (rem >  4_00_000) { tax += (rem -  4_00_000) * 0.05; }

        if (income <= 12_00_000) {
            // Rebate u/s 87A: up to ₹60,000 where taxable income ≤ ₹12L
            tax = Math.max(0, tax - 60_000);
        } else {
            // Marginal relief just above ₹12L: tax payable cannot exceed
            // the amount by which income exceeds ₹12,00,000.
            tax = Math.min(tax, income - 12_00_000);
        }

        return tax;
    }

    /** Old-regime slab tax (unchanged) with §87A rebate (₹12,500 where ≤ 5L). */
    private double oldRegimeTax(double income) {
        double tax = 0;
        double rem = income;

        if (rem > 10_00_000) { tax += (rem - 10_00_000) * 0.30; rem = 10_00_000; }
        if (rem >  5_00_000) { tax += (rem -  5_00_000) * 0.20; rem =  5_00_000; }
        if (rem >  2_50_000) { tax += (rem -  2_50_000) * 0.05; }

        // Rebate u/s 87A: up to ₹12,500 where taxable income ≤ ₹5L (full tax at 5L = 12,500)
        if (income <= 5_00_000) tax = Math.max(0, tax - 12_500);

        return tax;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * A declared amount as the tax is worked out on it: nothing declared is 0, and so is a negative figure. A negative amount
     * can only be a typing slip (the screen's number boxes accept "-50000" as text) and saving floors it at 0, so the
     * live preview and the payroll run must treat it as 0 as well - used as it stood, it RAISED taxable income and TDS.
     */
    private double nvl(java.math.BigDecimal v) {
        return v != null ? Math.max(0.0, v.doubleValue()) : 0.0;
    }
}
