package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.Employee;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.PayrollRun;
import com.ofps.model.Payslip;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayslipRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * When an employee hears about a change to their own pay (owner's rule, 2026-12-10): on payslip day, with the payslip of the month
 * the change is paid in, not the day HR approves it. HR's decision still reaches the manager or Admin who asked at once; the
 * employee learns it from the payslip and the notice sent with it, and their Pay Updates page, profile and tax page show the new
 * figures only from then.
 *
 * <p>"The payslip is out" means the employee can see it: Locked (a finalised run) or PAID (the months before OFPS ran payroll).
 * A raise is news with the payslip of the month it starts in; one back-dated into months already paid is news with the payslip that
 * pays its arrears. A bonus, performance allowance or arrears payment is news with the payslip of its own month.
 */
@Service
public class EmployeePayNews {

    @Autowired private PayslipRepository payslips;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private SalaryRevisionService revisions;
    @Autowired private CompensationStructure structure;
    @Autowired private NotificationService notifications;
    @Autowired private CompensationResolver resolver;

    // ── Is it out yet? ────────────────────────────────────────────────────────

    /** The pay months (as their cycle starts) whose payslip this employee can see. */
    public java.util.Set<LocalDate> releasedCycles(String employeeId) {
        java.util.Set<LocalDate> out = new java.util.HashSet<>();
        if (employeeId == null) return out;
        for (Payslip p : payslips.findByEmployeeIdAndStatusIn(employeeId, Payslip.EMPLOYEE_VISIBLE_STATUSES)) {
            LocalDate start = cycleStartOf(p);
            if (start != null) out.add(start);
        }
        return out;
    }

    /** The pay month (its cycle start) whose payslip first carries this raise or salary change, or null when it has no month. */
    public LocalDate newsCycle(SalaryRevision rev, Map<Long, List<CompensationRequest>> arrearsByRaise) {
        if (rev == null || rev.getEffectiveFrom() == null) return null;
        LocalDate month = rev.getEffectiveFrom();
        if (rev.getRequestId() != null) {
            for (CompensationRequest a : arrearsByRaise.getOrDefault(rev.getRequestId(), List.of())) {
                if (a.getEffectiveFrom() != null && a.getEffectiveFrom().isAfter(month)) month = a.getEffectiveFrom();
            }
        }
        return month;
    }

    /** Arrears payments queued by raises, by the raise's request id. */
    public Map<Long, List<CompensationRequest>> arrearsByRaise(List<SalaryRevision> revs) {
        List<Long> ids = revs.stream().map(SalaryRevision::getRequestId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        return requests.findBySourceRequestIdInAndDeletedAtIsNull(ids).stream()
                .filter(a -> a.getStatus() != Status.REJECTED && a.getStatus() != Status.CANCELLED && a.getStatus() != Status.REVOKED)
                .filter(a -> a.getSourceRequestId() != null)
                .collect(Collectors.groupingBy(CompensationRequest::getSourceRequestId));
    }

    /** Whether the employee may see this salary change yet. A change with no month (an old profile edit) always could be seen. */
    public boolean isOut(SalaryRevision rev, Map<Long, List<CompensationRequest>> arrearsByRaise, java.util.Set<LocalDate> released) {
        LocalDate month = newsCycle(rev, arrearsByRaise);
        return month == null || released.contains(month);
    }

    /** Whether the employee may see this one-off payment yet: once the payslip that pays it is out. */
    public static boolean isOut(CompensationRequest payment, java.util.Set<LocalDate> released) {
        return payment.getEffectiveFrom() == null || released.contains(payment.getEffectiveFrom());
    }

    // ── What the employee is shown as their pay ───────────────────────────────

    /**
     * The Monthly Gross to show the employee: the one their latest payslip was worked out on, so a raise HR has approved is not
     * shown before the payslip that brings it. With no payslip out yet, the one on their record.
     */
    public BigDecimal monthlyGrossShown(Employee emp) {
        if (emp == null) return BigDecimal.ZERO;
        LocalDate latest = releasedCycles(emp.getEmployeeId()).stream().max(Comparator.naturalOrder()).orElse(null);
        if (latest == null) return CompensationResolver.currentMonthlyGross(emp);
        // the record may already hold a raise for a later month: show what the latest payslip was worked out on
        return resolver.monthlyGrossFor(emp, latest);
    }

    // ── The notice sent with the payslip ──────────────────────────────────────

    /**
     * The changes this payslip is the first to carry, one line each: "Raise: Annual CTC ₹8,40,000 → ₹9,24,000 (Monthly Gross
     * ₹77,000) from NOV 2026 pay", "Bonus ₹20,000". Empty when nothing in it is new.
     */
    public List<String> newsLines(String employeeId, LocalDate cycleStart) {
        List<String> lines = new ArrayList<>();
        if (employeeId == null || cycleStart == null) return lines;
        List<SalaryRevision> revs = revisions.listForEmployee(employeeId);
        Map<Long, List<CompensationRequest>> arrears = arrearsByRaise(revs);
        for (SalaryRevision rev : revs) {
            if (!rev.shownToEmployee() || !cycleStart.equals(newsCycle(rev, arrears))) continue;
            String from = rev.getEffectiveFrom() == null ? "" : " from " + PayPeriodCalculator.payMonthLabel(rev.getEffectiveFrom()) + " pay";
            if (SalaryRevision.SOURCE_STRUCTURE_RULE.equals(rev.getSource()) && rev.getNewSalary() != null) {
                // the company's re-working: the CTC is what it was, the gross is what is left of it after the company's own costs
                lines.add("Salary structure updated" + from + ": your Annual CTC"
                        + (rev.getNewAnnualCtc() != null ? " of ₹" + Money.inr(rev.getNewAnnualCtc()) : "")
                        + " now includes the company's own contributions (employer PF where it applies, and ₹1,000 health insurance)"
                        + (rev.getOldSalary() != null && rev.getOldSalary().compareTo(rev.getNewSalary()) == 0
                            // a CTC that was never on record is filled in from the gross, which stays as it was
                            ? "; your Monthly Gross stays ₹" + Money.inr(rev.getNewSalary())
                            : ", so your Monthly Gross is ₹" + Money.inr(rev.getNewSalary())
                              + (rev.getOldSalary() != null ? " (was ₹" + Money.inr(rev.getOldSalary()) + ")" : ""))
                        + ".");
                continue;
            }
            if (rev.getNewAnnualCtc() != null && rev.getOldAnnualCtc() != null) {
                lines.add("Salary revised: Annual CTC ₹" + Money.inr(rev.getOldAnnualCtc()) + " → ₹" + Money.inr(rev.getNewAnnualCtc())
                        + (rev.getNewSalary() != null ? " (Monthly Gross ₹" + Money.inr(rev.getNewSalary()) + ")" : "") + from + ".");
            } else if (rev.getNewSalary() != null) {
                lines.add("Salary revised: Monthly Gross ₹" + Money.inr(rev.getNewSalary()) + from + ".");
            }
        }
        for (CompensationRequest r : requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(employeeId,
                CompensationRequestRepository.ADJUSTMENT_KINDS, List.of(Status.APPROVED, Status.APPLIED))) {
            if (r.getAmount() == null || r.getAmount().signum() <= 0 || !cycleStart.equals(r.getEffectiveFrom())) continue;
            lines.add(structure.labelOf(CompensationStructure.codeOf(r), r.getKind()) + " ₹" + Money.inr(r.getAmount())
                    + (r.getKind() == Kind.ARREARS ? " (arrears of an earlier salary revision)" : "") + ".");
        }
        return lines;
    }

    /**
     * Tells the employee, in the app, what changed in the payslip just sent to them. Called once per payslip, when it is first
     * sent; nothing is said when nothing in it is new. Never throws: a notice that cannot be saved must not undo a payslip sent.
     */
    public void announceWithPayslip(Employee emp, PayrollRun run) {
        try {
            if (emp == null || run == null || run.getCycleStart() == null) return;
            List<String> lines = newsLines(emp.getEmployeeId(), run.getCycleStart());
            if (lines.isEmpty()) return;
            String month = PayPeriodCalculator.payMonthLabel(run.getCycleStart());
            String message = "Your " + month + " payslip includes: " + String.join(" ", lines);
            notifications.notify(emp.getEmployeeId(), Category.PAYSLIP_GENERATED, fit("Your pay has changed from " + month),
                    fit(message), "success", null);
        } catch (Exception e) {
            System.err.println("[EmployeePayNews] could not tell " + (emp == null ? "?" : emp.getEmployeeId())
                    + " about the pay changes in their payslip: " + e.getMessage());
        }
    }

    private static String fit(String s) {
        return s == null || s.length() <= 255 ? s : s.substring(0, 254) + "…";
    }

    /** The cycle start of the pay month a payslip is for, whatever spelling its month has; null when it cannot be read. */
    static LocalDate cycleStartOf(Payslip p) {
        if (p == null || p.getYear() == null || p.getMonth() == null) return null;
        String month = PayPeriodCalculator.canonicalMonthName(p.getMonth());
        if (month == null) return null;
        YearMonth pm = YearMonth.of(p.getYear(), java.time.Month.valueOf(month.toUpperCase(Locale.ENGLISH)));
        return PayPeriodCalculator.cycleStartOf(pm.getMonthValue(), pm.getYear());
    }
}
