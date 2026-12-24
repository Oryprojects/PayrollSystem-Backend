package com.ofps.controller;

import com.ofps.common.EmployeeStatuses;
import com.ofps.common.Money;
import com.ofps.dto.ApiResponse;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.CompensationRequestService;
import com.ofps.service.CompensationResolver;
import com.ofps.service.CompensationRunCheck;
import com.ofps.service.CompensationStructure;
import com.ofps.service.PayPeriodCalculator;
import com.ofps.service.PayableCycles;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Manager portal -> Compensation: propose a salary increment, bonus, performance allowance or arrears payment for someone on your
 * team and follow what happens to it.
 *
 * <p>The Admin uses the same screen for the people the Admin proposes for. Who proposes for whom is
 * {@code AuthorizationService.canProposePayFor}: a manager for the people who report to them, except HR staff and managers; the
 * Admin for every HR person and every manager, and for the Admin's own reports; nobody for themselves.
 *
 * <p>A proposer only ever PROPOSES. HR alone decides ({@code HrCompensationRequestController}), every request, whatever its size:
 * nothing is approved by a limit. What a request may be is set by the pay structure ({@link CompensationStructure}): it names a pay
 * type, its amount must be inside that type's range, and the person can have only so many of that type in a financial year.
 */
@RestController
@RequestMapping("/api/manager/compensation")
@PreAuthorize("@authz.hasAnyRole(authentication,'MANAGER','ADMIN')")
public class ManagerCompensationController {

    @org.springframework.beans.factory.annotation.Autowired
    private com.ofps.service.RaiseEligibility eligibility;

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    @Autowired private AuthorizationService authz;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private CompensationRequestService service;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private CompensationStructure structure;
    @Autowired private CompensationRunCheck runCheck;
    @Autowired private PayrollRunRepository payrollRuns;
    @Autowired private PayPeriodCalculator payPeriodCalculator;
    @Autowired private PayableCycles payableCycles;

    // ── GET /team ─────────────────────────────────────────────────────────────
    // The people this manager can propose a raise for (direct reports, never themselves), with what each earns now and any
    // open or last-approved raise, so the screen needs no further calls to draw its table. For each person: what they already have
    // of each pay type in each financial year (so the form can say "1 of 4 used"), and the range each pay type allows for them.
    @GetMapping("/team")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> team(Authentication auth) {
        String email = authz.resolvePrincipalEmail(auth);
        if (email == null) return ResponseEntity.badRequest().body(ApiResponse.error("Your account has no email on record."));

        Long selfId = employeeRepository.findByEmail(email).map(Employee::getId).orElse(null);
        // Only the people the caller may propose for (a manager: their reports but not HR staff or managers; the Admin: HR staff,
        // managers and the Admin's reports), so the screen never offers what the server would refuse.
        List<Employee> team = proposable(auth, email).stream()
                .filter(e -> EmployeeStatuses.CURRENTLY_EMPLOYED.contains(e.getStatus()))
                .filter(e -> selfId == null || !selfId.equals(e.getId()))
                .sorted(Comparator.comparing(e -> e.getName() == null ? "" : e.getName(), String.CASE_INSENSITIVE_ORDER))
                .toList();

        Map<String, List<CompensationRequest>> everything = requests
                .findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(
                        team.stream().map(Employee::getEmployeeId).toList()).stream()
                .collect(Collectors.groupingBy(CompensationRequest::getEmployeeId));
        List<CompensationStructure.PayType> payTypes = structure.all();
        Map<String, CompensationStructure.PayType> byCode = byCode(payTypes);

        com.ofps.service.RaiseEligibility.Policy policy = eligibility == null ? null : eligibility.policy();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Employee e : team) {
            List<CompensationRequest> all = everything.getOrDefault(e.getEmployeeId(), List.of());
            List<CompensationRequest> mine = all.stream().filter(r -> r.getKind() == Kind.INCREMENT).toList();
            BigDecimal ctc = CompensationResolver.currentAnnualCtc(e);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("employeeId", e.getEmployeeId());
            m.put("name", e.getName());
            m.put("department", e.getDepartment());
            m.put("designation", e.getDesignation() != null ? e.getDesignation() : e.getRole());
            m.put("employmentType", e.getEmploymentType());
            m.put("status", e.getStatus());
            // the badge: whether a raise or a payment can be proposed today, and if not, why
            if (eligibility != null) m.put("eligibility", eligibility.of(e, policy, LocalDate.now()));
            // no raise during probation: the screen says until when, and the first pay month a raise may start in
            boolean onProbation = "Probation".equalsIgnoreCase(e.getStatus() == null ? null : e.getStatus().trim());
            m.put("onProbation", onProbation);
            m.put("probationEndDate", onProbation ? e.getProbationEndDate() : null);
            LocalDate raiseFrom = service.earliestRaiseCycle(e);
            m.put("raiseFromPayMonth", raiseFrom == null ? null : PayPeriodCalculator.payMonthLabel(raiseFrom));
            m.put("raiseFromCycle", raiseFrom);
            m.put("role", authz.loginRoleOf(e));   // the Admin's list mixes HR staff, managers and reports: say which each is
            m.put("joinDate", e.getJoinDate());
            // an intern can be moved to Full-Time (the same rule payroll uses to tell who is one)
            m.put("intern", EmployeeStatuses.isIntern(e.getEmploymentType(), e.getDesignation() != null ? e.getDesignation() : e.getRole()));
            // how long the internship runs and the day it ends (null for someone whose internship was never recorded)
            m.put("internshipMonths", e.getInternshipMonths());
            m.put("internshipEndDate", e.getInternshipEndDate());
            m.put("annualCtc", Money.of(ctc));
            m.put("monthlyGross", CompensationResolver.currentMonthlyGross(e));
            m.put("pendingIncrement", mine.stream().filter(r -> r.getStatus() == Status.PENDING).findFirst()
                    .map(r -> CompensationRequestView.of(r, byCode)).orElse(null));
            m.put("lastIncrement", mine.stream().filter(r -> r.getStatus() == Status.APPROVED)
                    .max(Comparator.comparing(CompensationRequest::getEffectiveFrom))
                    .map(r -> CompensationRequestView.of(r, byCode)).orElse(null));
            // what counts towards each pay type's yearly limit, by financial year ("2026-27"), so the screen can say "1 of 4" for the
            // type and month chosen
            m.put("usageByYear", usageByYear(all));
            // what each pay type allows for this person, in rupees, so the form shows real numbers and never does the sums itself
            m.put("ranges", ranges(payTypes, ctc));
            rows.add(m);
        }
        return ResponseEntity.ok(ApiResponse.ok(rows));
    }

    /** How many of each pay type a person has in each financial year, counting everything that is spoken for (waiting, approved, paid). */
    static Map<String, Map<String, Integer>> usageByYear(List<CompensationRequest> all) {
        Map<String, Map<String, Integer>> out = new TreeMap<>();
        for (CompensationRequest r : all) {
            if (!CompensationRequestService.HELD_STATUSES.contains(r.getStatus())) continue;
            out.computeIfAbsent(CompensationStructure.codeOf(r), k -> new TreeMap<>())
                    .merge(CompensationRequestService.financialYearOf(r.getEffectiveFrom()), 1, Integer::sum);
        }
        return out;
    }

    /**
     * What each pay type a manager can ask for allows for one person with this annual CTC. A raise type: the lowest and highest new
     * annual CTC (whole rupees, inside the type's percentage range). A payment type: the least and most in rupees. The salary of a
     * skipped month has no entry: its range depends on which month it is (see {@code /skipped-months}).
     */
    static Map<String, Map<String, Object>> ranges(List<CompensationStructure.PayType> types, BigDecimal ctc) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (ctc == null || ctc.signum() <= 0) return out;
        for (CompensationStructure.PayType t : types) {
            if (!t.manual() || t.basis() == CompensationStructure.Basis.MONTHS_OF_PAY) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            if (t.kind() == Kind.INCREMENT) {
                if (t.min().signum() > 0) {
                    BigDecimal low = ctc.multiply(BigDecimal.ONE.add(t.min().divide(HUNDRED, Money.MC)));
                    m.put("newCtcLow", Money.of(low.setScale(0, RoundingMode.CEILING)));
                }
                if (t.max().signum() > 0) {
                    BigDecimal high = ctc.multiply(BigDecimal.ONE.add(t.max().divide(HUNDRED, Money.MC)));
                    m.put("newCtcHigh", Money.of(high.setScale(0, RoundingMode.FLOOR)));
                }
            } else {
                CompensationStructure.Range r = CompensationStructure.rangeFor(t, ctc);
                m.put("low", r.low());
                m.put("high", r.high());
            }
            if (!m.isEmpty()) out.put(t.code(), m);
        }
        return out;
    }

    private static Map<String, CompensationStructure.PayType> byCode(List<CompensationStructure.PayType> types) {
        Map<String, CompensationStructure.PayType> m = new LinkedHashMap<>();
        types.forEach(t -> m.put(t.code(), t));
        return m;
    }

    // ── GET /pay-months ───────────────────────────────────────────────────────
    // The pay months a raise can start from, each with the state of its run, so the screen can say "this month is already paid:
    // the difference will be paid as arrears" before the manager commits. `payable` says whether the month can still take a
    // one-off payment (bonus, allowance, arrears): its run is not signed off, or it has no run yet and is not in the past.
    // `state` says why a month is closed, so the screen does not call a month "paid" that was only signed off, or that has no run
    // at all: OPEN, SIGNED_OFF (run approved, payment not confirmed), PAID, NO_RUN (a past month with no payroll in OFPS).
    @GetMapping("/pay-months")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> payMonths() {
        return ResponseEntity.ok(ApiResponse.ok(incrementPayMonths(LocalDate.now())));
    }

    List<Map<String, Object>> incrementPayMonths(LocalDate today) {
        LocalDate thisCycle = payPeriodCalculator.getPayPeriodStartContaining(today);
        Map<LocalDate, PayrollRun> runsByCycle = payableCycles.runsByCycleStart();
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = CompensationRequestService.MAX_MONTHS_AHEAD; i >= -CompensationRequestService.MAX_MONTHS_BACK; i--) {
            LocalDate start = PayPeriodCalculator.shiftCycle(thisCycle, i);
            java.time.YearMonth pm = PayPeriodCalculator.payMonthOfCycleStart(start);
            PayrollRun run = runsByCycle.get(start);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("month", pm.getMonthValue());
            m.put("year", pm.getYear());
            m.put("label", PayPeriodCalculator.payMonthLabel(start));
            m.put("cycleStart", start);
            m.put("cycleEnd", payPeriodCalculator.getPayPeriodEnd(pm.getMonthValue(), pm.getYear()));
            m.put("runStatus", run != null && run.getStatus() != null ? run.getStatus().name() : null);
            m.put("current", i == 0);
            m.put("past", i < 0);
            m.put("payable", payableCycles.canTakePayment(start, today, runsByCycle));
            m.put("state", payableCycles.stateOf(start, today, runsByCycle).name());
            m.put("financialYear", CompensationRequestService.financialYearOf(start));
            out.add(m);
        }
        return out;
    }

    // ── GET /skipped-months?employeeId= ───────────────────────────────────────
    // The past months a skipped salary can be asked for, for one person: months OFPS holds no payroll record for, since they
    // joined, up to a year back. A month that was paid through OFPS is not offered, so the picker only shows months the server will
    // accept. Each says what that month's pay was and the least and most the pay structure allows for it.
    @GetMapping("/skipped-months")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> skippedMonths(@RequestParam String employeeId, Authentication auth) {
        if (!authz.canProposePayFor(auth, employeeId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(authz.isSelf(auth, employeeId)
                    ? "You cannot add a payment to your own pay. Ask another approver to do it."
                    : notYoursToPropose(auth)));
        }
        List<Map<String, Object>> out = service.skippedMonthOptions(employeeId, LocalDate.now()).stream().map(s -> {
            java.time.YearMonth pm = PayPeriodCalculator.payMonthOfCycleStart(s.cycleStart());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("cycleStart", s.cycleStart());
            m.put("month", pm.getMonthValue());
            m.put("year", pm.getYear());
            m.put("label", s.label());
            m.put("financialYear", CompensationRequestService.financialYearOf(s.cycleStart()));
            m.put("annualCtc", s.annualCtc());
            m.put("monthlyPay", s.monthlyPay());
            m.put("least", s.least());
            m.put("most", s.most());
            m.put("requestId", s.requestId());
            return m;
        }).toList();
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    // ── POST /increments ──────────────────────────────────────────────────────
    // Body: { "employeeId": "...", "payType": "ANNUAL_INCREMENT"?, "newAnnualCtc": 1080000, "payMonth": 11, "payYear": 2026,
    //         "reason": "..." }
    @PostMapping("/increments")
    public ResponseEntity<ApiResponse<Map<String, Object>>> propose(@RequestBody Map<String, Object> body, Authentication auth) {
        String employeeId = text(body.get("employeeId"));
        if (employeeId.isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("employeeId is required."));
        }
        if (!authz.canProposePayFor(auth, employeeId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(authz.isSelf(auth, employeeId)
                    ? "You cannot propose a raise for yourself. Ask another approver to do it."
                    : notYoursToPropose(auth)));
        }

        BigDecimal newCtc;
        int payMonth;
        int payYear;
        try {
            newCtc = new BigDecimal(text(body.get("newAnnualCtc")));
            payMonth = Integer.parseInt(text(body.get("payMonth")));
            payYear = Integer.parseInt(text(body.get("payYear")));
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(
                    "Enter the new annual CTC as a number, and choose the first pay month."));
        }

        String payType = text(body.get("payType"));
        CompensationRequest r = service.proposeIncrement(auth.getName(), employeeId, payType.isEmpty() ? null : payType, payMonth,
                payYear, newCtc, body.get("reason") == null ? null : body.get("reason").toString(), LocalDate.now());
        return ResponseEntity.ok(ApiResponse.ok("Raise proposed for " + r.getEmployeeName() + ". HR will review it.",
                CompensationRequestView.of(r, byCode(structure.all()))));
    }

    // ── POST /intern-conversions ──────────────────────────────────────────────
    // Move an intern to Full-Time on performance. Body: { "employeeId": "...", "newDesignation": "Software Engineer",
    // "newMonthlyGross": 40000, "newAnnualCtc": 505000, "payMonth": 9, "payYear": 2026, "reason": "..." }. It waits for HR.
    @PostMapping("/intern-conversions")
    public ResponseEntity<ApiResponse<Map<String, Object>>> convertIntern(@RequestBody Map<String, Object> body, Authentication auth) {
        String employeeId = text(body.get("employeeId"));
        if (employeeId.isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("employeeId is required."));
        }
        if (!authz.canProposePayFor(auth, employeeId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(authz.isSelf(auth, employeeId)
                    ? "You cannot change your own employment. Ask another approver to do it."
                    : notYoursToPropose(auth)));
        }

        BigDecimal newGross;
        BigDecimal newCtc;
        int payMonth;
        int payYear;
        try {
            newGross = new BigDecimal(text(body.get("newMonthlyGross")));
            newCtc = new BigDecimal(text(body.get("newAnnualCtc")));
            payMonth = Integer.parseInt(text(body.get("payMonth")));
            payYear = Integer.parseInt(text(body.get("payYear")));
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(
                    "Enter the new Monthly Gross and annual CTC as numbers, and choose the first pay month."));
        }

        Integer probationMonths = null;
        if (body.get("probationMonths") != null && !text(body.get("probationMonths")).isEmpty()) {
            try {
                probationMonths = Integer.parseInt(text(body.get("probationMonths")));
            } catch (NumberFormatException e) {
                return ResponseEntity.badRequest().body(ApiResponse.error("Choose the probation length from the list."));
            }
        }

        CompensationRequest r = service.proposeInternConversion(auth.getName(), employeeId, text(body.get("newDesignation")), newGross,
                newCtc, payMonth, payYear, body.get("reason") == null ? null : body.get("reason").toString(), probationMonths,
                LocalDate.now());
        return ResponseEntity.ok(ApiResponse.ok("Sent to HR: " + r.getEmployeeName() + " moves to Full-Time once HR approves it.",
                CompensationRequestView.of(r, byCode(structure.all()))));
    }

    // ── GET /structure ────────────────────────────────────────────────────────
    // What the forms offer: each pay type a manager can ask for, with its least, most and times a year in words, and how far the pay
    // month can be from now. `reviewed` is false while the structure is still the starting one for an IT company.
    @GetMapping("/structure")
    public ResponseEntity<ApiResponse<Map<String, Object>>> payStructure() {
        Map<String, Object> m = CompensationStructureView.of(structure.current(), false, true);
        m.put("maxMonthsAhead", CompensationRequestService.MAX_MONTHS_AHEAD);
        m.put("maxMonthsBack", CompensationRequestService.MAX_MONTHS_BACK);
        return ResponseEntity.ok(ApiResponse.ok(m));
    }

    // ── POST /adjustments ─────────────────────────────────────────────────────
    // Body: { "employeeId": "...", "payType": "SPOT_AWARD", "amount": 5000, "payMonth": 11, "payYear": 2026, "reason": "...",
    //         "relatesMonth": 8, "relatesYear": 2026 }    (relatesMonth/Year only for the salary of a skipped month)
    // "kind": "BONUS|PERFORMANCE_ALLOWANCE|ARREARS" in place of payType still works: it means that kind's default pay type.
    @PostMapping("/adjustments")
    public ResponseEntity<ApiResponse<Map<String, Object>>> proposeAdjustment(@RequestBody Map<String, Object> body, Authentication auth) {
        String employeeId = text(body.get("employeeId"));
        if (employeeId.isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("employeeId is required."));
        }
        if (!authz.canProposePayFor(auth, employeeId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(authz.isSelf(auth, employeeId)
                    ? "You cannot add a payment to your own pay. Ask another approver to do it."
                    : notYoursToPropose(auth)));
        }
        String payType = text(body.get("payType"));
        if (payType.isEmpty()) {
            Kind kind = parseEnum(Kind.class, text(body.get("kind")), "kind");
            if (kind == null || !kind.isAdjustment()) {
                return ResponseEntity.badRequest().body(ApiResponse.error("Choose what to pay: pick a pay type from the list."));
            }
            payType = CompensationStructure.DEFAULT_TYPE.get(kind);
        }

        BigDecimal amount;
        int payMonth;
        int payYear;
        try {
            amount = new BigDecimal(text(body.get("amount")));
            payMonth = Integer.parseInt(text(body.get("payMonth")));
            payYear = Integer.parseInt(text(body.get("payYear")));
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Enter the amount as a number, and choose the pay month."));
        }
        Integer relatesMonth;
        Integer relatesYear;
        try {
            relatesMonth = optionalInt(body.get("relatesMonth"));
            relatesYear = optionalInt(body.get("relatesYear"));
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Choose the skipped month from the list."));
        }

        CompensationRequest r = service.proposeAdjustment(auth.getName(), employeeId, payType, payMonth, payYear, amount,
                body.get("reason") == null ? null : body.get("reason").toString(), relatesMonth, relatesYear, LocalDate.now());
        Map<String, CompensationStructure.PayType> types = byCode(structure.all());
        return ResponseEntity.ok(ApiResponse.ok(adjustmentOutcome(r, types.get(CompensationStructure.codeOf(r))),
                CompensationRequestView.of(r, types)));
    }

    /**
     * What the manager is told when a payment is proposed. It always goes to HR, so the message says that, and says which month's pay
     * it is for.
     */
    static String adjustmentOutcome(CompensationRequest r, CompensationStructure.PayType type) {
        String label = type != null ? type.label() : r.getKind().label();
        String month = PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom());
        return label + " of ₹" + Money.inr(r.getAmount()) + " for " + r.getEmployeeName() + " is with HR for approval, for "
                + month + " pay.";
    }

    // ── GET /requests?kind=&status= ───────────────────────────────────────────
    @GetMapping("/requests")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list(
            @RequestParam(required = false) String kind, @RequestParam(required = false) String status, Authentication auth) {
        String email = authz.resolvePrincipalEmail(auth);
        // what the caller made, and what is about the people they may propose for: a manager no longer sees the raise of an HR
        // person or a manager who reports to them, because the Admin proposes those
        List<String> teamIds = email == null ? List.of()
                : proposable(auth, email).stream().map(Employee::getEmployeeId).toList();
        Kind wantKind = parseEnum(Kind.class, kind, "kind");
        Status wantStatus = parseEnum(Status.class, status, "status");

        List<CompensationRequest> shown = service.listForManager(auth.getName(), teamIds).stream()
                .filter(r -> wantKind == null || r.getKind() == wantKind)
                .filter(r -> wantStatus == null || r.getStatus() == wantStatus)
                .toList();
        Map<Long, List<CompensationRequest>> arrears = service.arrearsBySource(shown);
        Map<LocalDate, PayrollRun> runsByCycle = payableCycles.runsByCycleStart();
        Map<String, CompensationStructure.PayType> types = byCode(structure.all());
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> out = shown.stream()
                .map(r -> {
                    Map<String, Object> view = CompensationRequestView.withQueueState(CompensationRequestView.of(r, arrears.get(r.getId()), types), r,
                            runsByCycle.get(r.getEffectiveFrom()), payableCycles.canTakePayment(r.getEffectiveFrom(), today, runsByCycle));
                    view.put("canCancel", CompensationRequestService.isCancellableBy(r, auth.getName()));   // the screen never guesses
                    return view;
                })
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    // ── GET /run-check?runId= ─────────────────────────────────────────────────
    // After a run is computed and waiting for the manager: what HR approved for that pay month for this manager's team, against what
    // the run actually holds. HR approves every request and payroll applies it by itself; this is how the manager sees that the right
    // amount went in. Read-only: a difference is told to HR, who puts it right.
    @GetMapping("/run-check")
    public ResponseEntity<ApiResponse<Map<String, Object>>> runCheck(@RequestParam UUID runId, Authentication auth) {
        String email = authz.resolvePrincipalEmail(auth);
        if (email == null) return ResponseEntity.badRequest().body(ApiResponse.error("Your account has no email on record."));
        PayrollRun run = payrollRuns.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll run not found."));

        Long selfId = employeeRepository.findByEmail(email).map(Employee::getId).orElse(null);
        Map<String, String> team = new LinkedHashMap<>();
        proposable(auth, email).stream()
                .filter(e -> selfId == null || !selfId.equals(e.getId()))
                .forEach(e -> team.put(e.getEmployeeId(), e.getName()));

        return ResponseEntity.ok(ApiResponse.ok(runCheckView(runCheck.check(run, team))));
    }

    static Map<String, Object> runCheckView(CompensationRunCheck.Check c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", c.runId());
        m.put("period", c.period());
        m.put("runStatus", c.runStatus());
        m.put("matching", c.matching());
        m.put("notYet", c.notYet());
        m.put("needAttention", c.needAttention());
        m.put("items", c.items().stream().map(i -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("requestId", i.requestId());
            x.put("employeeId", i.employeeId());
            x.put("employeeName", i.employeeName());
            x.put("kind", i.kind());
            x.put("what", i.what());
            x.put("expected", i.expected());
            x.put("applied", i.applied());
            x.put("result", i.result());
            x.put("note", i.note());
            return x;
        }).toList());
        return m;
    }

    // ── POST /requests/{id}/cancel ────────────────────────────────────────────
    @PostMapping("/requests/{id}/cancel")
    public ResponseEntity<ApiResponse<Map<String, Object>>> cancel(@PathVariable Long id, Authentication auth) {
        CompensationRequest r = service.cancel(id, auth.getName());
        return ResponseEntity.ok(ApiResponse.ok("Request cancelled.", CompensationRequestView.of(r, byCode(structure.all()))));
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    /**
     * The people (not deleted) the caller may propose for, {@code AuthorizationService.proposablePeople}: looked for among everyone
     * for the Admin, among a manager's own reports for a manager.
     */
    private List<Employee> proposable(Authentication auth, String email) {
        List<Employee> pool = authz.hasAnyRole(auth, "ADMIN") ? employeeRepository.findAll()
                : employeeRepository.findByReportingManagerIgnoreCase(email);
        java.util.function.Predicate<Employee> mayPropose = authz.proposablePeople(auth);
        return pool.stream()
                .filter(e -> !Boolean.TRUE.equals(e.getIsDeleted()))
                .filter(mayPropose)
                .toList();
    }

    /** Why someone else's request is not the caller's to make, in the words of the rule. */
    private String notYoursToPropose(Authentication auth) {
        return authz.hasAnyRole(auth, "ADMIN")
                ? "The Admin proposes for HR staff, managers and the people who report to the Admin. "
                        + "Anyone else's is proposed by their reporting manager."
                : "You can propose only for people who report to you. For HR staff and managers, the Admin proposes.";
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    private static Integer optionalInt(Object o) {
        String t = text(o);
        return t.isEmpty() ? null : Integer.valueOf(t);
    }

    static <E extends Enum<E>> E parseEnum(Class<E> type, String raw, String what) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown " + what + ": " + raw);
        }
    }
}
