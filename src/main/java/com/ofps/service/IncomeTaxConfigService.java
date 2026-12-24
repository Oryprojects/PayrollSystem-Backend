package com.ofps.service;

import com.ofps.model.IncomeTaxConfig;
import com.ofps.model.IncomeTaxDeduction;
import com.ofps.model.IncomeTaxSlab;
import com.ofps.repository.IncomeTaxConfigRepository;
import com.ofps.repository.IncomeTaxSlabRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Reads and edits the income-tax ladder and its surrounding scalars.
 *
 * <p>The slab validation here is deliberately identical in spirit to {@link PtSlabService}
 * (QA bug TAX-003): every rule runs BEFORE anything is written, and the replace is
 * {@code @Transactional}, so a rejected ladder leaves the stored one byte-for-byte intact.
 * Losing the original configuration on a failed save is worse than accepting a bad one —
 * this is the table that decides everyone's TDS.
 */
@Service
@RequiredArgsConstructor
public class IncomeTaxConfigService {

    private final IncomeTaxSlabRepository slabRepo;
    private final IncomeTaxConfigRepository configRepo;
    private final com.ofps.repository.IncomeTaxDeductionRepository deductionRepo;
    private final TaxYearLockService yearLock;
    private final TaxAuditService audit;

    public static final String NEW_REGIME = "NEW";
    public static final String OLD_REGIME = "OLD";

    /** Apr–Mar financial year label for a date, e.g. 2026-07-27 → "2026-27". */
    public static String financialYearOf(LocalDate date) {
        int y = date.getYear();
        return (date.getMonthValue() >= 4)
                ? y + "-" + String.valueOf(y + 1).substring(2)
                : (y - 1) + "-" + String.valueOf(y).substring(2);
    }

    /** The financial year after this one, e.g. "2026-27" → "2027-28". */
    public static String nextFinancialYear(String financialYear) {
        int start = Integer.parseInt(financialYear.trim().substring(0, 4));
        return (start + 1) + "-" + String.valueOf(start + 2).substring(2);
    }

    /** Normalises "NEW_REGIME"/"new" → "NEW" so callers can pass either spelling. */
    public static String normaliseRegime(String regime) {
        if (regime == null) return NEW_REGIME;
        String r = regime.trim().toUpperCase();
        if (r.startsWith("OLD")) return OLD_REGIME;
        return NEW_REGIME;
    }

    public List<IncomeTaxSlab> getSlabs(String regime, String financialYear) {
        return slabRepo.findByRegimeAndFinancialYearAndActiveOrderByMinIncomeAsc(
                normaliseRegime(regime), financialYear, true);
    }

    /**
     * The year whose rates actually apply for {@code financialYear}: that year if it has been
     * configured, otherwise the most recent configured year before it.
     *
     * <p>Rates carry forward until a new Finance Act is entered — FY 2026-27 runs on FY
     * 2025-26's rates until someone sets new ones. Without this the engine silently fell
     * back to its hardcoded literals the moment the calendar rolled into an unconfigured
     * year, so an admin's edits appeared to save but changed no payslip.
     */
    public String effectiveYear(String financialYear) {
        if (!getSlabs(NEW_REGIME, financialYear).isEmpty()) return financialYear;
        return slabRepo.findDistinctFinancialYears().stream()
                .filter(y -> y.compareTo(financialYear) <= 0)   // never borrow a FUTURE year's rates
                .findFirst()                                     // query returns newest first
                .orElse(financialYear);
    }

    public IncomeTaxConfig getConfig(String regime, String financialYear) {
        return configRepo.findByRegimeAndFinancialYear(normaliseRegime(regime), financialYear)
                .orElse(null);
    }

    /**
     * Whether the next financial year is close enough to be worth offering.
     *
     * <p>Only in the last quarter of the current one — January to March. The Union Budget is
     * presented on 1 February and the new rates take effect the following 1 April, so that is
     * the window in which "enter next year's rates" is a real task. Outside it there is no
     * Finance Act to enter and the extra option is just a year nobody can say anything true
     * about yet.
     *
     * <p>An earlier build offered the next year permanently. That was a workaround for a
     * mistake rather than a feature: editing a paid year used to be blocked outright, so the
     * future year was the only place an Edit button could exist. The block became a
     * confirmation ({@link TaxYearLockService#assertEditable}), which removed the need — but
     * the workaround outlived it.
     */
    static boolean nextYearIsInSight(LocalDate today) {
        return today.getMonthValue() <= 3;   // Jan–Mar: the closing quarter of the Apr–Mar year
    }

    /**
     * The years offerable in the selector: every year that has rates configured, the current
     * year, and — only in the closing quarter — the year about to begin.
     *
     * <p>A year already carrying rates is always listed even outside that window, so rates
     * entered ahead of time stay reachable.
     */
    public List<String> availableYears() {
        return availableYears(LocalDate.now());
    }

    List<String> availableYears(LocalDate today) {
        java.util.SortedSet<String> years =
                new java.util.TreeSet<>(java.util.Comparator.reverseOrder());
        years.addAll(slabRepo.findDistinctFinancialYears());
        String current = financialYearOf(today);
        years.add(current);
        if (nextYearIsInSight(today)) years.add(nextFinancialYear(current));
        return List.copyOf(years);
    }

    /** The regime applied to an employee who never declared a choice. */
    public String defaultRegime(String financialYear) {
        return configRepo.findByFinancialYear(financialYear).stream()
                .filter(c -> Boolean.TRUE.equals(c.getDefaultRegime()))
                .map(IncomeTaxConfig::getRegime)
                .findFirst()
                .orElse(NEW_REGIME);
    }

    // ── Editing ───────────────────────────────────────────────────────────────

    @Transactional
    public List<IncomeTaxSlab> replaceSlabs(String regime, String financialYear,
                                            List<IncomeTaxSlab> incoming, String actor,
                                            boolean acknowledgedPaidYear) {
        String r = normaliseRegime(regime);
        yearLock.assertEditable(financialYear, acknowledgedPaidYear);  // throws BEFORE any write
        validateLadder(incoming);                                      // throws BEFORE any write
        boolean paidYear = yearLock.isLocked(financialYear);

        List<IncomeTaxSlab> existing =
                slabRepo.findByRegimeAndFinancialYearAndActiveOrderByMinIncomeAsc(r, financialYear, true);
        // Snapshot the old ladder for the audit trail before the rows are removed.
        List<IncomeTaxSlab> before = List.copyOf(existing);
        slabRepo.deleteAll(existing);

        incoming.forEach(s -> {
            s.setId(null);
            s.setRegime(r);
            s.setFinancialYear(financialYear);
            s.setActive(true);
            s.setCreatedAt(LocalDateTime.now());
        });
        List<IncomeTaxSlab> saved = slabRepo.saveAll(incoming);
        audit.recordIncomeTaxLadder(r, financialYear, before, saved, actor, paidYear);
        return saved;
    }

    @Transactional
    public IncomeTaxConfig saveConfig(String regime, String financialYear,
                                      IncomeTaxConfig incoming, String actor,
                                      boolean acknowledgedPaidYear) {
        String r = normaliseRegime(regime);
        yearLock.assertEditable(financialYear, acknowledgedPaidYear);
        validateConfig(incoming);
        boolean paidYear = yearLock.isLocked(financialYear);

        IncomeTaxConfig existing = configRepo.findByRegimeAndFinancialYear(r, financialYear)
                .orElse(null);
        // Copy the previous values out before they are overwritten in place, otherwise the
        // audit diff compares the entity against itself and every change reads as "no change".
        IncomeTaxConfig before = existing == null ? null : copyOf(existing);

        IncomeTaxConfig cfg = existing == null ? new IncomeTaxConfig() : existing;
        cfg.setRegime(r);
        cfg.setFinancialYear(financialYear);
        cfg.setStandardDeduction(incoming.getStandardDeduction());
        cfg.setRebateMax(incoming.getRebateMax());
        cfg.setRebateCeiling(incoming.getRebateCeiling());
        cfg.setRebateBasis(incoming.getRebateBasis() == null ? "TAXABLE"
                : incoming.getRebateBasis().trim().toUpperCase());
        cfg.setMarginalRelief(Boolean.TRUE.equals(incoming.getMarginalRelief()));
        cfg.setCessPercent(incoming.getCessPercent());
        cfg.setUpdatedBy(actor);
        cfg.setUpdatedAt(LocalDateTime.now());
        IncomeTaxConfig saved = configRepo.save(cfg);
        audit.recordIncomeTaxConfig(r, financialYear, before, saved, actor, paidYear);
        return saved;
    }

    /** Field-by-field copy used only to snapshot pre-edit values for the audit diff. */
    private IncomeTaxConfig copyOf(IncomeTaxConfig c) {
        IncomeTaxConfig s = new IncomeTaxConfig();
        s.setRegime(c.getRegime());
        s.setFinancialYear(c.getFinancialYear());
        s.setStandardDeduction(c.getStandardDeduction());
        s.setRebateMax(c.getRebateMax());
        s.setRebateCeiling(c.getRebateCeiling());
        s.setRebateBasis(c.getRebateBasis());
        s.setMarginalRelief(c.getMarginalRelief());
        s.setCessPercent(c.getCessPercent());
        s.setDefaultRegime(c.getDefaultRegime());
        return s;
    }

    /**
     * Make one regime THE default for a year. Exactly one may hold it, so the others are
     * cleared in the same transaction — two defaults would make an undeclared employee's
     * tax depend on row order.
     *
     * <p>This changes only who gets the default. An employee who explicitly declared a
     * regime keeps it; overwriting a declared choice from a settings screen would be a
     * compliance problem, not a convenience.
     */
    @Transactional
    public void setDefaultRegime(String regime, String financialYear, String actor,
                                 boolean acknowledgedPaidYear) {
        String r = normaliseRegime(regime);
        yearLock.assertEditable(financialYear, acknowledgedPaidYear);
        List<IncomeTaxConfig> all = configRepo.findByFinancialYear(financialYear);
        if (all.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No tax configuration exists for " + financialYear + " yet.");
        }
        for (IncomeTaxConfig c : all) {
            c.setDefaultRegime(c.getRegime().equals(r));
            c.setUpdatedBy(actor);
            c.setUpdatedAt(LocalDateTime.now());
        }
        configRepo.saveAll(all);
        audit.recordDefaultRegime(r, financialYear, actor, yearLock.isLocked(financialYear));
    }

    // ── Old-Regime deduction limits ───────────────────────────────────────────

    /**
     * The year whose deduction limits apply — that year if configured, else the most recent
     * configured earlier year. Same carry-forward rule as {@link #effectiveYear}, and present
     * for the same reason: an unconfigured year must not silently mean "no limits at all".
     */
    public String effectiveDeductionYear(String financialYear) {
        if (!deductionRepo.findByFinancialYearAndActiveOrderByDisplayOrderAsc(financialYear, true)
                .isEmpty()) {
            return financialYear;
        }
        return deductionRepo.findDistinctFinancialYears().stream()
                .filter(y -> y.compareTo(financialYear) <= 0)
                .findFirst()
                .orElse(financialYear);
    }

    public List<IncomeTaxDeduction> getDeductions(String financialYear) {
        return deductionRepo.findByFinancialYearAndActiveOrderByDisplayOrderAsc(
                effectiveDeductionYear(financialYear), true);
    }

    /**
     * Replace a year's deduction limits wholesale.
     *
     * <p>Same contract as the slab ladder: the year guard and every invariant run BEFORE the
     * delete, inside the transaction, so a rejected edit leaves the stored limits byte-for-byte
     * intact (QA bug TAX-003). Writes to the year selected, not the year being inherited from.
     */
    @Transactional
    public List<IncomeTaxDeduction> replaceDeductions(String financialYear,
                                                      List<IncomeTaxDeduction> incoming,
                                                      String actor, boolean acknowledgedPaidYear) {
        yearLock.assertEditable(financialYear, acknowledgedPaidYear);
        validateDeductions(incoming);
        boolean paidYear = yearLock.isLocked(financialYear);

        List<IncomeTaxDeduction> existing =
                deductionRepo.findByFinancialYearAndActiveOrderByDisplayOrderAsc(financialYear, true);
        List<IncomeTaxDeduction> before = List.copyOf(existing);
        deductionRepo.deleteAll(existing);

        int order = 1;
        for (IncomeTaxDeduction d : incoming) {
            d.setId(null);
            d.setFinancialYear(financialYear);
            d.setSection(d.getSection().trim().toUpperCase());
            d.setActive(true);
            d.setDisplayOrder(order++);
            d.setUpdatedBy(actor);
            d.setUpdatedAt(LocalDateTime.now());
        }
        List<IncomeTaxDeduction> saved = deductionRepo.saveAll(incoming);
        audit.recordDeductionLimits(financialYear, before, saved, actor, paidYear);
        return saved;
    }

    /**
     * A deduction limit is a much simpler object than a slab ladder — no ordering, no
     * contiguity — so only three things can be wrong with it.
     */
    void validateDeductions(List<IncomeTaxDeduction> rows) {
        if (rows == null) throw reject("Deduction limits are required.");

        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            IncomeTaxDeduction d = rows.get(i);
            String label = "Row " + (i + 1);

            if (d.getSection() == null || d.getSection().isBlank()) {
                throw reject(label + ": a section code is required (for example 80C).");
            }
            String code = d.getSection().trim().toUpperCase();
            if (!seen.add(code)) {
                throw reject("Section " + code + " appears more than once — each section may "
                        + "only have one limit, otherwise which one applies depends on row order.");
            }
            // A NULL limit means "no cap" and is legitimate (80E). A negative one is not.
            if (d.getLimitAmount() != null && d.getLimitAmount().signum() < 0) {
                throw reject(label + " (" + code + "): the limit cannot be negative. "
                        + "Leave it blank for no upper limit.");
            }
            if (d.getLabel() == null || d.getLabel().isBlank()) {
                throw reject(label + " (" + code + "): a name is required.");
            }
        }
    }

    // ── Validation (TAX-003) ──────────────────────────────────────────────────

    /**
     * Six invariants, all checked before any write. Gaps are rejected as firmly as
     * overlaps: a gap is the quieter defect — nothing errors, a band of income simply
     * matches no slab and is taxed at zero — and it comes from the identical careless edit.
     */
    void validateLadder(List<IncomeTaxSlab> slabs) {
        // SLAB-1
        if (slabs == null || slabs.isEmpty()) {
            throw reject("A tax regime needs at least one slab.");
        }

        for (int i = 0; i < slabs.size(); i++) {
            IncomeTaxSlab s = slabs.get(i);
            String label = "Slab " + (i + 1);

            if (s.getMinIncome() == null) throw reject(label + ": 'from' amount is required.");
            if (s.getMinIncome().signum() < 0) throw reject(label + ": 'from' cannot be negative.");
            // SLAB-2 — inverted band
            if (s.getMaxIncome() != null && s.getMaxIncome().compareTo(s.getMinIncome()) <= 0) {
                throw reject(label + ": 'to' (" + s.getMaxIncome() + ") must be greater than 'from' ("
                        + s.getMinIncome() + ").");
            }
            // SLAB-6 — rate sanity
            if (s.getRatePercent() == null) throw reject(label + ": tax rate is required.");
            if (s.getRatePercent().signum() < 0
                    || s.getRatePercent().compareTo(BigDecimal.valueOf(100)) > 0) {
                throw reject(label + ": tax rate must be between 0 and 100 (got "
                        + s.getRatePercent() + ").");
            }
        }

        List<IncomeTaxSlab> sorted = slabs.stream()
                .sorted((a, b) -> a.getMinIncome().compareTo(b.getMinIncome()))
                .toList();

        // SLAB-3 — must start at zero or income below the floor is taxed at nothing
        if (sorted.get(0).getMinIncome().signum() != 0) {
            throw reject("The first slab must start at 0 — as written, income below "
                    + sorted.get(0).getMinIncome() + " would match no slab and be taxed at nothing.");
        }

        // SLAB-4 — exactly one open-ended band, and it must be the highest
        long openEnded = sorted.stream().filter(s -> s.getMaxIncome() == null).count();
        if (openEnded == 0) {
            throw reject("The highest slab must be open-ended (no upper limit), "
                    + "otherwise income above it is taxed at nothing.");
        }
        if (openEnded > 1) {
            throw reject("Only one slab may be open-ended; " + openEnded + " are.");
        }
        if (sorted.get(sorted.size() - 1).getMaxIncome() != null) {
            throw reject("The open-ended slab must be the highest one.");
        }

        // SLAB-5 — contiguous. This is the check that catches the reported TAX-003 overlap.
        for (int i = 0; i < sorted.size() - 1; i++) {
            IncomeTaxSlab cur  = sorted.get(i);
            IncomeTaxSlab next = sorted.get(i + 1);
            BigDecimal expected = cur.getMaxIncome().add(BigDecimal.ONE);
            int cmp = next.getMinIncome().compareTo(expected);
            if (cmp < 0) {
                throw reject("Tax slab overlap detected — a slab ends at " + cur.getMaxIncome()
                        + " but the next starts at " + next.getMinIncome()
                        + ". Income in between would match two slabs.");
            }
            if (cmp > 0) {
                throw reject("Gap between slabs — nothing covers " + expected + " to "
                        + next.getMinIncome().subtract(BigDecimal.ONE)
                        + ", so that income would be taxed at nothing.");
            }
        }
    }

    void validateConfig(IncomeTaxConfig c) {
        if (c == null) throw reject("Tax configuration is required.");
        if (c.getStandardDeduction() == null || c.getStandardDeduction().signum() < 0) {
            throw reject("Standard deduction must be zero or more.");
        }
        if (c.getRebateMax() == null || c.getRebateMax().signum() < 0) {
            throw reject("§87A rebate must be zero or more.");
        }
        if (c.getRebateCeiling() == null || c.getRebateCeiling().signum() < 0) {
            throw reject("§87A rebate ceiling must be zero or more.");
        }
        if (c.getCessPercent() == null || c.getCessPercent().signum() < 0
                || c.getCessPercent().compareTo(BigDecimal.valueOf(100)) > 0) {
            throw reject("Cess must be between 0 and 100.");
        }
        String basis = c.getRebateBasis() == null ? "" : c.getRebateBasis().trim().toUpperCase();
        if (!basis.equals("TAXABLE") && !basis.equals("GROSS")) {
            throw reject("Rebate basis must be TAXABLE or GROSS.");
        }
    }

    private ResponseStatusException reject(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
