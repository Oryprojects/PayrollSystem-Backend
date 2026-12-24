package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Which pay month is the first one calculated on a revised salary, so Admin (in the payroll register) and the employee (on the
 * payslip) can be told "your salary was revised" once, in that month and no other.
 *
 * <p>A revision is an approved increment: a raise, or an intern moved to Full-Time. Its first month is the earliest month from its
 * start that was calculated AFTER it was approved. That is the start month itself when HR approves in time. When HR approves late,
 * the months already signed off before the approval stay on the old salary (the difference is paid as arrears), so the first month
 * on the new salary is the next one calculated; marking the start month there would point at a payslip that shows the old pay.
 */
@Service
public class SalaryRevisedMarker {

    /**
     * One revision, for the month it first shows in.
     *
     * @param payMonth       the pay month the revision counts FROM, as the screens write it ("JUL 2026"). It is not the month of
     *                       the payslip it is shown on: a raise approved late starts from a month already paid at the old pay
     * @param oldGross       the Monthly Gross before. A raise approved before it was kept says only its CTCs; then it is the new
     *                       gross in the CTCs' proportion (how such a raise moved the pay), or null when that is not known either
     * @param newGross       the Monthly Gross after: as kept on the raise, else the whole-month gross of its first payslip
     * @param conversion     true when an intern was moved to Full-Time
     * @param oldDesignation the role before, for a move to Full-Time
     * @param newDesignation the role after, for a move to Full-Time
     * @param firstPaidIn    the pay month of the first payslip on the new pay, the one this is shown on ("SEP 2026"). When it is
     *                       later than {@code payMonth}, the months between were paid at the old pay and their difference is arrears
     */
    public record Revised(String payMonth, BigDecimal oldGross, BigDecimal newGross, boolean conversion, String oldDesignation,
                          String newDesignation, String firstPaidIn) {
        public Revised(String payMonth, BigDecimal oldGross, BigDecimal newGross, boolean conversion, String oldDesignation,
                       String newDesignation) {
            this(payMonth, oldGross, newGross, conversion, oldDesignation, newDesignation, payMonth);
        }
    }

    @Autowired private CompensationRequestRepository requests;
    @Autowired private PayrollRecordRepository records;
    @Autowired private PayrollRunRepository runs;

    /** Per person in {@code employeeIds}, the revision whose first month is {@code run}'s cycle; nobody else is in the map. */
    public Map<String, Revised> forRun(PayrollRun run, Collection<String> employeeIds) {
        Map<String, Revised> out = new LinkedHashMap<>();
        if (run == null || run.getCycleStart() == null || employeeIds == null || employeeIds.isEmpty()) return out;
        Map<String, List<CompensationRequest>> raises = approvedIncrementsOf(employeeIds);
        for (Map.Entry<String, List<CompensationRequest>> e : raises.entrySet()) {
            Revised r = firstMonths(e.getKey(), e.getValue()).get(run.getCycleStart());
            if (r != null) out.put(e.getKey(), r);
        }
        return out;
    }

    /** For one person: each revision's first month (the cycle start), so a payslip list can mark its month. */
    public Map<LocalDate, Revised> firstMonthsOf(String employeeId) {
        List<CompensationRequest> raises = approvedIncrementsOf(List.of(employeeId)).getOrDefault(employeeId, List.of());
        return firstMonths(employeeId, raises);
    }

    private Map<String, List<CompensationRequest>> approvedIncrementsOf(Collection<String> employeeIds) {
        return requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(employeeIds).stream()
                .filter(r -> r.getKind() == Kind.INCREMENT && r.getStatus() == Status.APPROVED && r.getEffectiveFrom() != null)
                .collect(Collectors.groupingBy(CompensationRequest::getEmployeeId));
    }

    private Map<LocalDate, Revised> firstMonths(String employeeId, List<CompensationRequest> raises) {
        Map<LocalDate, Revised> out = new HashMap<>();
        if (raises.isEmpty()) return out;
        List<PayrollRecord> mine = records.findByEmployeeId(employeeId);
        Set<UUID> runIds = mine.stream().map(PayrollRecord::getRunId).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, LocalDate> cycleOf = runs.findAllById(new HashSet<>(runIds)).stream()
                .filter(r -> r.getCycleStart() != null).collect(Collectors.toMap(PayrollRun::getId, PayrollRun::getCycleStart, (a, b) -> a));

        for (CompensationRequest raise : raises) {
            mine.stream()
                    .filter(rec -> rec.getRunId() != null && cycleOf.containsKey(rec.getRunId()))
                    .filter(rec -> !cycleOf.get(rec.getRunId()).isBefore(raise.getEffectiveFrom()))
                    .filter(rec -> calculatedAfterApproval(rec, raise))
                    .min(Comparator.comparing((PayrollRecord rec) -> cycleOf.get(rec.getRunId())))
                    .ifPresent(rec -> out.putIfAbsent(cycleOf.get(rec.getRunId()), describe(raise, rec, cycleOf.get(rec.getRunId()))));
        }
        return out;
    }

    /** A record with no calculation time cannot be shown to be after the approval, so it is not taken for the first month. */
    private static boolean calculatedAfterApproval(PayrollRecord rec, CompensationRequest raise) {
        if (raise.getAppliedAt() == null) return true;                // approved before the time was kept: the start month will do
        return rec.getComputedAt() != null && !rec.getComputedAt().isBefore(raise.getAppliedAt());
    }

    private static Revised describe(CompensationRequest raise, PayrollRecord first, LocalDate firstCycle) {
        BigDecimal oldGross = raise.getOldMonthlyGross();
        BigDecimal newGross = raise.getNewMonthlyGross();
        if (newGross == null && first.getFullMonthGross() != null && first.getCtcOverrideMonthly() == null) {
            // a raise approved before the Monthly Gross was kept: its first payslip says what it moved the pay to
            newGross = first.getFullMonthGross();
            if (oldGross == null && raise.getOldAnnualCtc() != null && raise.getNewAnnualCtc() != null
                    && raise.getNewAnnualCtc().signum() > 0) {
                oldGross = Money.wholeRupee(newGross.multiply(raise.getOldAnnualCtc(), Money.MC).divide(raise.getNewAnnualCtc(), Money.MC));
            }
        }
        return new Revised(PayPeriodCalculator.payMonthLabel(raise.getEffectiveFrom()), oldGross, newGross, raise.isConversion(),
                raise.getOldDesignation(), raise.getNewDesignation(), PayPeriodCalculator.payMonthLabel(firstCycle));
    }
}
