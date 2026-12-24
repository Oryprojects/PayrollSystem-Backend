package com.ofps.service;

import com.ofps.model.PtSlab;
import com.ofps.repository.PtSlabRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PtSlabService {

    private final PtSlabRepository repository;
    private final TaxYearLockService yearLock;
    private final TaxAuditService audit;

    private static final String DEFAULT_STATE = "AP";

    /** The Apr–Mar financial year we are in right now. */
    public static String currentFinancialYear() {
        return IncomeTaxConfigService.financialYearOf(LocalDate.now());
    }

    private static String fyOrCurrent(String fy) {
        return (fy == null || fy.isBlank()) ? currentFinancialYear() : fy.trim();
    }

    /**
     * The year whose PT ladder actually applies for {@code financialYear}: that year if it
     * has been configured, otherwise the most recent configured year before it.
     *
     * <p>Identical in spirit to {@link IncomeTaxConfigService#effectiveYear} and present for
     * the same reason. PT rows are keyed by financial year but the service used to read a
     * hardcoded {@code "2025-26"}, so the year was a fiction: the Taxes page could offer a
     * year selector that PT quietly ignored. Resolving the year properly without carry-forward
     * would be worse than the fiction — an unconfigured year matches no slab and
     * {@link #computePtForSalary} returns zero, which is the silent "charged nothing" failure
     * the ladder validation exists to prevent. So: resolve, then fall back, never to a
     * future year.
     */
    public String effectiveYear(String financialYear) {
        String requested = fyOrCurrent(financialYear);
        return com.ofps.common.ConfigScope.memo("pt.effectiveYear." + requested, () -> resolveEffectiveYear(requested));
    }

    private String resolveEffectiveYear(String financialYear) {
        String fy = fyOrCurrent(financialYear);
        if (!rawSlabs(fy).isEmpty()) return fy;
        return repository.findDistinctFinancialYears(DEFAULT_STATE).stream()
            .filter(y -> y.compareTo(fy) <= 0)   // never borrow a FUTURE year's rates
            .findFirst()                         // query returns newest first
            .orElse(fy);
    }

    /** Rows exactly as stored for a year — no carry-forward. */
    private List<PtSlab> rawSlabs(String financialYear) {
        // Memoised per request/payroll computation (a no-op outside one): effectiveYear() and every employee's PT
        // lookup would otherwise each read the same ladder.
        return com.ofps.common.ConfigScope.memo("pt.rawSlabs." + financialYear, () ->
            repository.findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc(
                DEFAULT_STATE, financialYear, true
            ));
    }

    /** The ladder in force for the current financial year. */
    public List<PtSlab> getActiveSlabs() {
        return getActiveSlabs(null);
    }

    public List<PtSlab> getActiveSlabs(String financialYear) {
        return rawSlabs(effectiveYear(financialYear));
    }

    /**
     * Configured years plus the current one, and the next only in the closing quarter — see
     * {@link IncomeTaxConfigService#nextYearIsInSight} for why the window is Jan–Mar.
     */
    public List<String> availableYears() {
        return availableYears(LocalDate.now());
    }

    List<String> availableYears(LocalDate today) {
        java.util.SortedSet<String> years =
                new java.util.TreeSet<>(java.util.Comparator.reverseOrder());
        years.addAll(repository.findDistinctFinancialYears(DEFAULT_STATE));
        String current = IncomeTaxConfigService.financialYearOf(today);
        years.add(current);
        if (IncomeTaxConfigService.nextYearIsInSight(today)) {
            years.add(IncomeTaxConfigService.nextFinancialYear(current));
        }
        return List.copyOf(years);
    }

    @Transactional
    public List<PtSlab> replaceAllSlabs(List<PtSlab> newSlabs) {
        return replaceAllSlabs(newSlabs, null, "system", false);
    }

    /**
     * Replace a year's ladder wholesale.
     *
     * <p>Order matters and is load-bearing: the year lock and every ladder invariant are
     * checked BEFORE the delete, inside the transaction, so a rejected edit leaves the
     * stored ladder byte-for-byte intact (QA bug TAX-003).
     *
     * <p>Note this writes to the year the admin actually selected, not to
     * {@link #effectiveYear} — editing a year that is currently inheriting rates should
     * create that year's own ladder, not silently rewrite the older year everyone else
     * is still inheriting from.
     */
    @Transactional
    public List<PtSlab> replaceAllSlabs(List<PtSlab> newSlabs, String financialYear, String actor,
                                        boolean acknowledgedPaidYear) {
        String fy = fyOrCurrent(financialYear);
        yearLock.assertEditable(fy, acknowledgedPaidYear);
        validateNoGapsOrOverlaps(newSlabs);
        boolean paidYear = yearLock.isLocked(fy);

        List<PtSlab> existing = rawSlabs(fy);
        repository.deleteAll(existing);

        newSlabs.forEach(s -> {
            s.setId(null);
            s.setStateCode(DEFAULT_STATE);
            s.setFinancialYear(fy);
            s.setActive(true);
        });

        List<PtSlab> saved = repository.saveAll(newSlabs);
        audit.recordPtLadder(fy, existing, saved, actor, paidYear);
        return saved;
    }

    public BigDecimal computePtForSalary(BigDecimal grossSalary) {
        return computePtForSalary(grossSalary, null);
    }

    public BigDecimal computePtForSalary(BigDecimal grossSalary, String financialYear) {
        String fy = effectiveYear(financialYear);
        if (com.ofps.common.ConfigScope.active() && grossSalary != null) {
            // Inside a request/payroll computation: load the ladder once and match in memory, with exactly the
            // semantics of PtSlabRepository.findMatchingSlab (min <= salary, max null or >= salary, highest min wins).
            List<PtSlab> ladder = rawSlabs(fy);
            PtSlab best = null;
            for (PtSlab s : ladder) {
                boolean aboveMin = s.getMinSalary() != null && s.getMinSalary().compareTo(grossSalary) <= 0;
                boolean belowMax = s.getMaxSalary() == null || s.getMaxSalary().compareTo(grossSalary) >= 0;
                if (aboveMin && belowMax && (best == null || s.getMinSalary().compareTo(best.getMinSalary()) > 0)) best = s;
            }
            return best == null || best.getMonthlyPt() == null ? BigDecimal.ZERO : best.getMonthlyPt();
        }
        return repository.findMatchingSlab(DEFAULT_STATE, fy, grossSalary)
            .map(PtSlab::getMonthlyPt)
            .orElse(BigDecimal.ZERO);
    }

    /**
     * Validate a whole slab ladder BEFORE anything is written (QA bug TAX-003).
     *
     * <p>A ladder is saved by replacing it wholesale, so validation has to be complete and
     * has to happen first: the caller is {@code @Transactional} and throws out of here
     * before the delete, which is what guarantees a rejected ladder leaves the stored one
     * byte-for-byte intact. TAX-003's second and worse symptom was losing the original
     * configuration on a failed save — validation and atomicity are not independent fixes,
     * either one alone still destroys data.
     *
     * <p>Six invariants. Gaps are rejected as firmly as overlaps: a gap is the quieter
     * defect — nothing errors, a band of salaries simply matches no slab and is charged
     * zero — and it comes from the identical careless edit.
     */
    private void validateNoGapsOrOverlaps(List<PtSlab> slabs) {
        // SLAB-1 — a ladder must exist. Saving an empty one would silently zero PT for everyone.
        if (slabs == null || slabs.isEmpty()) {
            throw reject("Professional tax needs at least one slab.");
        }

        for (int i = 0; i < slabs.size(); i++) {
            PtSlab s = slabs.get(i);
            String label = "Slab " + (i + 1);

            if (s.getMinSalary() == null) {
                throw reject(label + ": 'from' amount is required.");
            }
            if (s.getMinSalary().signum() < 0) {
                throw reject(label + ": 'from' amount cannot be negative.");
            }
            // SLAB-2 — an inverted band (from 5,00,000 to 4,00,000) used to pass unnoticed.
            if (s.getMaxSalary() != null && s.getMaxSalary().compareTo(s.getMinSalary()) <= 0) {
                throw reject(label + ": 'to' (" + s.getMaxSalary() + ") must be greater than "
                        + "'from' (" + s.getMinSalary() + ").");
            }
            // SLAB-6 — a stray decimal must not become a negative or absurd deduction.
            if (s.getMonthlyPt() == null || s.getMonthlyPt().signum() < 0) {
                throw reject(label + ": monthly PT must be zero or more.");
            }
        }

        List<PtSlab> sorted = slabs.stream()
            .sorted((a, b) -> a.getMinSalary().compareTo(b.getMinSalary()))
            .toList();

        // SLAB-3 — the ladder must start at zero, or salaries below the floor match no slab
        // and are charged nothing at all.
        if (sorted.get(0).getMinSalary().signum() != 0) {
            throw reject("The first slab must start at 0 — as written, salaries below "
                    + sorted.get(0).getMinSalary() + " would match no slab and be charged nothing.");
        }

        // SLAB-4 — exactly one open-ended slab, and it has to be the last one. An unbounded
        // band in the middle swallows every salary above it.
        long openEnded = sorted.stream().filter(s -> s.getMaxSalary() == null).count();
        if (openEnded > 1) {
            throw reject("Only one slab may be open-ended (no upper limit); " + openEnded + " are.");
        }
        if (openEnded == 1 && sorted.get(sorted.size() - 1).getMaxSalary() != null) {
            throw reject("The open-ended slab must be the highest one.");
        }

        // SLAB-5 — contiguous: each slab starts exactly one rupee above the previous one's top.
        // This is the check that catches the reported TAX-003 overlap.
        for (int i = 0; i < sorted.size() - 1; i++) {
            PtSlab current = sorted.get(i);
            PtSlab next    = sorted.get(i + 1);

            BigDecimal expectedNext = current.getMaxSalary().add(BigDecimal.ONE);
            int cmp = next.getMinSalary().compareTo(expectedNext);
            if (cmp < 0) {
                throw reject("Tax slab overlap detected — a slab ends at " + current.getMaxSalary()
                        + " but the next starts at " + next.getMinSalary()
                        + ". Salaries in between would match two slabs.");
            }
            if (cmp > 0) {
                throw reject("Gap between slabs — nothing covers "
                        + expectedNext + " to " + next.getMinSalary().subtract(BigDecimal.ONE)
                        + ", so those salaries would be charged nothing.");
            }
        }
    }

    /** 422: the submitted ladder is unusable. Nothing has been written at this point. */
    private ResponseStatusException reject(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
