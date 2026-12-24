package com.ofps.controller;

import com.ofps.common.EmploymentWindow;
import com.ofps.common.Money;
import com.ofps.dto.ApiResponse;
import com.ofps.dto.TaxCalculationResult;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.TaxDeclaration;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.service.TaxCalculationService;
import com.ofps.service.TaxRegimeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The variance check on a draft run: everyone whose regular pay moved more than 20% from the month before, up or down, so it is
 * looked at before the run is approved.
 *
 * <p>Previous-month one-off payments (bonus, performance allowance, arrears) are stripped from the baseline so returning to normal
 * salary is never flagged as a pay cut, and partial-cycle months (mid-cycle joiners/leavers) are normalized to a full-month rate
 * so expected proration does not raise false alerts.
 */
@RestController
@RequestMapping("/api/v1/payroll/runs")
public class PayChangeController {

    static final BigDecimal LIMIT_PERCENT = BigDecimal.valueOf(20);

    @Autowired private PayrollRunRepository runs;
    @Autowired private PayrollRecordRepository records;
    @Autowired private EmployeeRepository employees;
    @Autowired(required = false) private TaxCalculationService taxCalculationService;
    @Autowired(required = false) private TaxDeclarationRepository taxDeclarationRepository;

    @GetMapping("/{runId}/pay-changes")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> payChanges(@PathVariable UUID runId) {
        PayrollRun run = runs.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll run not found."));
        YearMonth before = YearMonth.of(run.getYear(), Month.valueOf(run.getMonth().toUpperCase())).minusMonths(1);
        String beforeMonth = before.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH);

        PayrollRun prevRun = null;
        List<PayrollRecord> prevRecords = List.of();
        for (PayrollRun candidate : runs.findByMonthAndYearOrderByCreatedAtDesc(beforeMonth, before.getYear())) {
            List<PayrollRecord> recs = records.findByRunId(candidate.getId());
            if (!recs.isEmpty()) {
                prevRun = candidate;
                prevRecords = recs;
                break;
            }
        }
        if (prevRun == null) {
            prevRun = runs.findFirstByMonthAndYearOrderByCreatedAtDesc(beforeMonth, before.getYear()).orElse(null);
            if (prevRun != null) prevRecords = records.findByRunId(prevRun.getId());
        }

        Map<String, EmployeePay> then = payByEmployee(prevRecords);
        Map<String, EmployeePay> current = payByEmployee(records.findByRunId(runId));

        Map<String, Employee> byEmployeeId = employees.findAll().stream()
                .filter(e -> e.getEmployeeId() != null)
                .collect(Collectors.toMap(Employee::getEmployeeId, e -> e, (a, b) -> a));

        PayrollRun resolvedPrev = prevRun;
        List<Map<String, Object>> changes = new ArrayList<>();
        current.forEach((id, currPay) -> {
            EmployeePay prevPay = then.get(id);
            if (prevPay == null || prevPay.netPay.signum() <= 0) return;

            Employee emp = byEmployeeId.get(id);
            Integer prevPartial = partialDays(emp, resolvedPrev);
            Integer currPartial = partialDays(emp, run);
            if (Integer.valueOf(0).equals(prevPartial) || Integer.valueOf(0).equals(currPartial)) return;

            // Baseline excludes one-off payouts from the prior month (returning to normal pay is not a pay cut).
            AdjustedPay prevAdj = stripOneOffs(prevPay, emp, resolvedPrev);
            BigDecimal was = normalizePartial(prevAdj.regularNet, prevAdj.baseTds, prevPartial, cycleDays(resolvedPrev));
            if (was == null || was.signum() <= 0) return;

            // Current month keeps its own one-offs so an unusually large payout in THIS run is still surfaced,
            // while normalizing partial-month regular salary for mid-cycle joiners/leavers.
            BigDecimal now;
            if (currPartial != null) {
                AdjustedPay currAdj = stripOneOffs(currPay, emp, run);
                BigDecimal normRegular = normalizePartial(currAdj.regularNet, currAdj.baseTds, currPartial, cycleDays(run));
                now = normRegular == null ? null : Money.add(normRegular, currPay.oneOffTotal());
            } else {
                now = currPay.netPay;
            }
            if (now == null) return;

            BigDecimal percent = now.subtract(was).multiply(BigDecimal.valueOf(100)).divide(was, 1, RoundingMode.HALF_UP);
            if (percent.abs().compareTo(LIMIT_PERCENT) <= 0) return;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId", id);
            row.put("name", emp != null && emp.getName() != null && !emp.getName().isBlank() ? emp.getName() : id);
            row.put("before", was);
            row.put("now", now);
            row.put("percent", percent);
            String reason = buildReason(currPay, prevPay, currPartial != null || prevPartial != null);
            if (!reason.isEmpty()) row.put("reason", reason);
            changes.add(row);
        });
        changes.sort(Comparator.comparing((Map<String, Object> m) -> ((BigDecimal) m.get("percent")).abs()).reversed());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("comparedWith", then.isEmpty() ? null : beforeMonth + " " + before.getYear());
        result.put("limitPercent", LIMIT_PERCENT);
        result.put("changes", changes);
        return ResponseEntity.ok(ApiResponse.ok(result));
    }

    private AdjustedPay stripOneOffs(EmployeePay pay, Employee emp, PayrollRun run) {
        BigDecimal oneOff = pay.oneOffTotal();
        if (oneOff.signum() <= 0) {
            return new AdjustedPay(pay.netPay, pay.tds);
        }
        BigDecimal adjTds = estimateOneOffTds(pay, oneOff, emp, run);
        BigDecimal regularNet = Money.add(Money.sub(pay.netPay, oneOff), adjTds);
        if (regularNet.signum() < 0) regularNet = Money.zero();
        BigDecimal baseTds = Money.sub(pay.tds, adjTds);
        if (baseTds.signum() < 0) baseTds = Money.zero();
        return new AdjustedPay(regularNet, baseTds);
    }

    private BigDecimal estimateOneOffTds(EmployeePay pay, BigDecimal oneOff, Employee emp, PayrollRun run) {
        if (pay.tds.signum() <= 0) return Money.zero();
        BigDecimal baseGross = Money.sub(pay.grossEarnings, oneOff);
        if (baseGross.signum() <= 0) return pay.tds;

        if (taxCalculationService != null && emp != null && run != null && run.getMonth() != null && run.getYear() != null) {
            try {
                int monthNum = Month.valueOf(run.getMonth().toUpperCase()).getValue();
                String regime = emp.getTaxRegime() != null ? emp.getTaxRegime() : "NEW_REGIME";
                String fy = TaxRegimeService.financialYearOf(LocalDate.of(run.getYear(), monthNum, 1));
                TaxDeclaration decl = taxDeclarationRepository == null ? null
                        : taxDeclarationRepository.findByEmployeeIdAndFinancialYear(emp.getEmployeeId(), fy).orElse(null);
                double annualGross = Money.dbl(baseGross) * 12;
                double annualBasic = Money.dbl(pay.basic) * 12;
                double annualHra = Money.dbl(pay.hra) * 12;
                TaxCalculationResult baseTax = taxCalculationService.calculate(annualGross, regime, decl, annualBasic, annualHra);
                TaxCalculationResult withTax = taxCalculationService.calculate(annualGross + Money.dbl(oneOff), regime, decl, annualBasic, annualHra);
                BigDecimal diff = Money.sub(Money.nz(withTax.getAnnualTax()), Money.nz(baseTax.getAnnualTax()));
                if (diff.signum() > 0) return diff.min(pay.tds);
                return Money.zero();
            } catch (Exception ignored) {
                // fall through to proportional estimate
            }
        }
        if (pay.grossEarnings.signum() > 0) {
            BigDecimal estBaseTds = Money.of(pay.tds.multiply(baseGross, Money.MC).divide(pay.grossEarnings, Money.MC));
            BigDecimal diff = Money.sub(pay.tds, estBaseTds);
            return diff.signum() > 0 ? diff : Money.zero();
        }
        return Money.zero();
    }

    private static Integer partialDays(Employee emp, PayrollRun run) {
        if (emp == null || run == null || run.getCycleStart() == null || run.getCycleEnd() == null) return null;
        return EmploymentWindow.partialDays(emp, run.getCycleStart(), run.getCycleEnd());
    }

    private static int cycleDays(PayrollRun run) {
        if (run == null || run.getCycleStart() == null || run.getCycleEnd() == null) return 0;
        return EmploymentWindow.cycleDays(run.getCycleStart(), run.getCycleEnd());
    }

    private static BigDecimal normalizePartial(BigDecimal regularNet, BigDecimal baseTds, Integer partialDays, int cycleDays) {
        if (partialDays == null) return regularNet;
        if (partialDays <= 0 || cycleDays <= 0) return null;
        // TDS is computed on full annual income rather than prorated, so keep it unscaled when projecting full-month net.
        BigDecimal scaled = regularNet.add(baseTds)
                .multiply(BigDecimal.valueOf(cycleDays), Money.MC)
                .divide(BigDecimal.valueOf(partialDays), Money.MC)
                .subtract(baseTds);
        return scaled.signum() < 0 ? Money.zero() : Money.of(scaled);
    }

    private static String buildReason(EmployeePay curr, EmployeePay prev, boolean normalized) {
        List<String> parts = new ArrayList<>();
        if (curr.bonus.signum() > 0) parts.add("includes ₹" + Money.inr(curr.bonus) + " bonus");
        if (curr.performanceAllowance.signum() > 0) parts.add("includes ₹" + Money.inr(curr.performanceAllowance) + " performance allowance");
        if (curr.arrears.signum() > 0) parts.add("includes ₹" + Money.inr(curr.arrears) + " arrears");
        if (curr.lopDays > 0) parts.add(formatDays(curr.lopDays) + " LOP day(s)");
        else if (prev.lopDays > 0) parts.add("previous month had " + formatDays(prev.lopDays) + " LOP day(s)");
        if (normalized) parts.add("full-month equivalent");
        return String.join(", ", parts);
    }

    private static String formatDays(double days) {
        return days == Math.floor(days) ? String.valueOf((long) days) : BigDecimal.valueOf(days).stripTrailingZeros().toPlainString();
    }

    private static Map<String, EmployeePay> payByEmployee(List<PayrollRecord> list) {
        Map<String, EmployeePay> out = new LinkedHashMap<>();
        for (PayrollRecord r : list) {
            if (r.getEmployeeId() == null) continue;
            out.merge(r.getEmployeeId(), EmployeePay.of(r), EmployeePay::add);
        }
        return out;
    }

    private record AdjustedPay(BigDecimal regularNet, BigDecimal baseTds) {}

    private record EmployeePay(BigDecimal netPay, BigDecimal grossEarnings, BigDecimal basic, BigDecimal hra,
                               BigDecimal bonus, BigDecimal performanceAllowance, BigDecimal arrears,
                               BigDecimal tds, double lopDays) {
        static EmployeePay of(PayrollRecord r) {
            return new EmployeePay(
                    Money.nz(r.getNetPay()), Money.nz(r.getGrossEarnings()),
                    Money.nz(r.getBasic()), Money.nz(r.getHra()),
                    Money.nz(r.getBonus()), Money.nz(r.getPerformanceAllowance()), Money.nz(r.getArrears()),
                    Money.nz(r.getTds()), r.getLopDays() == null ? 0.0 : r.getLopDays());
        }

        EmployeePay add(EmployeePay o) {
            return new EmployeePay(
                    Money.add(netPay, o.netPay), Money.add(grossEarnings, o.grossEarnings),
                    Money.add(basic, o.basic), Money.add(hra, o.hra),
                    Money.add(bonus, o.bonus), Money.add(performanceAllowance, o.performanceAllowance), Money.add(arrears, o.arrears),
                    Money.add(tds, o.tds), lopDays + o.lopDays);
        }

        BigDecimal oneOffTotal() {
            return Money.add(Money.add(bonus, performanceAllowance), arrears);
        }
    }
}
