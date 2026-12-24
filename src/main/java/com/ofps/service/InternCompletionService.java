package com.ofps.service;

import com.ofps.common.EmployeeStatuses;
import com.ofps.common.EmploymentPeriods;
import com.ofps.common.Money;
import com.ofps.common.SalaryStructure;
import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Moves an intern whose internship is over to Full-Time, on the role and Monthly Gross entered for them when they joined
 * (owner's rule, 23-Dec-2026). Full-Time pay starts with the first pay cycle that begins after the internship's last day.
 * Their probation has been running since they joined and is not restarted. An intern with no Full-Time terms on record is
 * left alone: the manager proposes the move and HR approves it.
 */
@Service
public class InternCompletionService {

    private static final Logger log = LoggerFactory.getLogger(InternCompletionService.class);

    /** Who the move is recorded as made by. */
    static final String ACTOR = "system";

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private SalaryIncrementService incrementService;
    @Autowired private PayableCycles payableCycles;

    /**
     * Makes every move that is due by {@code asOf}: one whose first Full-Time cycle has started by that day.
     *
     * @return the employee ids moved
     */
    @Transactional
    public List<String> completeDue(LocalDate asOf) {
        List<String> moved = new ArrayList<>();
        List<Employee> due = employeeRepository.findAll().stream().filter(InternCompletionService::awaitingFullTime).toList();
        if (due.isEmpty()) return moved;
        LocalDate lastSignedOff = payableCycles.runsByCycleStart().values().stream()
                .filter(PayableCycles::isSignedOff).map(PayrollRun::getCycleStart)
                .max(LocalDate::compareTo).orElse(null);
        for (Employee e : due) {
            LocalDate from = firstCycleAfter(e.getInternshipEndDate());
            // a month already signed off on the intern's pay stays paid as it was: the move starts after the last such month
            if (lastSignedOff != null && !lastSignedOff.isBefore(from)) from = PayPeriodCalculator.shiftCycle(lastSignedOff, 1);
            if (from.isAfter(asOf)) continue;
            // a proposal waiting with HR is a person deciding this very thing
            if (requests.pendingIncrementFor(e.getEmployeeId()).isPresent()) continue;
            if (CompensationResolver.currentAnnualCtc(e).signum() <= 0) {
                log.warn("[INTERN] {} has no pay on record; not moved to Full-Time", e.getEmployeeId());
                continue;
            }
            move(e, from);
            moved.add(e.getEmployeeId());
        }
        return moved;
    }

    /** The first pay cycle that begins after {@code lastDay}. */
    static LocalDate firstCycleAfter(LocalDate lastDay) {
        LocalDate containing = PayPeriodCalculator.cycleStartContaining(lastDay.plusDays(1));
        return containing.isAfter(lastDay) ? containing : PayPeriodCalculator.shiftCycle(containing, 1);
    }

    private static boolean awaitingFullTime(Employee e) {
        String designation = e.getDesignation() != null ? e.getDesignation() : e.getRole();
        return EmployeeStatuses.isIntern(e.getEmploymentType(), designation)
                && e.getInternshipEndDate() != null
                && e.getFullTimeDesignation() != null && !e.getFullTimeDesignation().isBlank()
                && e.getFullTimeMonthlyGross() != null && e.getFullTimeMonthlyGross().signum() > 0
                && !Boolean.TRUE.equals(e.getIsDeleted())
                && ("Active".equalsIgnoreCase(e.getStatus()) || "Probation".equalsIgnoreCase(e.getStatus()));
    }

    private void move(Employee e, LocalDate from) {
        String designation = e.getDesignation() != null ? e.getDesignation() : e.getRole();
        String newRole = e.getFullTimeDesignation().trim();
        BigDecimal newGross = e.getFullTimeMonthlyGross();
        Employee fullTime = new Employee();
        fullTime.setEmploymentType("Full-Time");
        fullTime.setDesignation(newRole);

        CompensationRequest r = new CompensationRequest();
        r.setKind(CompensationRequest.Kind.INCREMENT);
        r.setPayType(CompensationStructure.INTERN_CONVERSION);
        r.setEmployeeId(e.getEmployeeId());
        r.setEmployeeName(e.getName());
        r.setDepartment(e.getDepartment());
        r.setOldAnnualCtc(Money.of(CompensationResolver.currentAnnualCtc(e)));
        r.setNewAnnualCtc(Money.of(SalaryStructure.annualCtcFor(fullTime, newGross)));
        r.setOldMonthlyGross(Money.of(CompensationResolver.currentMonthlyGross(e)));
        r.setNewMonthlyGross(Money.of(newGross));
        r.setOldDesignation(designation);
        r.setNewDesignation(newRole);
        r.setOldEmploymentType(e.getEmploymentType());
        r.setProbationMonths(e.getProbationMonths() != null ? e.getProbationMonths() : EmploymentPeriods.DEFAULT_PROBATION_MONTHS);
        r.setEffectiveFrom(from);
        r.setReason("Internship ended on " + e.getInternshipEndDate() + ": the Full-Time role and pay entered for them apply.");
        r.setSource(CompensationRequest.SOURCE_MANAGER);
        r.setStatus(CompensationRequest.Status.APPROVED);
        r.setReviewedBy(ACTOR);
        r.setReviewedAt(LocalDateTime.now());
        r.setReviewNote("Moved automatically at the end of the internship.");
        r.setCreatedBy(ACTOR);
        r.setUpdatedBy(ACTOR);
        r = requests.saveAndFlush(r);
        incrementService.apply(r, ACTOR);
    }
}
