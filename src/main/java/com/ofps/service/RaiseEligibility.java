package com.ofps.service;

import com.ofps.common.EmployeeStatuses;
import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.SalaryRevisionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Who can be proposed for a raise, bonus or allowance, why not, and whose appraisal has fallen due. One rule for the request
 * checks, the manager's screen and the daily alerts.
 *
 * <p>The rules (owner, 2026-12-13): no raise during probation unless the company allows it or HR has made an exception for that
 * person; the same for a performance bonus or performance allowance, and an intern gets none of the three (owner, 2026-12-22);
 * nothing discretionary while serving notice; appraisals wait while someone is on leave. Appraisals fall due on each
 * person's own anniversary (the default, because people are hired all year round) or in one company-wide month.
 */
@Service
public class RaiseEligibility {

    public static final String ANNIVERSARY = "ANNIVERSARY";
    public static final String FIXED_CYCLE = "FIXED_CYCLE";

    /** How recently probation must have ended to read as "probation just ended". */
    private static final int JUST_ENDED_DAYS = 30;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    public record Policy(boolean raiseDuringProbation, String appraisalModel, int appraisalMonth) {
        public static final Policy DEFAULT = new Policy(false, ANNIVERSARY, 4);
    }

    public enum State { ELIGIBLE, DUE, EXCEPTION, PROBATION, INTERN, NOTICE_PERIOD, ON_LEAVE, NOT_EMPLOYED }

    /**
     * @param raise    a raise may be proposed
     * @param extraPay       a bonus that is not for performance (festival, spot, referral, joining) may be proposed (arrears are
     *                       money already owed and are never blocked here)
     * @param performancePay a performance bonus or performance allowance may be proposed
     */
    public record Result(State state, String label, String reason, boolean raise, boolean extraPay, boolean performancePay) {
    }

    @Autowired private CompanySettingsRepository settings;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private SalaryRevisionRepository revisions;
    @Autowired private AuditLogService auditLogService;

    public Policy policy() {
        CompanySettings s = settings == null ? null : settings.findFirstByOrderByIdDesc().orElse(null);
        if (s == null) return Policy.DEFAULT;
        return new Policy(Boolean.TRUE.equals(s.getRaiseDuringProbation()),
                FIXED_CYCLE.equals(s.getAppraisalModel()) ? FIXED_CYCLE : ANNIVERSARY,
                s.getAppraisalMonth() == null ? Policy.DEFAULT.appraisalMonth() : s.getAppraisalMonth());
    }

    @Transactional
    public Policy update(String actor, Boolean raiseDuringProbation, String appraisalModel, Integer appraisalMonth) {
        CompanySettings s = settings.findFirstByOrderByIdDesc().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                "The company settings have not been created yet. Open Settings > General and save the company profile first."));
        if (appraisalModel != null && !ANNIVERSARY.equals(appraisalModel) && !FIXED_CYCLE.equals(appraisalModel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose the appraisal model: ANNIVERSARY or FIXED_CYCLE.");
        }
        if (appraisalMonth != null && (appraisalMonth < 1 || appraisalMonth > 12)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The appraisal month is a number from 1 to 12.");
        }
        Policy before = policy();
        if (raiseDuringProbation != null) s.setRaiseDuringProbation(raiseDuringProbation);
        if (appraisalModel != null) s.setAppraisalModel(appraisalModel);
        if (appraisalMonth != null) s.setAppraisalMonth(appraisalMonth);
        settings.save(s);
        Policy after = policy();
        if (!after.equals(before)) {
            auditLogService.log(actor, "RAISE_POLICY_CHANGED", "PAYROLL", "Raise policy changed from " + describe(before)
                    + " to " + describe(after));
        }
        return after;
    }

    private static String describe(Policy p) {
        return "[raise during probation: " + (p.raiseDuringProbation() ? "yes" : "no") + ", appraisals: "
                + (FIXED_CYCLE.equals(p.appraisalModel()) ? "fixed cycle, month " + p.appraisalMonth() : "individual anniversary") + "]";
    }

    /** This person today, with the date of their last raise looked up. */
    public Result of(Employee e, Policy policy, LocalDate today) {
        return evaluate(e, policy, lastRaise(e.getEmployeeId()), today);
    }

    /** The first pay month day of the latest raise on record (an approved request, or a CTC increase saved on the profile). */
    public LocalDate lastRaise(String employeeId) {
        LocalDate approved = requests.latestApprovedIncrementFor(employeeId)
                .map(r -> r.getEffectiveFrom()).orElse(null);
        LocalDate saved = revisions.findByEmployeeIdOrderByChangedAtDesc(employeeId).stream()
                .filter(RaiseEligibility::isIncrease)
                .map(r -> r.getEffectiveFrom() != null ? r.getEffectiveFrom()
                        : r.getChangedAt() == null ? null : r.getChangedAt().toLocalDate())
                .filter(java.util.Objects::nonNull)
                .max(LocalDate::compareTo).orElse(null);
        if (approved == null) return saved;
        return saved == null || approved.isAfter(saved) ? approved : saved;
    }

    private static boolean isIncrease(SalaryRevision r) {
        return r.shownToEmployee() && r.getOldAnnualCtc() != null && r.getNewAnnualCtc() != null
                && r.getOldAnnualCtc().signum() > 0 && r.getNewAnnualCtc().compareTo(r.getOldAnnualCtc()) > 0;
    }

    public static boolean onProbation(Employee e) {
        return e != null && "Probation".equalsIgnoreCase(status(e));
    }

    /** Whether the company, or HR for this one person, lets someone on probation be given a raise. */
    public static boolean probationWaived(Employee e, Policy policy) {
        return policy.raiseDuringProbation() || (e.getRaiseExceptionReason() != null && !e.getRaiseExceptionReason().isBlank());
    }

    private static String status(Employee e) {
        return e.getStatus() == null ? "" : e.getStatus().trim();
    }

    public static Result evaluate(Employee e, Policy policy, LocalDate lastRaise, LocalDate today) {
        String name = e.getName();
        String status = status(e);
        if (EmployeeStatuses.CURRENTLY_EMPLOYED.stream().noneMatch(s -> s.equalsIgnoreCase(status))) {
            return new Result(State.NOT_EMPLOYED, "Ineligible: " + status,
                    name + " is " + status + ", so nothing can be proposed for them.", false, false, false);
        }
        if ("Notice Period".equalsIgnoreCase(status)) {
            return new Result(State.NOTICE_PERIOD, "Ineligible: notice period",
                    name + " is serving notice, so no raise, bonus or performance allowance can be proposed.", false, false, false);
        }
        if (EmployeeStatuses.isIntern(e.getEmploymentType(), e.getDesignation() != null ? e.getDesignation() : e.getRole())) {
            return new Result(State.INTERN, "Ineligible: intern",
                    name + " is an intern, so no raise, performance bonus or performance allowance can be proposed.",
                    false, true, false);
        }
        if ("On Leave".equalsIgnoreCase(status)) {
            return new Result(State.ON_LEAVE, "Ineligible: on leave",
                    name + " is on leave, so their appraisal is deferred until they are back.", false, true, true);
        }
        if (onProbation(e)) {
            LocalDate end = e.getProbationEndDate();
            if (!probationWaived(e, policy)) {
                return new Result(State.PROBATION, "Ineligible: on probation",
                        name + " is currently on probation" + (end == null ? "" : " (until " + end.format(DAY) + ")")
                                + " and is not eligible for an increment, performance bonus or performance allowance until confirmed.",
                        false, true, false);
            }
            return new Result(State.EXCEPTION, "Eligible: probation waived", policy.raiseDuringProbation()
                    ? "The company allows a raise during probation."
                    : "HR allowed a raise during probation: " + e.getRaiseExceptionReason(), true, true, true);
        }
        String due = dueReason(e, policy, lastRaise, today);
        if (due != null) return new Result(State.DUE, "Due for appraisal", due, true, true, true);
        return new Result(State.ELIGIBLE, "Eligible", null, true, true, true);
    }

    /** Why a confirmed person's appraisal is due today, or null when it is not. */
    private static String dueReason(Employee e, Policy policy, LocalDate lastRaise, LocalDate today) {
        LocalDate probationEnd = e.getProbationEndDate();
        if (lastRaise == null && probationEnd != null && !probationEnd.isAfter(today)
                && probationEnd.isAfter(today.minusDays(JUST_ENDED_DAYS))) {
            return "Probation ended on " + probationEnd.format(DAY) + ".";
        }
        LocalDate anchor = lastRaise != null ? lastRaise : probationEnd != null ? probationEnd : e.getJoinDate();
        if (anchor == null) return null;
        if (FIXED_CYCLE.equals(policy.appraisalModel())) {
            return today.getMonthValue() == policy.appraisalMonth() && !anchor.plusMonths(6).isAfter(today)
                    ? "This is the company's appraisal month." : null;
        }
        return anchor.plusMonths(12).isAfter(today) ? null
                : (lastRaise != null ? "The last raise was from " : "No raise since ") + anchor.format(DAY) + ".";
    }
}
