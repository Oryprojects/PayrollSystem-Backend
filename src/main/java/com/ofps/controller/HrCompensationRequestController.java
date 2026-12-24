package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.dto.ApiResponse;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.CompensationRequestService;
import com.ofps.service.CompensationResolver;
import com.ofps.service.CompensationStructure;
import com.ofps.service.IncrementArrearsService;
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
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * HR's queue for compensation requests: salary increments, bonuses, performance allowances, arrears and interns' moves to Full-Time,
 * proposed by a manager (for their reports) or the Admin (for HR staff and managers). EVERY request lands here, whatever its size:
 * nothing is approved by a limit, because HR records and answers for everything that is paid.
 *
 * <p><b>HR alone decides (2026-12-08).</b> The Admin proposes, so the Admin does not decide: proposing and approving are never in one
 * person's hands. Base path /api/hr/**, which SecurityConfig allow-lists to HR+ADMIN at the URL level; this class narrows it to HR.
 * Two rules hold as well: the person who made a request never decides it (CompensationRequestService), and nobody decides a request
 * about their own pay (below), so an HR person's own raise is decided by another HR person.
 */
@RestController
@RequestMapping("/api/hr/compensation-requests")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
@PreAuthorize("@authz.hasAnyRole(authentication,'HR')")
public class HrCompensationRequestController {

    @Autowired private CompensationRequestService service;
    @Autowired private AuthorizationService authz;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private PayableCycles payableCycles;
    @Autowired private IncrementArrearsService arrearsService;
    @Autowired private CompensationStructure structure;

    public static class ReviewRequest {
        public String note;
        public String reason;
        /**
         * For a back-dated raise: the months (cycle starts, "2026-04-01") with no payroll in OFPS whose salary was SKIPPED, so a whole
         * month at the new pay is owed for each instead of nothing. HR chooses them in the approval dialog.
         */
        public List<String> fullMonths;
    }

    // ── GET ?status=&kind= ────────────────────────────────────────────────────
    // Newest first. No status means every request; the screen opens on PENDING.
    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> queue(
            @RequestParam(required = false) String status, @RequestParam(required = false) String kind) {
        Status wantStatus = ManagerCompensationController.parseEnum(Status.class, status, "status");
        Kind wantKind = ManagerCompensationController.parseEnum(Kind.class, kind, "kind");
        List<CompensationRequest> shown = service.queue(wantStatus).stream()
                .filter(r -> wantKind == null || r.getKind() == wantKind)
                .toList();
        Map<Long, List<CompensationRequest>> arrears = service.arrearsBySource(shown);
        Map<LocalDate, PayrollRun> runsByCycle = payableCycles.runsByCycleStart();
        Map<String, CompensationStructure.PayType> types = typesByCode();
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> out = shown.stream()
                .map(r -> CompensationRequestView.withQueueState(withContext(r, arrears.get(r.getId()), types), r,
                        runsByCycle.get(r.getEffectiveFrom()), payableCycles.canTakePayment(r.getEffectiveFrom(), today, runsByCycle)))
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    // ── GET /pending-count ────────────────────────────────────────────────────
    // The number on the HR sidebar: requests waiting for a decision.
    @GetMapping("/pending-count")
    public ResponseEntity<ApiResponse<Map<String, Object>>> pendingCount() {
        return ResponseEntity.ok(ApiResponse.ok(Map.of("count", service.pendingCount())));
    }

    // ── POST /{id}/approve   { "note": "optional", "fullMonths": ["2026-04-01"] (optional, raises only) } ──────────────
    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<Map<String, Object>>> approve(
            @PathVariable Long id, @RequestBody(required = false) ReviewRequest req, Authentication auth) {
        ResponseEntity<ApiResponse<Map<String, Object>>> refused = refuseIfAboutTheCaller(id, auth);
        if (refused != null) return refused;
        Set<LocalDate> fullMonths = parseMonths(req == null ? null : req.fullMonths);
        // read before the approval, while the raise is still open: it is the same working the approval itself uses
        CompensationRequest open = service.get(id);
        List<String> noRecord = open.getKind() == Kind.INCREMENT && open.getStatus() == Status.PENDING && !open.isConversion()
                ? arrearsService.plan(open.getEmployeeId(), open.getOldAnnualCtc(), open.getNewAnnualCtc(), open.getEffectiveFrom(),
                        LocalDate.now(), fullMonths).noRecordMonths()
                : List.of();
        CompensationRequest r = service.approve(id, auth.getName(), authz.primaryRole(auth), req != null ? req.note : null, fullMonths,
                LocalDate.now());
        List<CompensationRequest> arrears = service.arrearsBySource(List.of(r)).get(r.getId());
        List<String> skipped = fullMonths.stream().map(PayPeriodCalculator::payMonthLabel).toList();
        return ResponseEntity.ok(ApiResponse.ok(approvedMessage(arrears, noRecord, skipped), withContext(r, arrears, typesByCode())));
    }

    /** The months HR ticked as skipped, as cycle starts. A value that is not a date is refused, not ignored. */
    static Set<LocalDate> parseMonths(List<String> raw) {
        Set<LocalDate> out = new TreeSet<>();
        if (raw == null) return out;
        for (String s : raw) {
            try {
                out.add(LocalDate.parse(s == null ? "" : s.trim()));
            } catch (DateTimeParseException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "\"" + s + "\" is not a month. Choose the skipped months from the list on the approval dialog.");
            }
        }
        return out;
    }

    private Map<String, CompensationStructure.PayType> typesByCode() {
        Map<String, CompensationStructure.PayType> m = new LinkedHashMap<>();
        structure.all().forEach(t -> m.put(t.code(), t));
        return m;
    }

    /**
     * What the approver is told. Approving a back-dated raise also queues arrears for the months that were already paid: the one
     * consequence that is not obvious from the click, so the message says how much and for which pay month.
     */
    static String approvedMessage(List<CompensationRequest> arrears) {
        return approvedMessage(arrears, List.of());
    }

    /**
     * @param noRecordMonths the pay months the raise reaches that have no payroll to pay into: said too, because "Approved." alone
     *                       would let HR think those months were made up
     */
    static String approvedMessage(List<CompensationRequest> arrears, List<String> noRecordMonths) {
        return approvedMessage(arrears, noRecordMonths, List.of());
    }

    /**
     * @param skippedMonths the months HR chose as skipped: a whole month at the new pay was queued for each, and the message says so
     */
    static String approvedMessage(List<CompensationRequest> arrears, List<String> noRecordMonths, List<String> skippedMonths) {
        String nothing = noRecordMonths == null || noRecordMonths.isEmpty() ? ""
                : " Nothing was queued for " + joinMonths(noRecordMonths) + ": there is no payroll record for "
                        + (noRecordMonths.size() > 1 ? "them" : "it") + ".";
        String whole = skippedMonths == null || skippedMonths.isEmpty() ? ""
                : " A whole month at the new pay was included for " + joinMonths(skippedMonths) + ", whose salary was skipped.";
        if (arrears == null || arrears.isEmpty()) return "Approved." + whole + nothing;
        BigDecimal total = arrears.stream().map(CompensationRequest::getAmount).reduce(Money.zero(), Money::add);
        // Whether the pay month's run has already taken them is not said: this request still holds the rows it read before the run
        // took them, so it would sometimes say "queued" for arrears already in the run. "Will be paid with" is true either way.
        return "Approved. Arrears of ₹" + Money.inr(total) + " will be paid with "
                + PayPeriodCalculator.payMonthLabel(arrears.get(0).getEffectiveFrom()) + " pay." + whole + nothing;
    }

    /** "NOV 2025", "NOV 2025 and DEC 2025", "NOV 2025, DEC 2025 and JAN 2026". */
    static String joinMonths(List<String> months) {
        if (months.size() == 1) return months.get(0);
        return String.join(", ", months.subList(0, months.size() - 1)) + " and " + months.get(months.size() - 1);
    }

    // ── POST /{id}/reject    { "reason": "required" } ─────────────────────────
    @PostMapping("/{id}/reject")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reject(
            @PathVariable Long id, @RequestBody(required = false) ReviewRequest req, Authentication auth) {
        ResponseEntity<ApiResponse<Map<String, Object>>> refused = refuseIfAboutTheCaller(id, auth);
        if (refused != null) return refused;
        CompensationRequest r = service.reject(id, auth.getName(), authz.primaryRole(auth), req != null ? req.reason : null);
        return ResponseEntity.ok(ApiResponse.ok("Rejected.", withContext(r, null, typesByCode())));
    }

    /** Nobody decides a request about their own pay, whatever their role. */
    private ResponseEntity<ApiResponse<Map<String, Object>>> refuseIfAboutTheCaller(Long id, Authentication auth) {
        CompensationRequest r = service.get(id);
        if (authz.isSelf(auth, r.getEmployeeId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error("This request is about your own pay, so someone else has to decide it."));
        }
        return null;
    }

    /**
     * The request, plus what the reviewer needs to judge it that the request itself cannot say.
     *
     * <p>Every request: its pay type with the range and yearly limit the pay structure gives it. A request that is waiting under a
     * yearly limit also says where it would stand ("2nd of 2 in 2026-27"), so the reviewer does not have to count.
     *
     * <p>An open raise: the employee's CTC right now and whether it still matches the one the proposal was based on (if not, approving
     * is refused), and the arrears approving it would queue when it starts in a month that is already paid (the same working the
     * approval itself uses, so the figure HR sees is the figure that is queued): the difference for each month paid, the months with
     * no payroll that HR may mark as skipped (a whole month at the new pay each), and what is owed split by financial year, because
     * tax follows the year the money is received in.
     *
     * <p>An open payment: what that person has coming in that pay month in all, this request included.
     */
    private Map<String, Object> withContext(CompensationRequest r, List<CompensationRequest> arrears,
                                            Map<String, CompensationStructure.PayType> types) {
        Map<String, Object> view = CompensationRequestView.of(r, arrears, types);
        CompensationStructure.PayType type = types.get(CompensationStructure.codeOf(r));
        if (type != null && !r.isConversion()) {                    // a move to Full-Time has no range or yearly limit
            view.put("payTypeRange", CompensationStructure.rangeText(type));
            view.put("payTypeLimit", CompensationStructure.limitText(type));
            if (r.getStatus() == Status.PENDING && type.limited()) {
                // "this would be their 2nd annual increment of 2026-27 (limit 2)": the reviewer should not have to count
                view.put("financialYear", CompensationRequestService.financialYearOf(r.getEffectiveFrom()));
                view.put("yearlyLimit", type.maxPerYear());
                view.put("yearlyPosition", service.positionIfApproved(r));
            }
        }
        com.ofps.model.Employee employee = r.getKind() == Kind.INCREMENT
                ? employeeRepository.findByEmployeeId(r.getEmployeeId()).orElse(null) : null;
        if (employee != null && (r.getOldMonthlyGross() == null || r.getNewMonthlyGross() == null)) {
            // what the raise adds to one month, in Monthly Gross (what the pay runs on), not the CTC difference over twelve
            view.put("monthlyIncrease", Money.sub(CompensationResolver.raisedGross(employee, r.getNewAnnualCtc()),
                    CompensationResolver.raisedGross(employee, r.getOldAnnualCtc())));
        }
        if (r.getKind() == Kind.INCREMENT && r.getStatus() == Status.PENDING) {
            if (employee != null) {
                BigDecimal now = CompensationResolver.currentAnnualCtc(employee);
                view.put("currentAnnualCtc", Money.of(now));
                view.put("stale", now.compareTo(r.getOldAnnualCtc()) != 0);
            }
            if (r.isConversion()) return view;                          // it starts in an open month: no arrears to preview
            IncrementArrearsService.Plan plan = arrearsService.plan(
                    r.getEmployeeId(), r.getOldAnnualCtc(), r.getNewAnnualCtc(), r.getEffectiveFrom(), LocalDate.now());
            if (!plan.cycles().isEmpty() || !plan.noRecordMonths().isEmpty()) {
                Map<String, Object> preview = new LinkedHashMap<>();
                preview.put("total", plan.total());
                preview.put("payMonth", PayPeriodCalculator.payMonthLabel(plan.payInCycleStart()));
                preview.put("payFinancialYear", plan.payFinancialYear());
                preview.put("noRecordMonths", plan.noRecordMonths());
                // the months HR may mark as skipped, each worth a whole month at the new pay
                preview.put("wholeMonthAmount", arrearsService.wholeMonthAmount(employee, r.getNewAnnualCtc(),
                        plan.noRecordCycles().isEmpty() ? null : plan.noRecordCycles().get(0)));
                preview.put("noRecordCycles", plan.noRecordCycles().stream().map(c -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("cycleStart", c);
                    m.put("payMonth", PayPeriodCalculator.payMonthLabel(c));
                    m.put("financialYear", CompensationRequestService.financialYearOf(c));
                    return m;
                }).toList());
                preview.put("cycles", plan.cycles().stream().map(c -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("payMonth", c.payMonth());
                    m.put("financialYear", CompensationRequestService.financialYearOf(c.cycleStart()));
                    m.put("earned", c.earned());
                    m.put("arrears", c.arrears());
                    m.put("skipped", c.skipped());
                    m.put("paidAt", c.paidAt());
                    return m;
                }).toList());
                // what is owed split by the financial year of the month it is for; earlier years are the ones that can qualify for relief
                preview.put("byFinancialYear", plan.byFinancialYear().entrySet().stream().map(en -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("financialYear", en.getKey());
                    m.put("amount", en.getValue());
                    m.put("earlierYear", en.getKey().compareTo(plan.payFinancialYear()) < 0);
                    return m;
                }).toList());
                preview.put("earlierYearAmount", plan.earlierYearAmount());
                view.put("arrearsPreview", preview);
            }
        } else if (r.getKind().isAdjustment() && r.getStatus() == Status.PENDING) {
            BigDecimal monthTotal = requests.committedAdjustmentsFor(r.getEmployeeId(), r.getEffectiveFrom()).stream()
                    .map(CompensationRequest::getAmount).reduce(Money.zero(), Money::add);
            view.put("monthTotal", Money.of(monthTotal));
        }
        return view;
    }
}
