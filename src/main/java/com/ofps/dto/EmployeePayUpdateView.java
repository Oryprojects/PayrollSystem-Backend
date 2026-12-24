package com.ofps.dto;

import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.service.PayPeriodCalculator;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * One entry in an employee's Pay Updates: a change to their salary, or a one-off amount added to a month's pay. Deliberately neither
 * stored row. The salary revision and the compensation request both hold the reason a manager gave HR, who proposed it and who
 * decided it; none of that is the employee's to read, so none of it is here.
 *
 * <p>Salary changes ({@code INCREMENT}, {@code REVERSAL}, {@code REVISION}) carry the old and new figures. One-off payments
 * ({@code BONUS}, {@code PERFORMANCE_ALLOWANCE}, {@code ARREARS}) carry an amount, the pay month it is paid in and where it has got
 * to: {@code UPCOMING} (HR approved it, it waits for that month's payroll) or {@code IN_PAYROLL} (it is a line in that month's run).
 *
 * @param id         unique across both sources ({@code REV-12}, {@code REQ-7})
 * @param payMonth   the pay month a salary change applies from, or a one-off is paid in, such as {@code DEC 2026}; null for a
 *                   profile edit, which has none
 * @param detail     arrears only: the months the money is for
 * @param recordedAt when HR recorded it
 */
public record EmployeePayUpdateView(
        String id, String kind, String title, String payMonth, String state, BigDecimal amount, String detail,
        BigDecimal oldSalary, BigDecimal newSalary, BigDecimal oldAnnualCtc, BigDecimal newAnnualCtc,
        String changedBy, LocalDateTime recordedAt) {

    public static final String STATE_UPCOMING = "UPCOMING";
    public static final String STATE_IN_PAYROLL = "IN_PAYROLL";

    /** A salary change, from what the employee already reads of their salary history. */
    public static EmployeePayUpdateView of(EmployeeSalaryRevisionView r) {
        return new EmployeePayUpdateView("REV-" + r.id(), r.kind(), r.title(), r.effectiveMonth(), null, null, null,
                r.oldSalary(), r.newSalary(), r.oldAnnualCtc(), r.newAnnualCtc(), r.changedBy(), r.changedAt());
    }

    /**
     * A one-off payment HR approved. {@code title} is the pay type's name ("Festival bonus (Diwali)"); arrears a raise produced are
     * headed as what they are. Nothing of the request's reason, proposer or decider is copied.
     */
    public static EmployeePayUpdateView ofPayment(CompensationRequest r, String title) {
        boolean fromRaise = r.getKind() == Kind.ARREARS && CompensationRequest.SOURCE_INCREMENT.equals(r.getSource());
        return new EmployeePayUpdateView("REQ-" + r.getId(), r.getKind().name(),
                fromRaise ? "Arrears from your salary increment" : title,
                PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom()),
                r.getStatus() == CompensationRequest.Status.APPLIED ? STATE_IN_PAYROLL : STATE_UPCOMING,
                r.getAmount(), r.getKind() == Kind.ARREARS ? monthsFor(r.getRelatesFrom(), r.getRelatesTo()) : null,
                null, null, null, null, null,
                r.getReviewedAt() != null ? r.getReviewedAt() : r.getCreatedAt());
    }

    /** "For NOV 2026" or "For NOV 2026 to JAN 2027"; null when the request does not say. */
    static String monthsFor(LocalDate from, LocalDate to) {
        if (from == null) return null;
        String first = PayPeriodCalculator.payMonthLabel(from);
        if (to == null || to.equals(from)) return "For " + first;
        return "For " + first + " to " + PayPeriodCalculator.payMonthLabel(to);
    }
}
