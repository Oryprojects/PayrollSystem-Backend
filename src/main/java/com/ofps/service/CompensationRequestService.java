package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.common.NoteText;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.Employee;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * The life of a compensation request: proposed by a manager or the Admin (AuthorizationService.canProposePayFor), decided by HR alone.
 *
 * <p>Two kinds of request. A raise: PENDING -> APPROVED (applied in the same transaction by {@link SalaryIncrementService}) or
 * REJECTED or CANCELLED. A one-off payment (bonus, performance allowance, arrears): PENDING -> APPROVED by HR, then it waits in
 * {@link CompensationQueue} for its pay month's run. <b>Every request waits for HR, whatever its size</b>: nothing is approved
 * by a limit, because HR records and answers for everything that is paid. What a request may be is set by the pay structure
 * ({@link CompensationStructure}): each request names a pay type, its amount must be inside that type's range and it counts toward
 * that type's limit of times a year. Who may ask for what is the controller's job ({@code AuthorizationService.canAdjustPayOf}); the
 * rules of the request itself live here so they hold whoever calls: the number must be plausible, the pay month a sensible one, and
 * the person who made a request never decides it.
 */
@Service
public class CompensationRequestService {

    /** How far back from the current pay cycle an increment may start (the difference is paid as arrears). */
    public static final int MAX_MONTHS_BACK = 12;
    /** How far ahead of the current pay cycle an increment may start. */
    public static final int MAX_MONTHS_AHEAD = 6;

    /** What counts towards a yearly limit when a request is made: it is spoken for, whether HR has decided it yet or not. */
    public static final List<Status> HELD_STATUSES = List.of(Status.PENDING, Status.APPROVED, Status.APPLIED);
    /** What counts when HR decides: only what is already in. A request that is still waiting is the one being decided. */
    private static final List<Status> DECIDED_IN_STATUSES = List.of(Status.APPROVED, Status.APPLIED);

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private PayPeriodCalculator payPeriodCalculator;
    @Autowired private PayableCycles payableCycles;
    @Autowired private SalaryIncrementService incrementService;
    @Autowired private ApprovalHistoryService approvalHistory;
    @Autowired private AuditLogService auditLogService;
    @Autowired private PayrollComputationService computation;
    /** The company's pay structure: what each kind of raise and payment may be and how often (see {@link CompensationStructure}). */
    @Autowired private CompensationStructure structure;
    /** What a person's CTC was in a given pay month, for a skipped month's salary. */
    @Autowired private CompensationResolver resolver;
    /** Whether OFPS holds a payroll record for a person in a month: a skipped month is one it does not. */
    @Autowired private IncrementArrearsService arrearsService;
    @Autowired private RaiseEligibility eligibility;
    @Autowired(required = false) private ApplicationEventPublisher events;
    /**
     * Used only to read a request's state again once its row is locked ({@link #getForUpdate}). Null in a unit test, where the
     * repository hands back a fresh object anyway.
     */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /** The pay type a request is for, as the structure has it now (an old row without one gets its kind's type). */
    public CompensationStructure.PayType payTypeOf(CompensationRequest r) {
        return structure.get(CompensationStructure.codeOf(r));
    }

    // ── The financial year ────────────────────────────────────────────────────

    /** "2026-27" for the financial year (April to March) the pay month of the cycle opening on {@code cycleStart} falls in. */
    public static String financialYearOf(LocalDate cycleStart) {
        return TaxRegimeService.financialYearOf(PayPeriodCalculator.payMonthOfCycleStart(cycleStart).atDay(1));
    }

    /** The year the financial year of that cycle's pay month starts in (2026 for 2026-27). */
    private static int financialYearStart(LocalDate cycleStart) {
        java.time.YearMonth pm = PayPeriodCalculator.payMonthOfCycleStart(cycleStart);
        return pm.getMonthValue() >= 4 ? pm.getYear() : pm.getYear() - 1;
    }

    /** What one person has of one pay type in the financial year of {@code cycleStart}, in the given statuses, oldest first. */
    private List<CompensationRequest> inFinancialYear(String employeeId, String payType, LocalDate cycleStart, List<Status> statuses) {
        int start = financialYearStart(cycleStart);
        return requests.findInWindowByPayType(employeeId, payType, statuses, payPeriodCalculator.getPayPeriodStart(4, start),
                payPeriodCalculator.getPayPeriodStart(4, start + 1));
    }

    /**
     * Where a request that is waiting would stand in its year if HR approved it now: the ones of its pay type already approved or
     * paid, and itself. This is the count {@link #approve} checks, so HR's card says "2nd of 2" exactly when approving would be
     * allowed. Two that wait together are each the first, because only one of them can be decided first.
     */
    public int positionIfApproved(CompensationRequest r) {
        return (int) inFinancialYear(r.getEmployeeId(), CompensationStructure.codeOf(r), r.getEffectiveFrom(), DECIDED_IN_STATUSES).stream()
                .filter(other -> !java.util.Objects.equals(other.getId(), r.getId())).count() + 1;
    }

    /**
     * Refuses a request that would be more than its pay type allows in one financial year.
     *
     * @param deciding true when HR is deciding a request that is already waiting: it is not counted against itself, and only what
     *                 is already approved or paid counts
     * @throws ResponseStatusException 409 naming what the person already has and when the next one can start
     */
    private void requireWithinYearlyLimit(CompensationStructure.PayType type, String employeeName, String employeeId, LocalDate cycleStart,
                                          Long selfId, boolean deciding, LocalDate today) {
        if (!type.limited()) return;
        List<CompensationRequest> have = inFinancialYear(employeeId, type.code(), cycleStart, deciding ? DECIDED_IN_STATUSES : HELD_STATUSES)
                .stream().filter(r -> selfId == null || !selfId.equals(r.getId())).toList();
        if (have.size() < type.maxPerYear()) return;

        String fy = financialYearOf(cycleStart);
        String what = type.label().toLowerCase();
        String list = have.stream().map(r -> describeHeld(r, today)).collect(java.util.stream.Collectors.joining("; "));
        String next = PayPeriodCalculator.payMonthLabel(payPeriodCalculator.getPayPeriodStart(4, financialYearStart(cycleStart) + 1));
        String message = deciding
                ? "Approving this would make " + employeeName + "'s " + ordinal(have.size() + 1) + " " + what + " in " + fy
                        + ", and the pay structure allows " + type.maxPerYear() + " a year. Already in: " + list
                        + ". Reject it, or ask for one from " + next + " pay."
                : employeeName + " already has " + have.size() + " of the " + type.maxPerYear() + " " + what + " the pay structure allows in "
                        + fy + " (" + list + "), so the next can be for " + next + " pay or later.";
        throw new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    /** One held request in a sentence: "OCT 2026 pay, ₹10,000, in the run". */
    private String describeHeld(CompensationRequest r, LocalDate today) {
        String state;
        if (r.getStatus() == Status.PENDING) {
            // a waiting payment whose month closed can never be approved (approve() refuses it): it only holds the place until it is
            // cancelled or rejected. A raise is different: HR can still approve one back-dated into a closed month.
            state = r.getKind() != Kind.INCREMENT && !payableCycles.canTakePayment(r.getEffectiveFrom(), today)
                    ? "waiting for HR, but that month is closed so HR can no longer approve it: cancel it to free the place"
                    : "waiting for HR";
        } else if (r.getKind() == Kind.INCREMENT) {
            state = "approved";
        } else if (r.getStatus() == Status.APPLIED) {
            state = "in the run";
        } else {
            state = payableCycles.canTakePayment(r.getEffectiveFrom(), today)
                    ? "approved, queued" : "approved but missed, so it still counts: cancel it to free the place";
        }
        String amount = r.getKind() == Kind.INCREMENT ? "" : ", ₹" + Money.inr(r.getAmount());
        return PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom()) + " pay" + amount + ", " + state;
    }

    private static String ordinal(int n) {
        return switch (n) {
            case 1 -> "first";
            case 2 -> "second";
            case 3 -> "third";
            default -> n + "th";
        };
    }

    // ── Proposing ─────────────────────────────────────────────────────────────

    public CompensationRequest proposeIncrement(String proposer, String employeeId, int payMonth, int payYear,
                                                BigDecimal newAnnualCtc, String reason) {
        return proposeIncrement(proposer, employeeId, payMonth, payYear, newAnnualCtc, reason, LocalDate.now());
    }

    /** A raise of the default type (the annual increment): for callers that do not name one. */
    public CompensationRequest proposeIncrement(String proposer, String employeeId, int payMonth, int payYear,
                                                BigDecimal newAnnualCtc, String reason, LocalDate today) {
        return proposeIncrement(proposer, employeeId, null, payMonth, payYear, newAnnualCtc, reason, today);
    }

    /**
     * A manager asks for a raise. It always waits for HR. Its percentage must be inside the range of its pay type (an annual
     * increment, a promotion increment), and the person can have only so many of that type in a financial year.
     *
     * @param payTypeCode the pay type; null means the annual increment
     * @param today       injected so the pay-month window is testable without freezing the clock
     */
    @Transactional
    public CompensationRequest proposeIncrement(String proposer, String employeeId, String payTypeCode, int payMonth, int payYear,
                                                BigDecimal newAnnualCtc, String reason, LocalDate today) {
        Employee emp = proposableEmployee(employeeId, "a raise");
        CompensationStructure.PayType type = structure.forRequest(Kind.INCREMENT, payTypeCode);

        String why = NoteText.limit(reason, "The reason");
        if (why == null || why.isEmpty()) {
            throw bad("A reason is required: say why this raise is being made.");
        }

        BigDecimal current = CompensationResolver.currentAnnualCtc(emp);
        if (current.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    emp.getName() + " has no CTC on record, so there is nothing to raise. Ask HR to set it first.");
        }
        validateNewCtc(current, newAnnualCtc);
        String outsideRange = CompensationStructure.percentProblem(type, current, newAnnualCtc);
        if (outsideRange != null) throw bad(outsideRange);

        LocalDate effectiveFrom = validateEffectiveMonth(emp, payMonth, payYear, today);
        requireNotServingNotice(emp, "");
        requireNotOnLeave(emp, "");
        requireNotIntern(emp, "");
        requireOutOfProbation(emp, effectiveFrom, "", today);

        requests.pendingIncrementFor(emp.getEmployeeId()).ifPresent(open -> {
            throw openProposalExists(emp);
        });
        requireWithinYearlyLimit(type, emp.getName(), emp.getEmployeeId(), effectiveFrom, null, false, today);
        requests.latestApprovedIncrementFor(emp.getEmployeeId()).ifPresent(last -> {
            if (!effectiveFrom.isAfter(last.getEffectiveFrom())) {
                throw laterThanApproved(emp, last);
            }
        });

        CompensationRequest r = new CompensationRequest();
        r.setKind(Kind.INCREMENT);
        r.setPayType(type.code());
        r.setEmployeeId(emp.getEmployeeId());
        r.setEmployeeName(emp.getName());
        r.setDepartment(emp.getDepartment());
        r.setOldAnnualCtc(Money.of(current));
        r.setNewAnnualCtc(Money.of(newAnnualCtc));
        r.setEffectiveFrom(effectiveFrom);
        r.setReason(why);
        r.setSource(CompensationRequest.SOURCE_MANAGER);
        r.setStatus(Status.PENDING);
        r.setCreatedBy(proposer);
        r.setUpdatedBy(proposer);
        try {
            r = requests.saveAndFlush(r);
        } catch (DataIntegrityViolationException e) {
            // two proposals for the same employee at the same moment: the partial unique index let only one through
            throw openProposalExists(emp);
        }

        auditLogService.log(proposer, "SALARY_INCREMENT_PROPOSED", "PAYROLL",
                type.label() + " proposed for " + emp.getEmployeeId() + " (" + emp.getName() + "): ₹" + Money.inr(current) + " -> ₹"
                        + Money.inr(newAnnualCtc) + " a year from " + PayPeriodCalculator.payMonthLabel(effectiveFrom)
                        + " pay (request #" + r.getId() + ")");
        publishNotice(CompensationNotice.Type.NEEDS_DECISION, r);
        return r;
    }

    // ── Moving an intern to Full-Time ─────────────────────────────────────────

    /** A CTC above this is far more likely a typing mistake than an offer. */
    private static final BigDecimal MAX_ANNUAL_CTC = new BigDecimal("100000000");

    /**
     * A manager asks to move an intern to Full-Time on performance, with the new role and pay. It waits for HR, and the employee
     * record changes only when HR approves ({@link SalaryIncrementService#apply}). It starts in a pay month that is still open:
     * a month already signed off stays on the intern's pay, so there are never arrears. There is no percentage range, as an
     * intern's pay is not a base a Full-Time offer is measured against; HR judges the figure.
     */
    @Transactional
    public CompensationRequest proposeInternConversion(String proposer, String employeeId, String newDesignation,
                                                       BigDecimal newMonthlyGross, BigDecimal newAnnualCtc, int payMonth,
                                                       int payYear, String reason, LocalDate today) {
        return proposeInternConversion(proposer, employeeId, newDesignation, newMonthlyGross, newAnnualCtc, payMonth, payYear,
                reason, null, today);
    }

    /**
     * @param probationMonths the probation that starts when the intern is made Full-Time: 0 (not applicable), 1, 2, 3, 6, 9 or 12;
     *                        6 when none is given ({@link com.ofps.common.EmploymentPeriods})
     */
    public CompensationRequest proposeInternConversion(String proposer, String employeeId, String newDesignation,
                                                       BigDecimal newMonthlyGross, BigDecimal newAnnualCtc, int payMonth,
                                                       int payYear, String reason, Integer probationMonths, LocalDate today) {
        Integer probation = com.ofps.common.EmploymentPeriods.checkProbation(probationMonths);
        if (probation == null) probation = com.ofps.common.EmploymentPeriods.DEFAULT_PROBATION_MONTHS;
        Employee emp = proposableEmployee(employeeId, "a move to Full-Time");
        String designation = emp.getDesignation() != null ? emp.getDesignation() : emp.getRole();
        if (!com.ofps.common.EmployeeStatuses.isIntern(emp.getEmploymentType(), designation)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    emp.getName() + " is not an intern, so there is nothing to move to Full-Time. Use a raise instead.");
        }
        String why = NoteText.limit(reason, "The reason");
        if (why == null || why.isEmpty()) {
            throw bad("A reason is required: say what the intern did to earn the move.");
        }
        String role = newDesignation == null ? "" : newDesignation.trim();
        if (role.isEmpty()) throw bad("Enter the new role.");
        if (role.length() > 150) throw bad("The new role is too long: 150 characters at most.");
        if (com.ofps.common.EmployeeStatuses.isIntern(null, role)) {
            throw bad("\"" + role + "\" is still an intern title. Enter the Full-Time role.");
        }

        BigDecimal currentCtc = CompensationResolver.currentAnnualCtc(emp);
        BigDecimal currentGross = CompensationResolver.currentMonthlyGross(emp);
        if (currentCtc.signum() <= 0 || currentGross.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    emp.getName() + " has no pay on record. Ask the Admin to set it on their profile first.");
        }
        if (newMonthlyGross == null || newMonthlyGross.signum() <= 0) throw bad("Enter the new Monthly Gross.");
        if (newMonthlyGross.stripTrailingZeros().scale() > 0) throw bad("Monthly Gross must be a whole-rupee amount (no paise).");
        if (newMonthlyGross.compareTo(currentGross) < 0) {
            throw bad("The new Monthly Gross (₹" + Money.inr(newMonthlyGross) + ") is lower than the current ₹" + Money.inr(currentGross)
                    + ". A pay cut cannot be recorded here.");
        }
        if (newAnnualCtc == null || newAnnualCtc.signum() <= 0) throw bad("Enter the new annual CTC.");
        if (newAnnualCtc.stripTrailingZeros().scale() > 0) throw bad("Annual CTC must be a whole-rupee amount (no paise).");
        // Full-Time from that month, so PF applies: the two figures must go together under the company's CTC rule
        Employee fullTime = new Employee();
        fullTime.setEmploymentType("Full-Time");
        fullTime.setDesignation(newDesignation);
        if (!com.ofps.common.SalaryStructure.agrees(fullTime, newMonthlyGross, newAnnualCtc)) {
            throw bad(com.ofps.common.SalaryStructure.disagreement(fullTime, newMonthlyGross, newAnnualCtc));
        }
        if (newAnnualCtc.compareTo(MAX_ANNUAL_CTC) > 0) throw bad("That annual CTC looks like a typing mistake.");

        LocalDate effectiveFrom = validateEffectiveMonth(emp, payMonth, payYear, today);
        if (!payableCycles.canTakePayment(effectiveFrom, today)) {
            throw bad(PayPeriodCalculator.payMonthLabel(effectiveFrom) + " pay is already closed. Choose a month that is still open.");
        }
        requireNoSignedOffMonthFrom(effectiveFrom);
        requests.pendingIncrementFor(emp.getEmployeeId()).ifPresent(open -> {
            throw openProposalExists(emp);
        });
        requests.latestApprovedIncrementFor(emp.getEmployeeId()).ifPresent(last -> {
            if (!effectiveFrom.isAfter(last.getEffectiveFrom())) {
                throw laterThanApproved(emp, last);
            }
        });

        CompensationRequest r = new CompensationRequest();
        r.setKind(Kind.INCREMENT);
        r.setPayType(CompensationStructure.INTERN_CONVERSION);
        r.setEmployeeId(emp.getEmployeeId());
        r.setEmployeeName(emp.getName());
        r.setDepartment(emp.getDepartment());
        r.setOldAnnualCtc(Money.of(currentCtc));
        r.setNewAnnualCtc(Money.of(newAnnualCtc));
        r.setOldMonthlyGross(Money.of(currentGross));
        r.setNewMonthlyGross(Money.of(newMonthlyGross));
        r.setOldDesignation(designation);
        r.setNewDesignation(role);
        r.setOldEmploymentType(emp.getEmploymentType());
        // probation already running since they joined is not restarted, so there is no length to choose or to show
        r.setProbationMonths(emp.getProbationEndDate() != null || Integer.valueOf(0).equals(emp.getProbationMonths())
                ? null : probation);
        r.setEffectiveFrom(effectiveFrom);
        r.setReason(why);
        r.setSource(CompensationRequest.SOURCE_MANAGER);
        r.setStatus(Status.PENDING);
        r.setCreatedBy(proposer);
        r.setUpdatedBy(proposer);
        try {
            r = requests.saveAndFlush(r);
        } catch (DataIntegrityViolationException e) {
            throw openProposalExists(emp);
        }

        auditLogService.log(proposer, "INTERN_CONVERSION_PROPOSED", "PAYROLL",
                "Move to Full-Time proposed for " + emp.getEmployeeId() + " (" + emp.getName() + "): " + conversionText(r)
                        + " (request #" + r.getId() + ")");
        publishNotice(CompensationNotice.Type.NEEDS_DECISION, r);
        return r;
    }

    /**
     * A move to Full-Time must start before any month is signed off on the intern's pay, so no signed-off month falls on or after
     * its first month: runs normally go in order, but a month can be open while a later one is already signed off.
     */
    private void requireNoSignedOffMonthFrom(LocalDate effectiveFrom) {
        payableCycles.runsByCycleStart().values().stream()
                .filter(run -> PayableCycles.isSignedOff(run) && !run.getCycleStart().isBefore(effectiveFrom))
                .map(com.ofps.model.PayrollRun::getCycleStart)
                .min(java.util.Comparator.naturalOrder())
                .ifPresent(closed -> {
                    throw bad(PayPeriodCalculator.payMonthLabel(closed) + " pay is already signed off on the intern's pay, so the move "
                            + "cannot start before it. Choose a month after it.");
                });
    }

    /** "Intern -> Software Engineer, ₹15,000 -> ₹40,000 a month from SEP 2026 pay". */
    private static String conversionText(CompensationRequest r) {
        return r.getOldDesignation() + " -> " + r.getNewDesignation() + ", ₹" + Money.inr(r.getOldMonthlyGross()) + " -> ₹"
                + Money.inr(r.getNewMonthlyGross()) + " a month from " + PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom()) + " pay";
    }

    private void validateNewCtc(BigDecimal current, BigDecimal proposed) {
        if (proposed == null || proposed.signum() <= 0) {
            throw bad("Enter the new annual CTC.");
        }
        if (proposed.stripTrailingZeros().scale() > 0) {
            throw bad("Annual CTC must be a whole-rupee amount (no paise).");
        }
        if (proposed.compareTo(current) <= 0) {
            throw bad("The new CTC (₹" + Money.inr(proposed) + ") must be higher than the current ₹" + Money.inr(current)
                    + ". A pay cut cannot be recorded here.");
        }
        if (proposed.compareTo(MAX_ANNUAL_CTC) > 0) {
            throw bad("That annual CTC looks like a typing mistake.");
        }
    }

    /** The cycle start for the chosen pay month, if it is a sensible first month for a raise. */
    private LocalDate validateEffectiveMonth(Employee emp, int payMonth, int payYear, LocalDate today) {
        LocalDate effectiveFrom = cycleStartOf(payMonth, payYear);
        LocalDate thisCycle = payPeriodCalculator.getPayPeriodStartContaining(today);
        if (effectiveFrom.isBefore(PayPeriodCalculator.shiftCycle(thisCycle, -MAX_MONTHS_BACK))
                || effectiveFrom.isAfter(PayPeriodCalculator.shiftCycle(thisCycle, MAX_MONTHS_AHEAD))) {
            throw bad("The first pay month can be at most " + MAX_MONTHS_BACK + " months back and " + MAX_MONTHS_AHEAD
                    + " months ahead of the current one.");
        }
        requireNotBeforeJoining(emp, effectiveFrom, "a raise cannot start before the pay month");
        return effectiveFrom;
    }

    private LocalDate cycleStartOf(int payMonth, int payYear) {
        if (payMonth < 1 || payMonth > 12 || payYear < 2000 || payYear > 2100) {
            throw bad("Choose a valid pay month.");
        }
        return payPeriodCalculator.getPayPeriodStart(payMonth, payYear);
    }

    private void requireNotBeforeJoining(Employee emp, LocalDate effectiveFrom, String cannot) {
        if (emp.getJoinDate() == null) return;
        LocalDate joinCycle = payPeriodCalculator.getPayPeriodStartContaining(emp.getJoinDate());
        if (effectiveFrom.isBefore(joinCycle)) {
            throw bad(emp.getName() + " joined on " + emp.getJoinDate() + ", so " + cannot + " "
                    + PayPeriodCalculator.payMonthLabel(joinCycle) + ".");
        }
    }

    private RaiseEligibility.Policy policy() {
        return eligibility == null ? RaiseEligibility.Policy.DEFAULT : eligibility.policy();
    }

    /**
     * No raise during probation (owner's rules, 2026-12-10 and 2026-12-13): nothing can be proposed until the person is
     * confirmed, and a raise proposed after that cannot reach back into the probation. A performance bonus or performance
     * allowance follows the same rule (owner, 2026-12-22). The company can switch this off, and HR
     * can make an exception for one person. "On probation" is the status HR keeps: someone HR has confirmed early (Active, end
     * date still ahead) can be given a raise. Other bonuses (festival, spot, referral, joining) and arrears are not affected,
     * and nor is an intern's move to Full-Time, which is where a probation starts.
     *
     * @param then appended to the refusal on HR's approve, where the next step differs
     */
    private void requireOutOfProbation(Employee emp, LocalDate effectiveFrom, String then, LocalDate today) {
        requireOutOfProbation(emp, effectiveFrom, then, today, true);
    }

    /** @param raise whether a raise is being checked (otherwise performance pay), for the wording */
    private void requireOutOfProbation(Employee emp, LocalDate effectiveFrom, String then, LocalDate today, boolean raise) {
        if (emp == null || RaiseEligibility.probationWaived(emp, policy())) return;
        LocalDate end = emp.getProbationEndDate();
        String until = end == null ? "" : " (until "
                + end.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH)) + ")";
        if (RaiseEligibility.onProbation(emp)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, emp.getName() + " is currently on probation" + until
                    + " and is not eligible for " + (raise ? "an increment" : "a performance bonus or allowance")
                    + " until confirmed." + then);
        }
        // confirmed since: a back-dated raise still must not pay the new rate for days of the probation
        if (end == null || end.isAfter(today) || effectiveFrom == null || effectiveFrom.isAfter(end)) return;
        throw new ResponseStatusException(HttpStatus.CONFLICT, emp.getName() + " was on probation" + until
                + (raise ? ", and a raise cannot start during probation. The earliest pay month it can start in is "
                        : ", and no performance bonus or allowance is paid for probation. The earliest pay month for it is ")
                + PayPeriodCalculator.payMonthLabel(firstCycleAfter(end)) + "." + then);
    }

    /** An intern gets no raise (they move to Full-Time instead) and no performance pay. */
    private void requireNotIntern(Employee emp, String then) {
        if (emp == null || !com.ofps.common.EmployeeStatuses.isIntern(emp.getEmploymentType(),
                emp.getDesignation() != null ? emp.getDesignation() : emp.getRole())) return;
        throw new ResponseStatusException(HttpStatus.CONFLICT, emp.getName()
                + " is an intern, so no raise, performance bonus or performance allowance can be given." + then);
    }

    /** A performance bonus or performance allowance: not for interns, and not for probation. Other bonuses are not performance pay. */
    private void requireEligibleForPerformancePay(CompensationStructure.PayType type, Employee emp, LocalDate effectiveFrom,
                                                  String then, LocalDate today) {
        if (type == null || (type.kind() != Kind.PERFORMANCE_ALLOWANCE
                && !CompensationStructure.PERFORMANCE_BONUS.equals(type.code()))) return;
        requireNotIntern(emp, then);
        requireOutOfProbation(emp, effectiveFrom, then, today, false);
    }

    /** Someone serving notice gets no raise and nothing discretionary. Arrears are money already owed, so they are still paid. */
    private void requireNotServingNotice(Employee emp, String then) {
        if (emp == null || !"Notice Period".equalsIgnoreCase(emp.getStatus() == null ? null : emp.getStatus().trim())) return;
        throw new ResponseStatusException(HttpStatus.CONFLICT, emp.getName()
                + " is serving notice, so no raise, bonus or performance allowance can be proposed." + then);
    }

    /** An appraisal waits while someone is on leave. */
    private void requireNotOnLeave(Employee emp, String then) {
        if (emp == null || !"On Leave".equalsIgnoreCase(emp.getStatus() == null ? null : emp.getStatus().trim())) return;
        throw new ResponseStatusException(HttpStatus.CONFLICT, emp.getName()
                + " is on leave, so their appraisal is deferred until they are back." + then);
    }

    private LocalDate firstCycleAfter(LocalDate day) {
        LocalDate cycle = payPeriodCalculator.getPayPeriodStartContaining(day);
        while (!cycle.isAfter(day)) cycle = PayPeriodCalculator.shiftCycle(cycle, 1);
        return cycle;
    }

    /**
     * The first pay month (its cycle start) a raise or performance pay may fall in, when probation still holds it back: the first
     * whose whole cycle is after the probation. That is so for someone on probation with an end date, and for someone confirmed
     * since whose probation ran into the current cycle. Null when probation holds nothing back.
     */
    public LocalDate earliestRaiseCycle(Employee emp) {
        return earliestRaiseCycle(emp, LocalDate.now());
    }

    LocalDate earliestRaiseCycle(Employee emp, LocalDate today) {
        if (emp == null || emp.getProbationEndDate() == null || RaiseEligibility.probationWaived(emp, policy())) return null;
        LocalDate end = emp.getProbationEndDate();
        if (!RaiseEligibility.onProbation(emp)
                && (end.isAfter(today) || end.isBefore(payPeriodCalculator.getPayPeriodStartContaining(today)))) return null;
        return firstCycleAfter(end);
    }

    /** The employee a request is about: they must exist and still be on the payroll. {@code what}: "a raise", "a payment". */
    private Employee proposableEmployee(String employeeId, String what) {
        Employee emp = employeeRepository.findByEmployeeId(employeeId == null ? "" : employeeId.trim())
                .filter(e -> !Boolean.TRUE.equals(e.getIsDeleted()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found."));
        if (!com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED.contains(emp.getStatus())) {
            throw bad(emp.getName() + " is " + emp.getStatus() + ", so " + what + " cannot be proposed.");
        }
        return emp;
    }

    // ── Proposing a one-off payment ───────────────────────────────────────────

    public CompensationRequest proposeAdjustment(String proposer, String employeeId, Kind kind, int payMonth, int payYear,
                                                 BigDecimal amount, String reason) {
        return proposeAdjustment(proposer, employeeId, kind, payMonth, payYear, amount, reason, LocalDate.now());
    }

    /** A payment of the default pay type of its kind: for callers that name only the kind. */
    public CompensationRequest proposeAdjustment(String proposer, String employeeId, Kind kind, int payMonth, int payYear,
                                                 BigDecimal amount, String reason, LocalDate today) {
        if (kind == null || !kind.isAdjustment()) {
            throw bad("Choose what to pay: a bonus, a performance allowance or arrears.");
        }
        return proposeAdjustment(proposer, employeeId, CompensationStructure.DEFAULT_TYPE.get(kind), payMonth, payYear, amount, reason,
                null, null, today);
    }

    /**
     * A manager asks for a bonus, performance allowance or arrears payment in one pay month. It always waits for HR/Admin, whatever
     * its size.
     *
     * <p>It names a pay type from the structure. The amount must be inside that type's range (in rupees, as a share of the person's
     * CTC, or as months of their pay), and the person can have only so many of that type in a financial year. For the salary of a
     * skipped month the manager also says which month: one that has passed and that OFPS holds no payroll for.
     *
     * @param relatesMonth the skipped month, for {@code ARREARS_SKIPPED_SALARY} only
     * @param today        injected so the pay-month rules are testable without freezing the clock
     */
    @Transactional
    public CompensationRequest proposeAdjustment(String proposer, String employeeId, String payTypeCode, int payMonth, int payYear,
                                                 BigDecimal amount, String reason, Integer relatesMonth, Integer relatesYear, LocalDate today) {
        CompensationStructure.PayType type = structure.forAdjustment(payTypeCode);
        Kind kind = type.kind();
        Employee emp = proposableEmployee(employeeId, "a payment");
        if (kind != Kind.ARREARS) requireNotServingNotice(emp, "");

        String why = NoteText.limit(reason, "The reason");
        if (why == null || why.isEmpty()) {
            throw bad("A reason is required: say why this is being paid.");
        }
        BigDecimal pay = validateAmount(emp, amount);

        LocalDate relates = null;
        if (CompensationStructure.ARREARS_SKIPPED_SALARY.equals(type.code())) {
            relates = validateSkippedMonth(emp, relatesMonth, relatesYear, today);   // a skipped month is owed at what the pay was THEN
        }
        String outsideRange = CompensationStructure.amountProblem(type, pay, resolver.rangeBase(type, emp, relates), emp.getName());
        if (outsideRange != null) throw bad(outsideRange);

        LocalDate effectiveFrom = validateAdjustmentMonth(emp, payMonth, payYear, today);
        requireEligibleForPerformancePay(type, emp, effectiveFrom, "", today);
        requireWithinYearlyLimit(type, emp.getName(), emp.getEmployeeId(), effectiveFrom, null, false, today);

        final LocalDate skippedCycle = relates;
        requests.committedAdjustmentsFor(emp.getEmployeeId(), effectiveFrom).stream()
                .filter(c -> type.code().equals(CompensationStructure.codeOf(c)) && c.getAmount().compareTo(pay) == 0
                        && why.equalsIgnoreCase(c.getReason()))
                .findFirst().ifPresent(same -> {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "This looks like a duplicate of request #" + same.getId()
                            + " (same " + type.label().toLowerCase() + ", amount, month and reason). If it really is a second payment, "
                            + "change the reason to say how.");
                });
        if (skippedCycle != null) {
            requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(List.of(emp.getEmployeeId())).stream()
                    .filter(c -> CompensationStructure.ARREARS_SKIPPED_SALARY.equals(CompensationStructure.codeOf(c))
                            && skippedCycle.equals(c.getRelatesTo()) && HELD_STATUSES.contains(c.getStatus()))
                    .findFirst().ifPresent(held -> {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "There is already a request (#" + held.getId()
                                + ") for the salary of " + PayPeriodCalculator.payMonthLabel(skippedCycle) + " that was skipped. "
                                + "Wait for HR to decide it, or cancel it first.");
                    });
        }

        CompensationRequest r = new CompensationRequest();
        r.setKind(kind);
        r.setPayType(type.code());
        r.setEmployeeId(emp.getEmployeeId());
        r.setEmployeeName(emp.getName());
        r.setDepartment(emp.getDepartment());
        r.setAmount(pay);
        r.setEffectiveFrom(effectiveFrom);
        r.setRelatesFrom(relates);
        r.setRelatesTo(relates);
        r.setReason(why);
        r.setSource(CompensationRequest.SOURCE_MANAGER);
        r.setCreatedBy(proposer);
        r.setUpdatedBy(proposer);
        r.setStatus(Status.PENDING);
        r = requests.saveAndFlush(r);

        auditLogService.log(proposer, "COMPENSATION_ADJUSTMENT_PROPOSED", "PAYROLL",
                type.label() + " of ₹" + Money.inr(pay) + " proposed for " + emp.getEmployeeId() + " (" + emp.getName() + ") in "
                        + PayPeriodCalculator.payMonthLabel(effectiveFrom) + " pay (request #" + r.getId() + ")"
                        + (relates == null ? "" : ", for the skipped salary of " + PayPeriodCalculator.payMonthLabel(relates))
                        + ", sent to HR for approval.");
        publishNotice(CompensationNotice.Type.NEEDS_DECISION, r);
        return r;
    }

    /** One past month a skipped salary can be asked for: its pay at the time, what the structure allows for it, and any request already made. */
    public record SkippedMonth(LocalDate cycleStart, String label, BigDecimal annualCtc, BigDecimal monthlyPay, BigDecimal least,
                               BigDecimal most, Long requestId) {
    }

    /**
     * The months a manager can ask a skipped salary for, for one person: the pay months of the last {@link #MAX_MONTHS_BACK} that have
     * passed, since they joined, that OFPS holds no payroll record for, newest first. A month already paid through OFPS is not offered
     * (it was not skipped), so the picker can only show months the server will accept. {@code requestId} is the request already made
     * for a month, when there is one, so the screen can say so instead of letting a second be sent.
     */
    public List<SkippedMonth> skippedMonthOptions(String employeeId, LocalDate today) {
        Employee emp = proposableEmployee(employeeId, "a payment");
        CompensationStructure.PayType type = structure.get(CompensationStructure.ARREARS_SKIPPED_SALARY);
        java.util.Set<LocalDate> paid = arrearsService.cyclesWithRecord(emp.getEmployeeId());
        LocalDate thisCycle = payPeriodCalculator.getPayPeriodStartContaining(today);
        LocalDate joinCycle = emp.getJoinDate() == null ? null : payPeriodCalculator.getPayPeriodStartContaining(emp.getJoinDate());
        java.util.Map<LocalDate, Long> asked = new java.util.HashMap<>();
        requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(List.of(emp.getEmployeeId())).stream()
                .filter(c -> CompensationStructure.ARREARS_SKIPPED_SALARY.equals(CompensationStructure.codeOf(c))
                        && c.getRelatesTo() != null && HELD_STATUSES.contains(c.getStatus()))
                .forEach(c -> asked.putIfAbsent(c.getRelatesTo(), c.getId()));

        List<SkippedMonth> out = new java.util.ArrayList<>();
        for (int i = 1; i <= MAX_MONTHS_BACK; i++) {
            LocalDate cycle = PayPeriodCalculator.shiftCycle(thisCycle, -i);
            if (joinCycle != null && cycle.isBefore(joinCycle)) break;
            if (paid.contains(cycle)) continue;
            BigDecimal ctc = resolver.annualCtcFor(emp, cycle);
            if (ctc == null || ctc.signum() <= 0) continue;
            CompensationStructure.Range range = CompensationStructure.rangeFor(type, resolver.rangeBase(type, emp, cycle));
            out.add(new SkippedMonth(cycle, PayPeriodCalculator.payMonthLabel(cycle), Money.of(ctc),
                    resolver.monthlyGrossFor(emp, cycle), range.low(), range.high(), asked.get(cycle)));
        }
        return out;
    }

    /** The cycle start of a skipped month, if it is a month a skipped salary can be asked for. */
    private LocalDate validateSkippedMonth(Employee emp, Integer month, Integer year, LocalDate today) {
        if (month == null || year == null) {
            throw bad("Choose the month whose salary was skipped.");
        }
        LocalDate cycle = cycleStartOf(month, year);
        LocalDate thisCycle = payPeriodCalculator.getPayPeriodStartContaining(today);
        String label = PayPeriodCalculator.payMonthLabel(cycle);
        if (!cycle.isBefore(thisCycle)) {
            throw bad(label + " is the current pay month or a later one. A skipped month is one that has already passed.");
        }
        if (cycle.isBefore(PayPeriodCalculator.shiftCycle(thisCycle, -MAX_MONTHS_BACK))) {
            throw bad("The skipped month can be at most " + MAX_MONTHS_BACK + " months back. Ask HR to add anything older.");
        }
        requireNotBeforeJoining(emp, cycle, "nothing can be paid for a pay month before");
        if (arrearsService.hasPayrollRecord(emp.getEmployeeId(), cycle)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "OFPS already holds a payroll record for " + emp.getName() + " in " + label
                    + ", so that month was not skipped. If it was paid at the wrong amount, that is a raise or a correction, not a skipped salary.");
        }
        return cycle;
    }

    /**
     * The Admin asks, from a payroll run in manager review, for a bonus, performance allowance or arrears for someone in it. It is an
     * ordinary request for HR to decide, for the run's pay month, and it goes through every check a request made in Compensation
     * does (the pay type's range, the yearly limit, the month still open). Once HR approves it, it joins the run by itself
     * ({@code CompensationPayrollSync}), like any approved payment.
     *
     * <p>Until 2026-12-08 HR or the Admin could add one here approved and applied on the spot, so one person could add pay with
     * nobody else checking it. The user's rule is that proposing and approving are never one person's: HR decides, so HR adds none
     * (see PayrollAdjustmentController), and what the Admin adds waits for HR.
     *
     * @param runId the run it is asked from; its cycle is the pay month it is paid in
     * @throws ResponseStatusException 409 when the run is not in manager review, 404 when the employee is not on the run, and what
     *                                 {@link #proposeAdjustment} refuses
     */
    @Transactional
    public CompensationRequest proposeInRun(String actor, java.util.UUID runId, String employeeId, Kind kind, String payTypeCode,
                                            BigDecimal amount, String reason, LocalDate today) {
        if (kind == null || !kind.isAdjustment()) {
            throw bad("Choose what to pay: a bonus, a performance allowance or arrears.");
        }
        CompensationStructure.PayType type = structure.forRequest(kind, payTypeCode);
        com.ofps.model.PayrollRun run = computation.runForManualPayment(runId, employeeId == null ? "" : employeeId.trim());
        java.time.YearMonth payMonth = PayPeriodCalculator.payMonthOfCycleStart(run.getCycleStart());
        return proposeAdjustment(actor, employeeId == null ? null : employeeId.trim(), type.code(), payMonth.getMonthValue(),
                payMonth.getYear(), amount, reason, null, null, today);
    }

    private BigDecimal validateAmount(Employee emp, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw bad("Enter an amount greater than zero.");
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            throw bad("The amount can have at most two decimal places.");
        }
        BigDecimal ctc = CompensationResolver.currentAnnualCtc(emp);
        if (ctc.signum() > 0 && amount.compareTo(ctc) > 0) {
            throw bad("₹" + Money.inr(amount) + " is more than a whole year of " + emp.getName() + "'s CTC (₹" + Money.inr(ctc)
                    + "), which looks like a typing mistake. Check the amount.");
        }
        return Money.of(amount);
    }

    /** The cycle start for the chosen pay month, if that month can still take a payment. */
    private LocalDate validateAdjustmentMonth(Employee emp, int payMonth, int payYear, LocalDate today) {
        LocalDate effectiveFrom = cycleStartOf(payMonth, payYear);
        LocalDate thisCycle = payPeriodCalculator.getPayPeriodStartContaining(today);
        if (effectiveFrom.isAfter(PayPeriodCalculator.shiftCycle(thisCycle, MAX_MONTHS_AHEAD))) {
            throw bad("The pay month can be at most " + MAX_MONTHS_AHEAD + " months ahead of the current one.");
        }
        requireNotBeforeJoining(emp, effectiveFrom, "nothing can be paid for a pay month before");
        if (!payableCycles.canTakePayment(effectiveFrom, today)) {
            throw bad(PayPeriodCalculator.payMonthLabel(effectiveFrom) + " pay is closed: its payroll run is signed off, or the month "
                    + "has passed. The earliest month that can still take a payment is "
                    + PayPeriodCalculator.payMonthLabel(payableCycles.firstPayableFrom(effectiveFrom, today)) + ".");
        }
        return effectiveFrom;
    }

    /** Somebody should be told, once this transaction has committed (see {@link CompensationNotice}). */
    private void publishNotice(CompensationNotice.Type type, CompensationRequest r) {
        if (events != null) {
            events.publishEvent(new CompensationNotice(type, r));
        }
    }

    private void publishQueued(CompensationRequest r, String actor) {
        if (events != null) {
            events.publishEvent(new CompensationQueuedEvent(r.getEmployeeId(), r.getId(), r.getEffectiveFrom(), actor));
        }
    }

    // ── Cancelling ────────────────────────────────────────────────────────────

    /**
     * The person who made a request withdraws it: while it waits for HR, or, for a payment, while it is approved but still not in
     * a payroll run. Once a run has taken it the line is removed from the run instead (that closes the request too).
     */
    @Transactional
    public CompensationRequest cancel(Long id, String actor) {
        CompensationRequest r = getForUpdate(id);
        if (actor == null || !actor.equals(r.getCreatedBy())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the person who made a request can cancel it.");
        }
        if (!isCancellableBy(r, actor)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, r.getKind().isAdjustment()
                    ? "Only a request that is waiting for HR, or approved but not yet in a payroll run, can be cancelled. "
                            + "If it is already in the run, remove its line there."
                    : "Only a request that is still waiting for HR can be cancelled.");
        }
        boolean hrHadApproved = r.getStatus() == Status.APPROVED;
        r.setStatus(Status.CANCELLED);
        r.setUpdatedBy(actor);
        requests.save(r);
        auditLogService.log(actor, r.getKind().isAdjustment() ? "COMPENSATION_ADJUSTMENT_CANCELLED" : "SALARY_INCREMENT_CANCELLED",
                "PAYROLL", "Request #" + id + " for " + r.getEmployeeId() + " cancelled"
                        + (hrHadApproved ? " after HR had approved it." : "."));
        if (hrHadApproved) announceWithdrawn(r, actor);
        return r;
    }

    /**
     * Tells HR that a payment it approved will not be paid, because the person who asked took it back: cancelled before a run took
     * it, or its line removed from the run by someone other than HR. HR answers for everything that is paid, so it is not left to find
     * out from the register.
     */
    public void announceWithdrawn(CompensationRequest r, String actor) {
        if (events != null) {
            events.publishEvent(new CompensationNotice(CompensationNotice.Type.WITHDRAWN, r, actor));
        }
    }

    // ── Deciding ──────────────────────────────────────────────────────────────

    /**
     * HR approves a request. For an increment that puts it into effect in the same transaction: the employee's CTC and
     * salary change, the revision is logged, and the decision is written to the approval ledger.
     *
     * @param reviewerRole the reviewer's role, for the ledger ({@code AuthorizationService.primaryRole})
     */
    @Transactional
    public CompensationRequest approve(Long id, String reviewer, String reviewerRole, String note) {
        return approve(id, reviewer, reviewerRole, note, LocalDate.now());
    }

    @Transactional
    public CompensationRequest approve(Long id, String reviewer, String reviewerRole, String note, LocalDate today) {
        return approve(id, reviewer, reviewerRole, note, java.util.Set.of(), today);
    }

    /**
     * @param fullMonths for a back-dated raise: the months (cycle starts) with no payroll in OFPS whose salary was SKIPPED, so a whole
     *                   month at the new pay is owed for each instead of nothing; empty for everything else
     * @param today      injected so the "is that month still open" rule is testable without freezing the clock
     */
    @Transactional
    public CompensationRequest approve(Long id, String reviewer, String reviewerRole, String note, java.util.Set<LocalDate> fullMonths,
                                       LocalDate today) {
        CompensationRequest r = getForUpdate(id);
        requirePending(r);
        requireNotTheMaker(r, reviewer);
        String why = NoteText.limit(note, "The note");
        requireStillOnThePayroll(r);

        if (r.getKind().isAdjustment() && !payableCycles.canTakePayment(r.getEffectiveFrom(), today)) {
            // HR may take days to get to it: the month it was meant for can have been signed off in the meantime
            throw new ResponseStatusException(HttpStatus.CONFLICT, PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom())
                    + " pay is now closed, so this can no longer be paid in it. Reject it and ask for a new request in a later month.");
        }
        if (fullMonths != null && !fullMonths.isEmpty() && (r.getKind() != Kind.INCREMENT || r.isConversion())) {
            throw bad("Only a raise has months to choose; this request is not a raise.");
        }
        if (r.isConversion() && !payableCycles.canTakePayment(r.getEffectiveFrom(), today)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom())
                    + " pay is now closed, so the move can no longer start in it. Reject it and ask for a later month.");
        }
        if (r.isConversion()) {
            try {
                requireNoSignedOffMonthFrom(r.getEffectiveFrom());
            } catch (ResponseStatusException e) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, e.getReason() + " Reject this request and ask again.");
            }
        }
        // two requests that were each within the limit when made can not both be approved if that takes the year over it
        requireWithinYearlyLimit(payTypeOf(r), r.getEmployeeName(), r.getEmployeeId(), r.getEffectiveFrom(), r.getId(), true, today);
        Employee subject = employeeRepository.findByEmployeeId(r.getEmployeeId()).orElse(null);
        if (r.getKind() != Kind.ARREARS && !r.isConversion()) requireNotServingNotice(subject, " Reject this request.");
        if (r.getKind() == Kind.INCREMENT && !r.isConversion()) {
            requireNotOnLeave(subject, " Approve it when they are back, or reject it.");
            requireNotIntern(subject, " Reject this request.");
            requireOutOfProbation(subject, r.getEffectiveFrom(), " Reject this request and propose it again when they are eligible.", today);
        }
        if (r.getKind().isAdjustment()) {
            requireEligibleForPerformancePay(payTypeOf(r), subject, r.getEffectiveFrom(), " Reject this request.", today);
        }
        if (r.getKind() == Kind.INCREMENT) {
            requests.latestApprovedIncrementFor(r.getEmployeeId()).ifPresent(last -> {
                if (!r.getEffectiveFrom().isAfter(last.getEffectiveFrom())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "A raise from "
                            + PayPeriodCalculator.payMonthLabel(last.getEffectiveFrom()) + " was approved for "
                            + r.getEmployeeName() + " after this was proposed. Reject this one and propose a later pay month.");
                }
            });
            incrementService.apply(r, reviewer, fullMonths == null ? java.util.Set.of() : fullMonths);
            // HR's exception was for this one raise
            if (subject != null && subject.getRaiseExceptionReason() != null) {
                employeeRepository.findByEmployeeId(r.getEmployeeId()).ifPresent(fresh -> {
                    fresh.setRaiseExceptionReason(null);
                    fresh.setRaiseExceptionBy(null);
                    fresh.setRaiseExceptionAt(null);
                    employeeRepository.save(fresh);
                });
            }
        }

        r.setStatus(Status.APPROVED);
        stampReview(r, reviewer, why);
        requests.save(r);
        // a back-dated raise may just have queued arrears; the ledger line says so
        List<CompensationRequest> arrears = r.getKind() == Kind.INCREMENT
                ? requests.findBySourceRequestIdInAndDeletedAtIsNull(List.of(r.getId())) : List.of();
        approvalHistory.record(Domain.COMPENSATION_REQUEST, String.valueOf(r.getId()), ledgerLabel(r),
                r.getEmployeeId(), r.getEmployeeName(), Decision.APPROVED, why, ledgerDetail(r, arrears), reviewer, reviewerRole);
        if (r.getKind().isAdjustment()) publishQueued(r, reviewer);
        publishNotice(CompensationNotice.Type.APPROVED, r);
        return r;
    }

    /** HR rejects a request. A reason is mandatory. */
    @Transactional
    public CompensationRequest reject(Long id, String reviewer, String reviewerRole, String reason) {
        CompensationRequest r = getForUpdate(id);
        requirePending(r);
        requireNotTheMaker(r, reviewer);
        String why = NoteText.limit(reason, "The reason");
        if (why == null || why.isEmpty()) {
            throw bad("A reason is required when rejecting a request.");
        }

        r.setStatus(Status.REJECTED);
        stampReview(r, reviewer, why);
        requests.save(r);
        approvalHistory.record(Domain.COMPENSATION_REQUEST, String.valueOf(r.getId()), ledgerLabel(r),
                r.getEmployeeId(), r.getEmployeeName(), Decision.REJECTED, why, ledgerDetail(r, List.of()), reviewer, reviewerRole);
        publishNotice(CompensationNotice.Type.REJECTED, r);
        return r;
    }

    // ── Reading ───────────────────────────────────────────────────────────────

    public CompensationRequest get(Long id) {
        return requests.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Request not found."));
    }

    /**
     * The request, locked for the rest of the transaction, and read as it is NOW: every change of its status starts here.
     *
     * <p>Taking the lock is not enough. The endpoints read a request before they ask for the decision (to check whose pay it is, or to
     * work out the arrears), so by the time the lock is granted this web request already holds an older copy, and Hibernate hands that
     * copy back whatever the row now says. Two decisions at once (a double click, two HR users) then each saw "waiting": both
     * approved, the ledger got two rows, and an approval against a rejection both returned 200 and left the ledger saying both.
     * Refreshing after the lock makes the second decision see the first.
     */
    private CompensationRequest getForUpdate(Long id) {
        CompensationRequest r = requests.lockById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Request not found."));
        if (entityManager != null) entityManager.refresh(r);
        return r;
    }

    /** HR/Admin queue: one status, or everything when {@code status} is null. Newest first. */
    public List<CompensationRequest> queue(Status status) {
        return status == null
                ? requests.findByDeletedAtIsNullOrderByCreatedAtDesc()
                : requests.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(status);
    }

    /**
     * Can this person withdraw this request as it stands? The one rule behind {@link #cancel} and the Cancel button on the manager's
     * screen: only the person who made it, and only while it waits for HR or, for a payment, while it is approved but not yet in a
     * run (arrears an approved raise produced are not the manager's to withdraw).
     */
    public static boolean isCancellableBy(CompensationRequest r, String actor) {
        if (actor == null || !actor.equals(r.getCreatedBy())) return false;
        boolean queuedPayment = r.getStatus() == Status.APPROVED && r.getKind().isAdjustment()
                && CompensationRequest.SOURCE_MANAGER.equals(r.getSource());
        return r.getStatus() == Status.PENDING || queuedPayment;
    }

    /** How many requests are waiting for HR: the number on the HR sidebar. */
    public long pendingCount() {
        return requests.countByStatusAndDeletedAtIsNull(Status.PENDING);
    }

    /** A manager's view: requests about their team, plus anything they made themselves. Newest first. */
    public List<CompensationRequest> listForManager(String managerUsername, Collection<String> teamEmployeeIds) {
        List<CompensationRequest> mine = requests.findByCreatedByAndDeletedAtIsNullOrderByCreatedAtDesc(managerUsername);
        if (teamEmployeeIds == null || teamEmployeeIds.isEmpty()) return mine;
        java.util.Map<Long, CompensationRequest> merged = new java.util.LinkedHashMap<>();
        requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(teamEmployeeIds).forEach(r -> merged.put(r.getId(), r));
        mine.forEach(r -> merged.putIfAbsent(r.getId(), r));
        return merged.values().stream()
                .sorted(java.util.Comparator.comparing(CompensationRequest::getCreatedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())))
                .toList();
    }

    /**
     * For each given APPROVED increment, the arrears it generated (if it was back-dated). One query for the whole list; increments
     * with none are absent from the map.
     */
    public java.util.Map<Long, List<CompensationRequest>> arrearsBySource(Collection<CompensationRequest> shown) {
        List<Long> ids = shown.stream()
                .filter(r -> r.getKind() == Kind.INCREMENT && r.getStatus() == Status.APPROVED && r.getId() != null)
                .map(CompensationRequest::getId).toList();
        if (ids.isEmpty()) return java.util.Map.of();
        return requests.findBySourceRequestIdInAndDeletedAtIsNull(ids).stream()
                .collect(java.util.stream.Collectors.groupingBy(CompensationRequest::getSourceRequestId));
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    /**
     * HR may take days to decide, and someone can leave in the meantime. A request is only made for a person who is on the payroll
     * ({@link #proposableEmployee}), so it cannot be approved for one who no longer is: a raise would change the CTC of someone who
     * has gone, and a payment would wait in the queue for a run that will never include them. Rejecting stays possible.
     */
    private void requireStillOnThePayroll(CompensationRequest r) {
        Employee emp = employeeRepository.findByEmployeeId(r.getEmployeeId() == null ? "" : r.getEmployeeId())
                .filter(e -> !Boolean.TRUE.equals(e.getIsDeleted())).orElse(null);
        if (emp == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, r.getEmployeeName() + " is no longer on the payroll, so this request "
                    + "cannot be approved. Reject it.");
        }
        if (!com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED.contains(emp.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, emp.getName() + " is now " + emp.getStatus() + ", so this request "
                    + "cannot be approved. Reject it.");
        }
    }

    private static void requirePending(CompensationRequest r) {
        if (r.getStatus() != Status.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This request has already been " + r.getStatus().name().toLowerCase() + ".");
        }
    }

    private static void requireNotTheMaker(CompensationRequest r, String reviewer) {
        if (reviewer != null && reviewer.equals(r.getCreatedBy())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "You made this request, so someone else has to decide it.");
        }
    }

    private static void stampReview(CompensationRequest r, String reviewer, String note) {
        r.setReviewedBy(reviewer);
        r.setReviewedAt(LocalDateTime.now());
        r.setReviewNote(note);
        r.setUpdatedBy(reviewer);
    }

    private String ledgerLabel(CompensationRequest r) {
        String type = structure.labelOf(CompensationStructure.codeOf(r), r.getKind());
        if (r.isConversion()) return type + ": " + conversionText(r);
        return r.getKind() == Kind.INCREMENT
                ? type + " ₹" + Money.inr(r.getOldAnnualCtc()) + " -> ₹" + Money.inr(r.getNewAnnualCtc())
                        + " (" + PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom()) + ")"
                : type + " ₹" + Money.inr(r.getAmount()) + " (" + PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom()) + ")";
    }

    private String ledgerDetail(CompensationRequest r, List<CompensationRequest> arrears) {
        String type = structure.labelOf(CompensationStructure.codeOf(r), r.getKind());
        String arrearsNote = arrears.isEmpty() ? "" : " Arrears of ₹" + Money.inr(arrears.get(0).getAmount()) + " queued for "
                + PayPeriodCalculator.payMonthLabel(arrears.get(0).getEffectiveFrom()) + " pay.";
        if (r.isConversion()) {
            return conversionText(r) + ". Annual CTC ₹" + Money.inr(r.getOldAnnualCtc()) + " -> ₹" + Money.inr(r.getNewAnnualCtc())
                    + ". Reason: " + r.getReason();
        }
        return r.getKind() == Kind.INCREMENT
                ? "Annual CTC ₹" + Money.inr(r.getOldAnnualCtc()) + " -> ₹" + Money.inr(r.getNewAnnualCtc()) + " (+"
                        + percentUp(r.getOldAnnualCtc(), r.getNewAnnualCtc()) + "%) from " + PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom())
                        + " pay." + arrearsNote + " Reason: " + r.getReason()
                : type + " of ₹" + Money.inr(r.getAmount()) + " in " + PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom())
                        + " pay. Reason: " + r.getReason();
    }

    /** (new - old) / old as a percentage with two decimals, e.g. "20.00". */
    static String percentUp(BigDecimal old, BigDecimal now) {
        return now.subtract(old).multiply(BigDecimal.valueOf(100)).divide(old, 2, RoundingMode.HALF_UP).toPlainString();
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException openProposalExists(Employee emp) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "There is already an open raise proposal for " + emp.getName()
                + ". Wait for HR to decide it, or cancel it first.");
    }

    private static ResponseStatusException laterThanApproved(Employee emp, CompensationRequest last) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "A raise from "
                + PayPeriodCalculator.payMonthLabel(last.getEffectiveFrom()) + " is already approved for " + emp.getName()
                + ". Choose a later pay month.");
    }
}
