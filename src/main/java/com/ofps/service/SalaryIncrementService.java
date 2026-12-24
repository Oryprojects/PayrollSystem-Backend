package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Puts an APPROVED increment into effect. Runs inside the approval transaction, so a decision and its effect are one commit.
 *
 * <p>The employee row changes at once, so every other screen shows the new CTC, but the increment only takes effect from its own
 * pay cycle: {@link CompensationResolver} keeps a cycle that opened earlier on the old figure. Open pay runs that the increment
 * does reach are brought up to date after the commit ({@link CompensationPayrollSync}).
 */
@Service
public class SalaryIncrementService {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private SalaryRevisionService salaryRevisionService;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private AuditLogService auditLogService;
    @Autowired private IncrementArrearsService arrearsService;
    @Autowired(required = false) private ApplicationEventPublisher events;

    /**
     * Moves the employee's annual CTC and monthly salary together, logs the revision, stamps the request as applied and publishes
     * {@link CompensationChangedEvent}.
     *
     * @throws ResponseStatusException 409 if the employee's CTC is no longer the one the request was based on (someone changed it
     *         in between): applying a raise computed from a stale figure would silently overwrite that change
     */
    public void apply(CompensationRequest request, String approver) {
        apply(request, approver, java.util.Set.of());
    }

    /** @param fullMonths months with no payroll whose salary was skipped: a whole month at the new pay is owed for each */
    public void apply(CompensationRequest request, String approver, java.util.Set<LocalDate> fullMonths) {
        Employee emp = employeeRepository.findByEmployeeId(request.getEmployeeId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Employee " + request.getEmployeeId() + " no longer exists."));

        BigDecimal currentCtc = CompensationResolver.currentAnnualCtc(emp);
        BigDecimal oldCtc = request.getOldAnnualCtc();
        BigDecimal newCtc = request.getNewAnnualCtc();
        if (currentCtc.compareTo(oldCtc) != 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    emp.getName() + "'s CTC is now ₹" + Money.inr(currentCtc) + ", not the ₹" + Money.inr(oldCtc)
                            + " this proposal was based on. Reject it and ask for a new one.");
        }

        // A raise that starts in the past leaves the signed-off months short. What they are owed is worked out on the record as it
        // stands BEFORE the raise: months priced before the CTC rule went by the proportion of gross to CTC the record had then,
        // and the raise itself now sets the gross by the rule (a skipped month that is not a real one is refused here, before any
        // change). A move to Full-Time starts in an open month, so nothing already paid is owed.
        IncrementArrearsService.Plan arrears = request.isConversion() ? null
                : arrearsService.plan(emp.getEmployeeId(), oldCtc, newCtc, request.getEffectiveFrom(), LocalDate.now(), fullMonths);

        BigDecimal oldSalary = emp.getSalary();
        // by the CTC rule once the record is on it, else in the record's own proportion; a move to Full-Time states both
        BigDecimal newSalary = request.isConversion() ? request.getNewMonthlyGross() : CompensationResolver.raisedGross(emp, newCtc);
        if (request.isConversion()) moveToFullTime(emp, request);
        emp.setAnnualCtc(Money.of(newCtc));
        emp.setSalary(newSalary);
        employeeRepository.save(emp);

        salaryRevisionService.recordIncrement(emp.getEmployeeId(), oldSalary, newSalary, oldCtc, newCtc,
                approver, request.getReason(), request.getEffectiveFrom(), request.getId());

        // what was in force before, so an earlier month is priced on exactly that
        if (oldSalary != null) request.setOldMonthlyGross(Money.of(oldSalary));
        request.setNewMonthlyGross(newSalary);
        request.setAppliedAt(LocalDateTime.now());
        requests.save(request);

        if (request.isConversion()) {
            // it starts in a month that is still open, so nothing already paid is owed
            auditLogService.log(approver, "INTERN_CONVERSION", "PAYROLL",
                    emp.getEmployeeId() + " (" + emp.getName() + ") moved to Full-Time: " + request.getOldDesignation() + " -> "
                            + request.getNewDesignation() + ", ₹" + Money.inr(oldSalary) + " -> ₹" + Money.inr(newSalary)
                            + " a month from " + PayPeriodCalculator.payMonthLabel(request.getEffectiveFrom()) + " pay (request #"
                            + request.getId() + ", proposed by " + request.getCreatedBy() + ")");
            publishChanged(emp, request, approver);
            return;
        }

        // the signed-off months are final, so the difference is owed as arrears in the first pay month that can still take it
        if (!arrears.isEmpty()) {
            queueArrears(request, emp, arrears, approver);
        }

        auditLogService.log(approver, "SALARY_INCREMENT", "PAYROLL",
                "Increment for " + emp.getEmployeeId() + " (" + emp.getName() + "): ₹" + Money.inr(oldCtc) + " -> ₹"
                        + Money.inr(newCtc) + " a year from " + PayPeriodCalculator.payMonthLabel(request.getEffectiveFrom())
                        + " pay (request #" + request.getId() + ", proposed by " + request.getCreatedBy() + ")"
                        + (arrears.noRecordMonths().isEmpty() ? ""
                                : ". No payroll record for " + String.join(", ", arrears.noRecordMonths()) + ": nothing queued for them.")
                        + (fullMonths.isEmpty() ? "" : ". Salary skipped, a whole month at the new pay queued for "
                                + fullMonths.stream().sorted().map(PayPeriodCalculator::payMonthLabel).collect(Collectors.joining(", ")) + "."));

        publishChanged(emp, request, approver);
    }

    private void publishChanged(Employee emp, CompensationRequest request, String actor) {
        if (events != null) {
            events.publishEvent(new CompensationChangedEvent(
                    emp.getEmployeeId(), request.getId(), request.getEffectiveFrom(), actor));
        }
    }

    /** The role and employment type of an approved move to Full-Time, on the employee record. */
    private void moveToFullTime(Employee emp, CompensationRequest request) {
        String designation = emp.getDesignation() != null ? emp.getDesignation() : emp.getRole();
        if (!com.ofps.common.EmployeeStatuses.isIntern(emp.getEmploymentType(), designation)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    emp.getName() + " is no longer an intern. Reject this request.");
        }
        request.setOldDesignation(designation);
        request.setOldEmploymentType(emp.getEmploymentType());
        request.setOldStatus(emp.getStatus());
        request.setOldProbationEndDate(emp.getProbationEndDate());
        request.setOldProbationMonths(emp.getProbationMonths());
        setRoleWith(emp, designation, request.getNewDesignation());
        emp.setDesignation(request.getNewDesignation());
        emp.setEmploymentType("Full-Time");
        startProbation(emp, request);
    }

    /**
     * An intern's probation runs alongside the internship, from the date of joining (owner's rule, 23-Dec-2026), so the move to
     * Full-Time does not restart it: what is on the record stays, "not applicable" included. A record with none (an intern added
     * before that rule) gets it now, still counted from the date of joining, for the months chosen on the request (6 when none).
     * A status that is not Active or Probation (Notice Period, On Leave) is left as it is.
     */
    private static void startProbation(Employee emp, CompensationRequest request) {
        if (emp.getProbationEndDate() != null || Integer.valueOf(0).equals(emp.getProbationMonths())) return;
        int months = request.getProbationMonths() != null ? request.getProbationMonths()
                : com.ofps.common.EmploymentPeriods.DEFAULT_PROBATION_MONTHS;
        boolean ordinary = emp.getStatus() == null || emp.getStatus().isBlank()
                || "Active".equalsIgnoreCase(emp.getStatus()) || "Probation".equalsIgnoreCase(emp.getStatus());
        emp.setProbationMonths(months);
        if (months > 0) {
            java.time.LocalDate end = com.ofps.common.EmploymentPeriods.endOf(
                    emp.getJoinDate() != null ? emp.getJoinDate() : request.getEffectiveFrom(), months);
            emp.setProbationEndDate(end);
            if (ordinary) emp.setStatus(end.isBefore(request.getEffectiveFrom()) ? "Active" : "Probation");
        } else {
            emp.setProbationEndDate(null);
            if (ordinary) emp.setStatus("Active");
        }
    }

    /** The role field often just repeats the designation (the Add Employee form fills it so): keep it in step when it does. */
    private static void setRoleWith(Employee emp, String designationBefore, String designationAfter) {
        if (emp.getRole() == null || emp.getRole().equals(designationBefore)
                || com.ofps.common.EmployeeStatuses.isIntern(null, emp.getRole())) {
            emp.setRole(designationAfter);
        }
    }

    /**
     * The arrears an increment owes, as a compensation request of its own: already APPROVED (HR approved the raise it comes from; the
     * amount is arithmetic, not a judgement), waiting for its pay month's run like any other adjustment.
     */
    private void queueArrears(CompensationRequest increment, Employee emp, IncrementArrearsService.Plan plan, String approver) {
        CompensationRequest a = new CompensationRequest();
        a.setKind(CompensationRequest.Kind.ARREARS);
        a.setPayType(CompensationStructure.ARREARS_FROM_RAISE);
        a.setRelatesFrom(plan.cycles().stream().filter(c -> c.arrears().signum() > 0).map(IncrementArrearsService.CycleArrears::cycleStart)
                .min(java.util.Comparator.naturalOrder()).orElse(null));
        a.setRelatesTo(plan.cycles().stream().filter(c -> c.arrears().signum() > 0).map(IncrementArrearsService.CycleArrears::cycleStart)
                .max(java.util.Comparator.naturalOrder()).orElse(null));
        a.setEmployeeId(emp.getEmployeeId());
        a.setEmployeeName(emp.getName());
        a.setDepartment(emp.getDepartment());
        a.setAmount(plan.total());
        a.setEffectiveFrom(plan.payInCycleStart());
        a.setReason(arrearsReason(increment, plan));
        a.setSource(CompensationRequest.SOURCE_INCREMENT);
        a.setSourceRequestId(increment.getId());
        a.setStatus(CompensationRequest.Status.APPROVED);
        a.setReviewedBy(approver);
        a.setReviewedAt(LocalDateTime.now());
        a.setReviewNote("Worked out from the approved raise (request #" + increment.getId() + ").");
        a.setCreatedBy(approver);
        a.setUpdatedBy(approver);
        requests.save(a);

        auditLogService.log(approver, "SALARY_INCREMENT_ARREARS", "PAYROLL",
                "Arrears of ₹" + Money.inr(plan.total()) + " for " + emp.getEmployeeId() + " (" + emp.getName() + ") queued for "
                        + PayPeriodCalculator.payMonthLabel(plan.payInCycleStart()) + " pay, from increment #" + increment.getId());
    }

    /** The working, in words, so whoever reviews the line on a payslip can check it on a calculator. */
    static String arrearsReason(CompensationRequest increment, IncrementArrearsService.Plan plan) {
        StringBuilder sb = new StringBuilder("Arrears for the raise from ")
                .append(PayPeriodCalculator.payMonthLabel(increment.getEffectiveFrom()))
                .append(" pay (request #").append(increment.getId()).append(", ₹").append(Money.inr(increment.getOldAnnualCtc()))
                .append(" -> ₹").append(Money.inr(increment.getNewAnnualCtc())).append(" a year): ");
        boolean first = true;
        for (IncrementArrearsService.CycleArrears c : plan.cycles()) {
            if (!first) sb.append("; ");
            first = false;
            sb.append(c.payMonth()).append(" ");
            if (c.skipped() != null) sb.append(c.skipped());
            else if (c.fullMonth()) {
                sb.append("whole month ₹").append(Money.inr(c.arrears())).append(" (salary skipped, paid in full at the new CTC)");
            } else {
                sb.append("₹").append(Money.inr(c.arrears())).append(" on ₹").append(Money.inr(c.earned())).append(" earned");
                // an earlier raise already made up part of this month: say what it was paid at, or the figure does not check
                if (c.paidAt() != null) sb.append(" (paid at ₹").append(Money.inr(c.paidAt())).append(" a year)");
            }
        }
        sb.append('.');
        // tax follows the year the money is received in: say how much of it is for an earlier year
        BigDecimal earlier = plan.earlierYearAmount();
        if (earlier.signum() > 0) {
            sb.append(" Of this ₹").append(Money.inr(earlier)).append(" is for an earlier financial year than the pay month's (")
                    .append(plan.payFinancialYear()).append(").");
        }
        return sb.toString();
    }
}
