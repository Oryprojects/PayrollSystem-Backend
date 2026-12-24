package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayrollAdjustmentRepository;
import com.ofps.repository.PayrollRecordRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The manager's check of a pay run: what HR approved for this pay month, against what the run actually holds.
 *
 * <p>HR approves every compensation request, and payroll applies it by itself: a bonus becomes a line in the run, a raise becomes the
 * pay the run is computed on. Nobody should have to take it on trust that the right amount went in, so once the run is computed and
 * waiting for the manager, this reads each approved item and the run side by side and says, for each, whether it MATCHES, is
 * DIFFERENT, is MISSING, or is not in yet; and names anything in the run that no approved request accounts for (EXTRA). It changes
 * nothing: a manager who finds a difference tells HR, who can put it right.
 *
 * <p>What is read:
 * <ul>
 *   <li>a payment HR approved for this pay month, against the line it became in this run (its amount and its type);</li>
 *   <li>a raise that starts in this pay month (or whose arrears are paid in it), against the annual CTC the run actually paid the
 *       person on (worked back from the full-month gross before any bonus, allowance or arrears);</li>
 *   <li>every line in the run that did not come from an approved request;</li>
 *   <li>for each person, whether the bonus, allowance and arrears on their record are what the lines in the run add up to.</li>
 * </ul>
 */
@Service
public class CompensationRunCheck {

    /** How one approved item stands against the run. */
    public enum Result {
        /** The run holds exactly what HR approved. */
        MATCHES,
        /** The run holds something, but not what HR approved (another amount, another type, another CTC). */
        DIFFERENT,
        /** HR approved it for this month and the run does not hold it, though it should by now. */
        MISSING,
        /** HR approved it and the run has not taken it yet: it joins when pay is computed. */
        NOT_YET,
        /** The run holds it and no request HR approved accounts for it. */
        EXTRA
    }

    /**
     * One line of the check.
     *
     * @param requestId  the request it is about; null for what the run holds that no request accounts for
     * @param kind       INCREMENT, BONUS, PERFORMANCE_ALLOWANCE, ARREARS, or TOTALS for a person's record against their lines
     * @param what       what it is, in words ("Spot award (recognition)", "Raise")
     * @param expected   what HR approved: a payment's amount, a raise's new annual CTC; null where there is nothing approved
     * @param applied    what the run holds; null where it holds nothing
     * @param payMonth   the pay month label of the run
     */
    public record Item(Long requestId, String employeeId, String employeeName, String kind, String what, BigDecimal expected,
                       BigDecimal applied, Result result, String note) {
    }

    /** The check of one run for some people. {@code needAttention} counts what is different, missing or extra. */
    public record Check(UUID runId, String period, PayrollRunStatus runStatus, List<Item> items, int matching, int notYet,
                        int needAttention) {
    }

    @Autowired private CompensationRequestRepository requests;
    @Autowired private PayrollRecordRepository records;
    @Autowired private PayrollAdjustmentRepository adjustments;
    @Autowired private CompensationStructure structure;
    @Autowired private com.ofps.repository.EmployeeRepository employeeRepository;

    /** The employee row, for the proportion between gross and CTC; null (CTC = 12 x gross) when there is none. */
    private Employee employeeOf(String employeeId) {
        return employeeRepository == null ? null : employeeRepository.findByEmployeeId(employeeId).orElse(null);
    }

    /**
     * @param names the people to check, by employee id, with the name to show for each: a manager's team
     */
    public Check check(PayrollRun run, Map<String, String> names) {
        Set<String> team = names.keySet();
        LocalDate cycle = run.getCycleStart();
        boolean computed = run.getStatus() != null && run.getStatus().ordinal() >= PayrollRunStatus.COMPUTED.ordinal();
        Map<String, String> labels = structure.labels();

        List<CompensationRequest> approved = team.isEmpty() || cycle == null ? List.of()
                : requests.findByEmployeeIdInAndEffectiveFromAndStatusInAndDeletedAtIsNull(team, cycle, List.of(Status.APPROVED, Status.APPLIED));
        Map<String, PayrollRecord> recordOf = new HashMap<>();
        records.findByRunId(run.getId()).stream().filter(r -> team.contains(r.getEmployeeId())).forEach(r -> recordOf.putIfAbsent(r.getEmployeeId(), r));
        List<PayrollAdjustment> lines = adjustments.findByRunId(run.getId()).stream().filter(l -> team.contains(l.getEmployeeId())).toList();
        Map<Long, PayrollAdjustment> lineById = lines.stream().collect(Collectors.toMap(PayrollAdjustment::getId, l -> l, (a, b) -> a));
        Set<Long> linesFromRequests = requests.findByAppliedRunIdAndStatusAndDeletedAtIsNull(run.getId(), Status.APPLIED).stream()
                .map(CompensationRequest::getAppliedAdjustmentId).filter(Objects::nonNull).collect(Collectors.toSet());

        List<Item> items = new ArrayList<>();

        // ── payments HR approved for this pay month ──────────────────────────────────────────────────
        for (CompensationRequest r : approved) {
            if (!r.getKind().isAdjustment()) continue;
            if (r.getStatus() == Status.APPLIED && !run.getId().equals(r.getAppliedRunId())) continue;     // it went into another run of the month
            items.add(paymentItem(r, run, computed, recordOf.get(r.getEmployeeId()), lineById, labels));
        }

        // ── raises that start in this pay month, or whose arrears are paid in it ─────────────────────
        Map<String, CompensationRequest> raiseOf = new LinkedHashMap<>();
        for (CompensationRequest r : approved) {
            if (r.getKind() == Kind.INCREMENT && r.getStatus() == Status.APPROVED) keepLatest(raiseOf, r, cycle);
        }
        List<Long> sourceIds = approved.stream()
                .filter(r -> r.getKind() == Kind.ARREARS && CompensationRequest.SOURCE_INCREMENT.equals(r.getSource()) && r.getSourceRequestId() != null)
                .map(CompensationRequest::getSourceRequestId).distinct().toList();
        if (!sourceIds.isEmpty()) {
            requests.findAllById(sourceIds).stream()
                    .filter(r -> r.getDeletedAt() == null && r.getKind() == Kind.INCREMENT && r.getStatus() == Status.APPROVED && team.contains(r.getEmployeeId()))
                    .forEach(r -> keepLatest(raiseOf, r, cycle));
        }
        for (CompensationRequest raise : raiseOf.values()) {
            items.add(raiseItem(raise, run, computed, recordOf.get(raise.getEmployeeId()), labels));
        }

        // ── what the run holds that no approved request accounts for ─────────────────────────────────
        for (PayrollAdjustment line : lines) {
            if (linesFromRequests.contains(line.getId())) continue;
            items.add(new Item(null, line.getEmployeeId(), names.get(line.getEmployeeId()), kindOf(line.getType()),
                    typeName(line.getType()) + " line in the run", null, Money.of(line.getAmount()), Result.EXTRA,
                    "In the run, but not from a request HR approved in Compensation. Reason on the line: " + safe(line.getReason())));
        }

        // ── each person's record against their own lines ─────────────────────────────────────────────
        for (Map.Entry<String, PayrollRecord> e : recordOf.entrySet()) {
            Item totals = totalsItem(e.getKey(), names.get(e.getKey()), e.getValue(), lines);
            if (totals != null) items.add(totals);
        }

        items.sort(Comparator.comparing((Item i) -> i.result() == Result.MATCHES ? 1 : 0)
                .thenComparing(i -> i.employeeName() == null ? "" : i.employeeName(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(i -> i.requestId() == null ? Long.MAX_VALUE : i.requestId()));

        EnumMap<Result, Integer> count = new EnumMap<>(Result.class);
        items.forEach(i -> count.merge(i.result(), 1, Integer::sum));
        int needAttention = count.getOrDefault(Result.DIFFERENT, 0) + count.getOrDefault(Result.MISSING, 0) + count.getOrDefault(Result.EXTRA, 0);
        return new Check(run.getId(), run.getPeriodLabel(), run.getStatus(), List.copyOf(items), count.getOrDefault(Result.MATCHES, 0),
                count.getOrDefault(Result.NOT_YET, 0), needAttention);
    }

    // ── a payment against its line ──────────────────────────────────────────────────────────────────

    private Item paymentItem(CompensationRequest r, PayrollRun run, boolean computed, PayrollRecord record,
                             Map<Long, PayrollAdjustment> lineById, Map<String, String> labels) {
        String what = labels.getOrDefault(CompensationStructure.codeOf(r), r.getKind().label());
        BigDecimal expected = Money.of(r.getAmount());
        if (r.getStatus() == Status.APPLIED) {
            PayrollAdjustment line = lineById.get(r.getAppliedAdjustmentId());
            if (line == null) {
                return item(r, r.getKind().name(), what, expected, null, Result.MISSING, "Its line is not in this run any more, so it will not be paid.");
            }
            BigDecimal applied = Money.of(line.getAmount());
            if (line.getType() != r.getKind().adjustmentType()) {
                return item(r, r.getKind().name(), what, expected, applied, Result.DIFFERENT,
                        "The run has it as " + typeName(line.getType()).toLowerCase() + ", not " + r.getKind().label().toLowerCase() + ".");
            }
            if (applied.compareTo(expected) != 0) {
                return item(r, r.getKind().name(), what, expected, applied, Result.DIFFERENT,
                        "HR approved ₹" + Money.inr(expected) + " and the run holds ₹" + Money.inr(applied) + ".");
            }
            return item(r, r.getKind().name(), what, expected, applied, Result.MATCHES, "In the run as approved.");
        }
        // approved and still waiting in the queue
        if (!computed) {
            return item(r, r.getKind().name(), what, expected, null, Result.NOT_YET, "It joins the run when pay is computed.");
        }
        String why = record == null ? "The person is not in this run, so it was not taken." : "HR approved it for this pay month, but it is not in this run.";
        return item(r, r.getKind().name(), what, expected, null, Result.MISSING, why);
    }

    // ── a raise against the pay the run was computed on ─────────────────────────────────────────────

    private Item raiseItem(CompensationRequest raise, PayrollRun run, boolean computed, PayrollRecord record,
                           Map<String, String> labels) {
        String what = labels.getOrDefault(CompensationStructure.codeOf(raise), "Raise");
        BigDecimal expected = Money.of(raise.getNewAnnualCtc());
        if (record == null) {
            return item(raise, "INCREMENT", what, expected, null, computed ? Result.MISSING : Result.NOT_YET,
                    computed ? "The person is not in this run." : "It applies when pay is computed.");
        }
        if (record.getCtcOverrideMonthly() != null) {
            return item(raise, "INCREMENT", what, expected, null, Result.DIFFERENT,
                    "This run pays on a one-run CTC override, not on the approved CTC. Ask HR why.");
        }
        Employee employee = employeeOf(raise.getEmployeeId());
        if (raise.isConversion()) {
            // a move to Full-Time states the Monthly Gross, so that is what is compared
            boolean paysIt = record.getFullMonthGross() != null && raise.getNewMonthlyGross() != null
                    && record.getFullMonthGross().compareTo(Money.wholeRupee(raise.getNewMonthlyGross())) == 0;
            String gross = "₹" + Money.inr(raise.getNewMonthlyGross()) + " a month";
            return item(raise, "INCREMENT", what, expected, paysIt ? expected : null, paysIt ? Result.MATCHES : Result.DIFFERENT,
                    paysIt ? "The run pays the Full-Time Monthly Gross of " + gross + ", as approved."
                            : "HR approved " + gross + " on moving to Full-Time, but the run does not pay on it. Ask HR to recalculate.");
        }
        if (IncrementArrearsService.partMonthUnknown(record, employee, run)) {
            return item(raise, "INCREMENT", what, expected, null, Result.DIFFERENT,
                    "Paid for part of the month, and this run does not record the monthly pay it was worked out on, so it cannot be "
                            + "compared. Ask HR to check it.");
        }
        if (raise.getNewMonthlyGross() != null && record.getFullMonthGross() != null) {
            // the raise kept the Monthly Gross it moves to, and the run keeps the one it paid on: compare those, to the rupee
            BigDecimal approvedGross = Money.wholeRupee(raise.getNewMonthlyGross());
            BigDecimal paidGross = Money.wholeRupee(record.getFullMonthGross());
            if (approvedGross.compareTo(paidGross) == 0) {
                return item(raise, "INCREMENT", what, expected, expected, Result.MATCHES,
                        "The run pays on ₹" + Money.inr(expected) + " a year (₹" + Money.inr(approvedGross) + " a month), as approved.");
            }
            BigDecimal applied = Money.wholeRupee(CompensationResolver.annualCtcForMonthlyGross(employee, paidGross));
            return item(raise, "INCREMENT", what, expected, applied, Result.DIFFERENT,
                    "HR approved ₹" + Money.inr(expected) + " a year (₹" + Money.inr(approvedGross) + " a month), but the run pays on ₹"
                            + Money.inr(paidGross) + " a month. Ask HR to recalculate.");
        }
        BigDecimal paidAt = IncrementArrearsService.paidAnnualCtc(record, employee, run);
        if (paidAt == null) {
            return item(raise, "INCREMENT", what, expected, null, computed ? Result.MISSING : Result.NOT_YET,
                    "The run has no pay for the person yet, so it cannot be compared.");
        }
        BigDecimal applied = Money.wholeRupee(paidAt);
        if (IncrementArrearsService.differsMoreThanRounding(paidAt, expected)) {
            return item(raise, "INCREMENT", what, expected, applied, Result.DIFFERENT,
                    "HR approved ₹" + Money.inr(expected) + " a year (₹" + Money.inr(monthly(employee, expected)) + " a month), but the run pays on ₹"
                            + Money.inr(applied) + " a year (₹" + Money.inr(monthly(employee, applied)) + " a month).");
        }
        return item(raise, "INCREMENT", what, expected, applied, Result.MATCHES,
                "The run pays on ₹" + Money.inr(expected) + " a year, as approved.");
    }

    // ── a record against its own lines ───────────────────────────────────────────────────────────────

    /** The bonus, allowance and arrears on a person's record, against what the lines in the run add up to; null when they agree. */
    private static Item totalsItem(String employeeId, String name, PayrollRecord record, List<PayrollAdjustment> lines) {
        List<String> problems = new ArrayList<>();
        for (PayrollAdjustment.AdjustmentType type : PayrollAdjustment.AdjustmentType.values()) {
            BigDecimal ofLines = lines.stream().filter(l -> employeeId.equals(l.getEmployeeId()) && l.getType() == type)
                    .map(l -> Money.of(l.getAmount())).reduce(Money.zero(), Money::add);
            BigDecimal onRecord = Money.of(Money.nz(columnOf(record, type)));
            // Below zero on the record and no line: pay taken back by a correction of the record (lines are always above zero,
            // chk_payroll_adjustments_amount). Owner, 2026-12-11: Thanusha's OCT 2026 salary, paid in advance with her SEP 2026
            // arrears, recovered as Arrears of -₹81,333. Saying "recompute the run" there would pay her October twice again.
            if (onRecord.signum() < 0 && ofLines.signum() == 0) continue;
            if (ofLines.compareTo(onRecord) != 0) {
                problems.add(typeName(type).toLowerCase() + ": the lines add up to ₹" + Money.inr(ofLines) + " but the record shows ₹" + Money.inr(onRecord));
            }
        }
        if (problems.isEmpty()) return null;
        return new Item(null, employeeId, name, "TOTALS", "Payslip totals", null, null, Result.DIFFERENT,
                "The record does not add up to its lines (" + String.join("; ", problems) + "). Ask HR to recompute the run.");
    }

    private static BigDecimal columnOf(PayrollRecord r, PayrollAdjustment.AdjustmentType type) {
        return switch (type) {
            case BONUS -> r.getBonus();
            case INCENTIVE -> r.getPerformanceAllowance();
            case ARREARS -> r.getArrears();
        };
    }

    // ── small helpers ────────────────────────────────────────────────────────────────────────────────

    private static void keepLatest(Map<String, CompensationRequest> raiseOf, CompensationRequest raise, LocalDate cycle) {
        if (raise.getEffectiveFrom() == null || raise.getEffectiveFrom().isAfter(cycle)) return;
        raiseOf.merge(raise.getEmployeeId(), raise, (a, b) -> b.getEffectiveFrom().isAfter(a.getEffectiveFrom()) ? b : a);
    }

    private static Item item(CompensationRequest r, String kind, String what, BigDecimal expected, BigDecimal applied, Result result, String note) {
        return new Item(r.getId(), r.getEmployeeId(), r.getEmployeeName(), kind, what, expected, applied, result, note);
    }

    /** A raise from before raises kept their gross moved it in proportion to the CTC: the month that goes with {@code annual} then. */
    private static BigDecimal monthly(Employee employee, BigDecimal annual) {
        return Money.wholeRupee(CompensationResolver.proportionalGross(employee, annual));
    }

    private static String kindOf(PayrollAdjustment.AdjustmentType type) {
        return switch (type) {
            case BONUS -> Kind.BONUS.name();
            case INCENTIVE -> Kind.PERFORMANCE_ALLOWANCE.name();
            case ARREARS -> Kind.ARREARS.name();
        };
    }

    private static String typeName(PayrollAdjustment.AdjustmentType type) {
        return switch (type) {
            case BONUS -> "Bonus";
            case INCENTIVE -> "Performance allowance";
            case ARREARS -> "Arrears";
        };
    }

    private static String safe(String text) {
        return text == null || text.isBlank() ? "(none)" : text;
    }
}
