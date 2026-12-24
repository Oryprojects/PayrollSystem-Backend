package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What an increment that takes effect in the past leaves unpaid.
 *
 * <p>A run that is signed off (APPROVED, PAYMENT_INITIATED or PAID) is not recomputed when someone's CTC changes: its figures
 * are final, and a correction becomes an ARREARS line in a later cycle (ENGINEERING_GUIDE §7). So for every signed-off cycle from
 * the increment's first month on, this works out what the employee would have earned in addition, and where to pay it.
 *
 * <p>The difference is taken from what was ACTUALLY PAID, not by re-running the engine over an old month: the engine's rules have
 * changed within this company's history (the LOP divisor changed on 2026-09-02), so re-simulating a month under today's rules would
 * fold an unrelated rule change into the arrears. The stored earned figure is already after LOP and any joining or leaving cut, so
 * an employee with LOP days in a month simply gets proportionally less, and:
 * <pre>
 *     arrears for a cycle = earned (before adjustments) x (new CTC - old CTC) / CTC the cycle was paid at, to the whole rupee
 * </pre>
 * which is something HR can check on a calculator. The CTC a cycle was paid at is read off its own payroll record (twelve times
 * its full-month gross before any bonus, allowance or arrears), not taken to be the CTC the proposal started from. They are the
 * same unless an earlier raise already made up part of that month: a second raise reaching back over months the first one covered
 * finds those months were paid at the CTC before the first raise, and dividing by today's CTC instead would under-pay it.
 *
 * <p>Two kinds of past month, two kinds of arrears. A month OFPS paid at the old CTC is owed only the DIFFERENCE (the formula
 * above). A month OFPS holds no payroll for (a run that was never made, or one without this person) was either paid some other way
 * at the old CTC, in which case nothing is owed here, or SKIPPED, its salary not paid at all (a company short of money may skip a
 * month): then the whole month at the new CTC is owed. Only HR knows which, so the plan names those months and HR chooses at
 * approval ({@code fullMonths}): each one chosen is owed a FULL month, the Monthly Gross at the new CTC to the whole rupee, with
 * no loss of pay taken off because there is no attendance record to take it from.
 *
 * <p>A month priced under the company's CTC rule is worked in Monthly Gross instead: earned x (new gross - old gross) / gross the
 * month was paid on, each gross being the CTC's under the rule. Under the rule PF and the insurance do not grow with the CTC, so
 * the gross rises faster than the CTC (a 30% raise of 2,63,520 takes 20,000 to 26,286, +31.4%) and the proportion of the CTC would
 * pay too little. A month is priced under the rule when a re-working onto it ({@code SalaryRevision.SOURCE_STRUCTURE_RULE}) covers
 * it, or when the gross it was paid on and the CTC the raise starts from go together under the rule ({@link #pricedUnderTheRule}:
 * staff entered on it from the start). A month before a re-working, or paid with pay = CTC / 12, was priced the old way, in
 * proportion, and keeps the formula above with the proportion of that time.
 *
 * <p>The plan also splits what is owed by financial year, because tax follows the year the money is RECEIVED, not the year it is
 * for, and arrears for an earlier year can qualify the employee for relief under Section 89(1): HR is shown how much belongs to which.
 */
@Service
public class IncrementArrearsService {

    @Autowired private PayrollRecordRepository recordRepository;
    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayableCycles payableCycles;
    @Autowired private PayPeriodCalculator payPeriodCalculator;
    @Autowired private com.ofps.repository.EmployeeRepository employeeRepository;
    /** Optional so a service built by hand in a test needs none: without it no re-working is on record. */
    @Autowired(required = false) private com.ofps.repository.SalaryRevisionRepository revisionRepository;

    /**
     * The employee's re-working under the CTC rule, if it is on record: the month it took effect, and the gross and CTC before it
     * (the proportion months before it were priced on).
     */
    record Reworking(LocalDate from, BigDecimal oldSalary, BigDecimal oldCtc) {
        boolean covers(LocalDate cycleStart) {
            return cycleStart != null && !cycleStart.isBefore(from);
        }
    }

    /**
     * Someone with no re-working of their own (they joined after it) was priced under the rule from the company's re-working on;
     * before any re-working is on record at all, everything was priced the old way.
     */
    Reworking reworkingOf(String employeeId) {
        if (revisionRepository == null || employeeId == null) return null;
        String rule = com.ofps.model.SalaryRevision.SOURCE_STRUCTURE_RULE;
        return revisionRepository.findFirstByEmployeeIdAndSourceAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(
                        employeeId, rule, LocalDate.of(2000, 1, 1))
                .filter(r -> r.getEffectiveFrom() != null)
                .map(r -> new Reworking(r.getEffectiveFrom(), r.getOldSalary(), r.getOldAnnualCtc()))
                .or(() -> revisionRepository.findFirstBySourceAndEffectiveFromIsNotNullOrderByEffectiveFromAsc(rule)
                        .map(r -> new Reworking(r.getEffectiveFrom(), null, null)))
                .orElse(null);
    }

    /** The employee row, for the proportion between gross and CTC; null (CTC = 12 x gross) when there is none. */
    private com.ofps.model.Employee employeeOf(String employeeId) {
        return employeeRepository == null ? null : employeeRepository.findByEmployeeId(employeeId).orElse(null);
    }

    /**
     * One signed-off cycle's share. {@code skipped} is why it contributed nothing, when it did not. {@code paidAt} is the annual CTC
     * the cycle was actually paid at, given only when that is not the CTC the raise starts from (an earlier raise already made up
     * part of the month), so the working can say so.
     */
    public record CycleArrears(LocalDate cycleStart, String payMonth, BigDecimal earned, BigDecimal arrears, String skipped,
                               BigDecimal paidAt, boolean fullMonth) {
        public CycleArrears(LocalDate cycleStart, String payMonth, BigDecimal earned, BigDecimal arrears, String skipped,
                            BigDecimal paidAt) {
            this(cycleStart, payMonth, earned, arrears, skipped, paidAt, false);
        }

        public CycleArrears(LocalDate cycleStart, String payMonth, BigDecimal earned, BigDecimal arrears, String skipped) {
            this(cycleStart, payMonth, earned, arrears, skipped, null, false);
        }
    }

    /**
     * @param cycles   every signed-off cycle from the effective month on that the employee was paid in, oldest first
     * @param total    the sum of what they are owed (never negative)
     * @param payInCycleStart the cycle (its start date) whose pay carries the arrears: the first one that can still take them
     * @param noRecordMonths the pay months from the raise's first month up to now that nothing is paid for, because there is no
     *                       payroll to pay into: no run was made for them in OFPS, or the run has no record for this person. HR can
     *                       choose to pay a whole month for any of them whose salary was skipped (they are then not in this list)
     * @param noRecordCycles the same months as cycle starts, so a screen can offer the choice and the server can check it
     */
    public record Plan(List<CycleArrears> cycles, BigDecimal total, LocalDate payInCycleStart, List<String> noRecordMonths,
                       List<LocalDate> noRecordCycles) {
        public Plan(List<CycleArrears> cycles, BigDecimal total, LocalDate payInCycleStart, List<String> noRecordMonths) {
            this(cycles, total, payInCycleStart, noRecordMonths, List.of());
        }

        public Plan(List<CycleArrears> cycles, BigDecimal total, LocalDate payInCycleStart) {
            this(cycles, total, payInCycleStart, List.of(), List.of());
        }

        public boolean isEmpty() {
            return total.signum() <= 0;
        }

        /** What is owed, by the financial year ("2025-26") of the month it is for, oldest year first. */
        public java.util.Map<String, BigDecimal> byFinancialYear() {
            java.util.Map<String, BigDecimal> out = new java.util.TreeMap<>();
            for (CycleArrears c : cycles) {
                if (c.arrears().signum() > 0) out.merge(CompensationRequestService.financialYearOf(c.cycleStart()), c.arrears(), Money::add);
            }
            return out;
        }

        /** The financial year of the pay month this is paid with: the year it is taxed in. */
        public String payFinancialYear() {
            return CompensationRequestService.financialYearOf(payInCycleStart);
        }

        /** How much of what is owed is for a year EARLIER than the one it is paid in (and may qualify for Section 89(1) relief). */
        public BigDecimal earlierYearAmount() {
            String pay = payFinancialYear();
            BigDecimal sum = Money.zero();
            for (java.util.Map.Entry<String, BigDecimal> e : byFinancialYear().entrySet()) {
                if (e.getKey().compareTo(pay) < 0) sum = Money.add(sum, e.getValue());
            }
            return sum;
        }
    }

    /** The pay months (cycle starts) OFPS holds a payroll record for this person in. */
    public Set<LocalDate> cyclesWithRecord(String employeeId) {
        List<PayrollRecord> records = recordRepository.findByEmployeeId(employeeId);
        if (records.isEmpty()) return Set.of();
        Map<UUID, PayrollRun> runs = runRepository.findAllById(
                records.stream().map(PayrollRecord::getRunId).filter(java.util.Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(PayrollRun::getId, r -> r, (a, b) -> a));
        Set<LocalDate> out = new HashSet<>();
        for (PayrollRecord rec : records) {
            PayrollRun run = runs.get(rec.getRunId());
            if (run != null && run.getCycleStart() != null) out.add(run.getCycleStart());
        }
        return out;
    }

    /** Whether OFPS holds a payroll record for this person in the pay month whose cycle opens on {@code cycleStart}. */
    public boolean hasPayrollRecord(String employeeId, LocalDate cycleStart) {
        return cyclesWithRecord(employeeId).contains(cycleStart);
    }

    public Plan plan(String employeeId, BigDecimal oldCtc, BigDecimal newCtc, LocalDate effectiveFrom, LocalDate today) {
        return plan(employeeId, oldCtc, newCtc, effectiveFrom, today, java.util.Set.of());
    }

    /**
     * @param fullMonths months (cycle starts) with no payroll whose salary was skipped: each is owed a whole month at the new CTC.
     *                   Every one must be a month this raise reaches that OFPS holds no payroll for, or the request is refused: a
     *                   month OFPS paid cannot be "skipped", and a month the raise does not reach is not its arrears.
     */
    public Plan plan(String employeeId, BigDecimal oldCtc, BigDecimal newCtc, LocalDate effectiveFrom, LocalDate today,
                     java.util.Set<LocalDate> fullMonths) {
        List<PayrollRecord> records = recordRepository.findByEmployeeId(employeeId);
        Map<UUID, PayrollRun> runsById = runRepository.findAllById(
                records.stream().map(PayrollRecord::getRunId).filter(java.util.Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(PayrollRun::getId, r -> r, (a, b) -> a));

        List<CycleArrears> cycles = new ArrayList<>();
        BigDecimal total = Money.zero();
        Set<LocalDate> cyclesWithARecord = new HashSet<>();
        com.ofps.model.Employee employee = employeeOf(employeeId);
        Reworking reworking = reworkingOf(employeeId);
        for (PayrollRecord rec : records) {
            PayrollRun run = runsById.get(rec.getRunId());
            if (run != null && run.getCycleStart() != null) cyclesWithARecord.add(run.getCycleStart());
            if (run == null || run.getCycleStart() == null || run.getCycleStart().isBefore(effectiveFrom)) continue;
            if (!PayableCycles.isSignedOff(run)) continue;             // still open: it is recomputed on the new CTC instead

            String label = PayPeriodCalculator.payMonthLabel(run.getCycleStart());
            if (rec.getCtcOverrideMonthly() != null) {
                // paid on a one-run CTC override, so "old CTC" is not what that month was paid on: leave it for HR
                cycles.add(new CycleArrears(run.getCycleStart(), label, Money.zero(), Money.zero(),
                        "paid on a one-run CTC override; add any arrears for it by hand"));
                continue;
            }
            if (partMonthUnknown(rec, employee, run)) {
                cycles.add(new CycleArrears(run.getCycleStart(), label, Money.zero(), Money.zero(),
                        "paid for part of the month, and its record does not say on what monthly pay; add any arrears for it by hand"));
                continue;
            }
            BigDecimal earned = earnedBeforeAdjustments(rec);
            if ((reworking != null && reworking.covers(run.getCycleStart())) || pricedUnderTheRule(rec, employee, run, oldCtc)) {
                // priced under the CTC rule (re-worked onto it, or on it from the start): work in Monthly Gross
                BigDecimal oldGross = CompensationResolver.monthlyGrossForCtc(employee, oldCtc);
                BigDecimal newGross = CompensationResolver.monthlyGrossForCtc(employee, newCtc);
                BigDecimal paidGross = paidMonthlyGross(rec, employee, run);
                boolean paidElsewhere = paidGross != null && differsMoreThanRounding(paidGross, oldGross);
                BigDecimal owed = cycleArrears(earned, paidElsewhere ? paidGross : oldGross, oldGross, newGross);
                BigDecimal paidAt = paidElsewhere ? Money.wholeRupee(CompensationResolver.annualCtcForMonthlyGross(employee, paidGross)) : null;
                cycles.add(new CycleArrears(run.getCycleStart(), label, earned, owed, null, paidAt));
                total = Money.add(total, owed);
                continue;
            }
            BigDecimal paid = legacyPaidAnnualCtc(rec, employee, run, reworking);
            boolean paidElsewhere = paid != null && differsMoreThanRounding(paid, oldCtc);
            BigDecimal owed = cycleArrears(earned, paidElsewhere ? paid : oldCtc, oldCtc, newCtc);
            cycles.add(new CycleArrears(run.getCycleStart(), label, earned, owed, null, paidElsewhere ? Money.wholeRupee(paid) : null));
            total = Money.add(total, owed);
        }
        Map<LocalDate, PayrollRun> runsByCycle = payableCycles.runsByCycleStart();
        List<LocalDate> noPayroll = cyclesWithNothingToPayInto(effectiveFrom, today, runsByCycle, cyclesWithARecord);

        // months HR says were skipped: the whole month at the new CTC, in place of nothing
        List<LocalDate> stillNothing = new ArrayList<>(noPayroll);
        if (fullMonths != null && !fullMonths.isEmpty()) {
            for (LocalDate cycle : new java.util.TreeSet<>(fullMonths)) {
                BigDecimal wholeMonth = wholeMonthAt(employee, newCtc, cycle, reworking);
                if (!noPayroll.contains(cycle)) {
                    throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                            PayPeriodCalculator.payMonthLabel(cycle) + " is not a month whose salary can be marked as skipped: it is not one this "
                                    + "raise reaches, or OFPS holds a payroll record for it.");
                }
                cycles.add(new CycleArrears(cycle, PayPeriodCalculator.payMonthLabel(cycle), wholeMonth, wholeMonth, null, null, true));
                total = Money.add(total, wholeMonth);
                stillNothing.remove(cycle);
            }
        }
        cycles.sort(Comparator.comparing(CycleArrears::cycleStart));
        return new Plan(List.copyOf(cycles), total, payableCycles.firstPayableFrom(effectiveFrom, today, runsByCycle),
                stillNothing.stream().map(PayPeriodCalculator::payMonthLabel).toList(), List.copyOf(stillNothing));
    }

    /**
     * The pay months from {@code effectiveFrom} up to the cycle {@code today} falls in that the raise reaches but that have no
     * payroll to pay the difference into: a past cycle that never had a run (before the company used OFPS, or skipped), or a
     * signed-off run that holds no record for this person. A cycle whose run is still open is not one of them (it is recomputed on
     * the new CTC), and nor is one that has no run yet and is not in the past.
     */
    private List<LocalDate> cyclesWithNothingToPayInto(LocalDate effectiveFrom, LocalDate today, Map<LocalDate, PayrollRun> runsByCycle,
                                                       Set<LocalDate> cyclesWithARecord) {
        LocalDate thisCycle = payPeriodCalculator.getPayPeriodStartContaining(today);
        List<LocalDate> months = new ArrayList<>();
        for (LocalDate cycle = effectiveFrom; !cycle.isAfter(thisCycle); cycle = PayPeriodCalculator.shiftCycle(cycle, 1)) {
            PayableCycles.CycleState state = payableCycles.stateOf(cycle, today, runsByCycle);
            boolean signedOffWithoutThem = (state == PayableCycles.CycleState.PAID || state == PayableCycles.CycleState.SIGNED_OFF)
                    && !cyclesWithARecord.contains(cycle);
            if (state == PayableCycles.CycleState.NO_RUN || signedOffWithoutThem) {
                months.add(cycle);
            }
        }
        return List.copyOf(months);
    }

    /** {@code earned x (new - old) / old}, to the whole rupee: the cycle was paid at the CTC the raise starts from. */
    static BigDecimal cycleArrears(BigDecimal earned, BigDecimal oldCtc, BigDecimal newCtc) {
        return cycleArrears(earned, oldCtc, oldCtc, newCtc);
    }

    /**
     * What one cycle is owed, to the whole rupee. It was paid at {@code paidCtc} (so {@code earned} is that CTC's share of the
     * days worked) and is entitled to {@code newCtc}. What an earlier raise already made up, the step from {@code paidCtc} up to
     * {@code oldCtc}, is not owed again; a cycle paid at more than {@code oldCtc} (the CTC was lowered since) is owed only what
     * takes it from what it was paid to {@code newCtc}. So:
     * <pre>
     *     earned x (new - max(old, paid)) / paid
     * </pre>
     * Nothing is owed when that is not positive.
     */
    static BigDecimal cycleArrears(BigDecimal earned, BigDecimal paidCtc, BigDecimal oldCtc, BigDecimal newCtc) {
        if (earned == null || earned.signum() <= 0 || paidCtc == null || paidCtc.signum() <= 0
                || oldCtc == null || oldCtc.signum() <= 0 || newCtc == null) return Money.zero();
        BigDecimal alreadyMadeUpTo = oldCtc.max(paidCtc);
        BigDecimal step = newCtc.subtract(alreadyMadeUpTo);
        if (step.signum() <= 0) return Money.zero();
        return Money.wholeRupee(earned.multiply(step, Money.MC).divide(paidCtc, Money.MC));
    }

    /**
     * What a signed-off cycle paid above what {@code oldCtc} would have, to the whole rupee: the mirror of {@link #cycleArrears}.
     * It was paid at {@code paidCtc}, so {@code earned} is that CTC's share of the days worked, and the share that belongs to the
     * step above {@code oldCtc} is:
     * <pre>
     *     earned x (paid - old) / paid
     * </pre>
     * It is gross pay, before PF, PT and tax, so it is a figure to recover from, not what was taken home. Zero when the cycle
     * was not paid above {@code oldCtc}.
     */
    static BigDecimal overpaid(BigDecimal earned, BigDecimal paidCtc, BigDecimal oldCtc) {
        if (earned == null || earned.signum() <= 0 || paidCtc == null || paidCtc.signum() <= 0
                || oldCtc == null || oldCtc.signum() <= 0) return Money.zero();
        BigDecimal step = paidCtc.subtract(oldCtc);
        if (step.signum() <= 0) return Money.zero();
        return Money.wholeRupee(earned.multiply(step, Money.MC).divide(paidCtc, Money.MC));
    }

    /**
     * The annual CTC a signed-off cycle priced before the CTC rule was paid at: the whole month's gross it was worked out on, in the
     * proportion of gross to CTC on the employee's record (how a raise without a gross of its own moved the pay). Null when the
     * record does not say: it has no gross, or {@link #partMonthUnknown}.
     */
    static BigDecimal paidAnnualCtc(PayrollRecord rec, com.ofps.model.Employee employee, PayrollRun run) {
        return legacyPaidAnnualCtc(rec, employee, run, null);
    }

    /**
     * The whole month's gross a signed-off cycle was worked out on. A record from before that figure was kept gives it as its gross
     * less any bonus, allowance and arrears (loss of pay is deducted separately). Null when the record does not say: it has no
     * gross, or {@link #partMonthUnknown}.
     */
    static BigDecimal paidMonthlyGross(PayrollRecord rec, com.ofps.model.Employee employee, PayrollRun run) {
        BigDecimal monthly = rec.getFullMonthGross();
        if (monthly == null) {
            if (rec.getGrossEarnings() == null || partMonthUnknown(rec, employee, run)) return null;
            BigDecimal adjustments = Money.add(Money.add(rec.getBonus(), rec.getPerformanceAllowance()), rec.getArrears());
            monthly = Money.sub(rec.getGrossEarnings(), adjustments);
        }
        return monthly.signum() > 0 ? monthly : null;
    }

    /**
     * The annual CTC a month priced before the CTC rule was paid at: its gross in the proportion of gross to CTC of that time
     * (the record's, or once the record has been re-worked, the one it had before).
     */
    static BigDecimal legacyPaidAnnualCtc(PayrollRecord rec, com.ofps.model.Employee employee, PayrollRun run, Reworking reworking) {
        BigDecimal monthly = paidMonthlyGross(rec, employee, run);
        if (monthly == null) return null;
        BigDecimal salary = reworking != null ? reworking.oldSalary() : employee == null ? null : employee.getSalary();
        BigDecimal ctc = reworking != null ? reworking.oldCtc()
                : employee == null ? null : CompensationResolver.currentAnnualCtc(employee);
        if (salary == null || salary.signum() <= 0 || ctc == null || ctc.signum() <= 0) return monthly.multiply(BigDecimal.valueOf(12));
        return Money.of(monthly.multiply(ctc, Money.MC).divide(salary, Money.MC));
    }

    /**
     * A whole month at {@code newCtc} in the pay month opening on {@code cycleStart}: under the CTC rule once the re-working covers
     * it; before that (or with no re-working on record at all) in the proportion of gross to CTC of that time.
     */
    static BigDecimal wholeMonthAt(com.ofps.model.Employee employee, BigDecimal newCtc, LocalDate cycleStart, Reworking reworking) {
        if (reworking != null && reworking.covers(cycleStart)) {
            return Money.wholeRupee(CompensationResolver.monthlyGrossForCtc(employee, newCtc));
        }
        if (reworking != null && reworking.oldSalary() != null && reworking.oldSalary().signum() > 0
                && reworking.oldCtc() != null && reworking.oldCtc().signum() > 0) {
            return Money.wholeRupee(reworking.oldSalary().multiply(newCtc, Money.MC).divide(reworking.oldCtc(), Money.MC));
        }
        // no re-working on record: the same choice a raise itself makes (CompensationResolver.raisedGross): the rule's gross for
        // someone whose pay and CTC go together under it, the record's own proportion for someone whose do not
        return Money.wholeRupee(employee == null ? CompensationResolver.proportionalGross(null, newCtc)
                : CompensationResolver.raisedGross(employee, newCtc));
    }

    /**
     * Whether a signed-off cycle was priced under the CTC rule although no re-working is on record for it: the person was entered
     * on the rule from the start (or raised under it), so the whole month's gross the cycle was paid on and the CTC the raise starts
     * from go together as the rule has them (gross + employer PF + Rs 1,000, x 12; an intern's is 12 x gross).
     *
     * <p>That matters because under the rule PF and the insurance do not grow with the CTC: a 30% raise of 2,63,520 to 3,42,576 takes
     * a Monthly Gross of 20,000 to 26,286 (+31.4%), so arrears in proportion of the CTC (30% of what was earned, 6,000 a month) fall
     * short of what the new pay would have paid (6,286). A month paid with pay = CTC / 12, the way staff were entered before the
     * rule, does not go together under it and keeps the proportion. Without an employee row nothing can be said, so the proportion
     * stands.
     */
    static boolean pricedUnderTheRule(PayrollRecord rec, com.ofps.model.Employee employee, PayrollRun run, BigDecimal oldCtc) {
        if (employee == null || oldCtc == null) return false;
        BigDecimal paidGross = paidMonthlyGross(rec, employee, run);
        return paidGross != null && com.ofps.common.SalaryStructure.agrees(employee, paidGross, oldCtc);
    }

    /** What a whole skipped month at {@code newCtc} is worth for this employee in the pay month opening on {@code cycleStart}. */
    public BigDecimal wholeMonthAmount(com.ofps.model.Employee employee, BigDecimal newCtc, LocalDate cycleStart) {
        return wholeMonthAt(employee, newCtc, cycleStart, employee == null ? null : reworkingOf(employee.getEmployeeId()));
    }

    /**
     * Whether the monthly pay behind a record cannot be told: the person joined or left part-way through that cycle, so its gross
     * is only a share of the month, and it was computed before the whole month's figure was kept. Reading the share as a month
     * would make the pay look lower than it was.
     */
    static boolean partMonthUnknown(PayrollRecord rec, com.ofps.model.Employee employee, PayrollRun run) {
        return rec.getFullMonthGross() == null && employee != null && run != null
                && com.ofps.common.EmploymentWindow.partialDays(employee, run.getCycleStart(), run.getCycleEnd()) != null;
    }

    /**
     * Whether two annual CTCs are really different. A month's figure is held to the paisa, so twelve of them can sit a few paise
     * from a CTC that is not a multiple of twelve; that is rounding, not another CTC.
     */
    static boolean differsMoreThanRounding(BigDecimal a, BigDecimal b) {
        return a.subtract(b).abs().compareTo(b.multiply(new BigDecimal("0.001"))) > 0;
    }

    /**
     * What the employee was paid for the days they worked in that cycle, before any bonus / incentive / arrears: gross after LOP.
     * Older records without the stored figure get it back from the parts.
     */
    static BigDecimal earnedBeforeAdjustments(PayrollRecord rec) {
        if (rec.getNetGrossAfterLop() != null) return Money.of(rec.getNetGrossAfterLop());
        BigDecimal adjustments = Money.add(Money.add(rec.getBonus(), rec.getPerformanceAllowance()), rec.getArrears());
        return Money.sub(Money.sub(rec.getGrossEarnings(), adjustments), rec.getLopAmount());
    }
}
