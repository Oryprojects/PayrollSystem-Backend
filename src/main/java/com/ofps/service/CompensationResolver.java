package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.common.SalaryStructure;
import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.SalaryRevisionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What an employee's pay was for a given pay cycle.
 *
 * <p>Payroll used to read the employee row's CTC as it is today for whatever cycle it was computing. That is only right while the
 * CTC never changes. An approved increment changes the employee row at once (so every other screen shows it), but it takes effect
 * from a cycle: a cycle that opened BEFORE it must still compute at the old CTC, whether it is the one still open or an old month
 * being reprocessed. So the figure for a cycle is "the CTC before the next approved increment that comes after this cycle began"
 * and, when there is no such increment, the employee row's current figure.
 *
 * <p>The company's re-working of every Monthly Gross under the CTC rule of 2026-12-10 ({@link SalaryStructure}) is the other change
 * that takes effect from a pay month: a month before it keeps the gross in force then. Whichever of the two comes first after a
 * month says what that month was on.
 *
 * <p>This is the one place that rule lives; the pay run, the forecast and the HR attendance view all ask here.
 */
@Service
public class CompensationResolver {

    private final CompensationRequestRepository requests;

    /** Optional so a resolver built by hand in a test needs none: without it no re-working is on record. */
    @Autowired(required = false)
    private SalaryRevisionRepository revisions;

    public CompensationResolver(CompensationRequestRepository requests) {
        this.requests = requests;
    }

    void setRevisions(SalaryRevisionRepository revisions) {
        this.revisions = revisions;
    }

    /**
     * The employee's annual CTC for the pay cycle opening on {@code cycleStart}. A null cycle start (a record with no cycle) means
     * "now": the employee row's figure.
     */
    public BigDecimal annualCtcFor(Employee employee, LocalDate cycleStart) {
        BigDecimal before = annualCtcBeforeNextIncrement(employee.getEmployeeId(), cycleStart);
        return before != null ? before : currentAnnualCtc(employee);
    }

    /**
     * The employee's Monthly Gross for the pay cycle opening on {@code cycleStart}: the figure on their record, or, for a
     * cycle before an approved raise, the gross that went with the CTC of that time. This is what payroll pays on.
     */
    public BigDecimal monthlyGrossFor(Employee employee, LocalDate cycleStart) {
        CompensationRequest next = nextIncrementAfter(employee.getEmployeeId(), cycleStart);
        SalaryRevision rule = nextReworkingAfter(employee.getEmployeeId(), cycleStart);
        // the re-working comes first, or in the same month as the raise: what was in force before it (worked out, when it was
        // written, the way this method does, so it is the raise's old gross when they start together)
        if (rule != null && positive(rule.getOldSalary())
                && (next == null || next.getEffectiveFrom() == null || !rule.getEffectiveFrom().isAfter(next.getEffectiveFrom()))) {
            return Money.of(rule.getOldSalary());
        }
        if (next == null || next.getOldAnnualCtc() == null) return currentMonthlyGross(employee);
        // what was in force then, when the raise kept it; raises approved before 2026-12-01 kept only the CTC, and the gross then
        // went with it by the proportion the record had
        return positive(next.getOldMonthlyGross()) ? Money.of(next.getOldMonthlyGross())
                : proportionalGross(employee, next.getOldAnnualCtc());
    }

    private SalaryRevision nextReworkingAfter(String employeeId, LocalDate cycleStart) {
        if (revisions == null || employeeId == null || cycleStart == null) return null;
        return revisions.findFirstByEmployeeIdAndSourceAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(
                employeeId, SalaryRevision.SOURCE_STRUCTURE_RULE, cycleStart).orElse(null);
    }

    /**
     * The employee as they were engaged in the pay cycle opening on {@code cycleStart}. A month before their move to Full-Time
     * is still an intern's (no PF unless interns get it): the record itself when there is no such move after the cycle, else a
     * copy carrying the intern's type and role, which is never saved.
     */
    public Employee employeeAsOf(Employee employee, LocalDate cycleStart) {
        if (employee.getEmployeeId() == null || cycleStart == null) return employee;
        return requests.approvedConversionAfter(employee.getEmployeeId(), cycleStart).map(conversion -> {
            Employee then = new Employee();
            org.springframework.beans.BeanUtils.copyProperties(employee, then);
            then.setEmploymentType(conversion.getOldEmploymentType());
            then.setDesignation(conversion.getOldDesignation());
            // not on the probation the move started either: that begins with the Full-Time pay month (older requests keep none)
            if (conversion.getOldStatus() != null) {
                then.setStatus(conversion.getOldStatus());
                then.setProbationEndDate(conversion.getOldProbationEndDate());
                then.setProbationMonths(conversion.getOldProbationMonths());
            }
            if (java.util.Objects.equals(then.getRole(), conversion.getNewDesignation())) then.setRole(conversion.getOldDesignation());
            return then;
        }).orElse(employee);
    }

    /** The Monthly Gross on the record; with none, a twelfth of the Annual CTC; zero with neither. */
    public static BigDecimal currentMonthlyGross(Employee employee) {
        if (positive(employee.getSalary())) return Money.of(employee.getSalary());
        return Money.of(Money.nz(employee.getAnnualCtc()).divide(BigDecimal.valueOf(12), Money.MC));
    }

    /**
     * The Monthly Gross that goes with {@code annualCtc} for this employee under the company's CTC rule: CTC / 12
     * ({@link SalaryStructure#monthlyGrossFor(Employee, BigDecimal)}). Zero for no CTC.
     */
    public static BigDecimal monthlyGrossForCtc(Employee employee, BigDecimal annualCtc) {
        BigDecimal gross = SalaryStructure.monthlyGrossFor(employee, annualCtc);
        return Money.of(gross == null ? BigDecimal.ZERO : gross);
    }

    /**
     * The Monthly Gross a raise to {@code newAnnualCtc} gives: by the CTC rule for a record that is on it. A record that is
     * not (entered while the CTC also held employer PF and health insurance, say) keeps its own proportion of gross to CTC, so
     * a raise can never lower the pay.
     */
    public static BigDecimal raisedGross(Employee employee, BigDecimal newAnnualCtc) {
        return SalaryStructure.agrees(employee, currentMonthlyGross(employee), currentAnnualCtc(employee))
                ? monthlyGrossForCtc(employee, newAnnualCtc) : proportionalGross(employee, newAnnualCtc);
    }

    /** The other way round: the annual CTC a Monthly Gross of {@code monthly} belongs to under the CTC rule. Zero for no gross. */
    public static BigDecimal annualCtcForMonthlyGross(Employee employee, BigDecimal monthly) {
        BigDecimal ctc = SalaryStructure.annualCtcFor(employee, monthly);
        return Money.of(ctc == null ? BigDecimal.ZERO : ctc);
    }

    /**
     * How a raise approved before 2026-12-01 moved the gross (it kept no gross of its own): the record's gross scaled by the CTC.
     * Only for months before such a raise, which were all priced this way.
     */
    static BigDecimal proportionalGross(Employee employee, BigDecimal annualCtc) {
        BigDecimal ctc = Money.nz(annualCtc);
        if (employee == null || !positive(employee.getSalary())) {
            return Money.of(ctc.divide(BigDecimal.valueOf(12), Money.MC));
        }
        BigDecimal current = currentAnnualCtc(employee);
        if (ctc.compareTo(current) == 0) return Money.of(employee.getSalary());
        return Money.of(employee.getSalary().multiply(ctc, Money.MC).divide(current, Money.MC));
    }

    /**
     * The annual figure a one-off payment's range is worked from, for the pay month opening on {@code cycleStart} (null: now).
     * "Months of pay" means months of the Monthly Gross the person was actually on then (so twelve of them); every other range is a
     * share of the annual CTC of then.
     */
    public BigDecimal rangeBase(CompensationStructure.PayType type, Employee employee, LocalDate cycleStart) {
        if (type.basis() == CompensationStructure.Basis.MONTHS_OF_PAY) {
            BigDecimal monthly = cycleStart == null ? currentMonthlyGross(employee) : monthlyGrossFor(employee, cycleStart);
            return positive(monthly) ? monthly.multiply(BigDecimal.valueOf(12)) : monthly;
        }
        return cycleStart == null ? currentAnnualCtc(employee) : annualCtcFor(employee, cycleStart);
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    /**
     * The CTC the employee had before their next approved increment after {@code cycleStart}; null when there is none (the
     * employee row's current figure is then right for that cycle).
     */
    BigDecimal annualCtcBeforeNextIncrement(String employeeId, LocalDate cycleStart) {
        CompensationRequest next = nextIncrementAfter(employeeId, cycleStart);
        return next == null ? null : next.getOldAnnualCtc();
    }

    private CompensationRequest nextIncrementAfter(String employeeId, LocalDate cycleStart) {
        if (employeeId == null || cycleStart == null) return null;
        return requests.firstApprovedIncrementAfter(employeeId, cycleStart).orElse(null);
    }

    /**
     * The employee's annual CTC as it stands: the one on the record, else (a record that never had one) 12 x the Monthly Gross, as
     * the records that have one hold it. Never the monthly figure itself (Bug-013): raise limits and bonus ranges are percentages
     * of this. Zero when there is no pay on record.
     */
    public static BigDecimal currentAnnualCtc(Employee employee) {
        if (positive(employee.getAnnualCtc())) return employee.getAnnualCtc();
        return positive(employee.getSalary()) ? Money.of(employee.getSalary().multiply(BigDecimal.valueOf(12))) : Money.zero();
    }
}
