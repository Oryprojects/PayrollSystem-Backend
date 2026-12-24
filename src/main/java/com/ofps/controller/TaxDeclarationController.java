package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.dto.TaxCalculationResult;
import com.ofps.model.Employee;
import com.ofps.model.TaxDeclaration;
import com.ofps.model.TaxRegimeHistory;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.service.AuditLogService;
import com.ofps.service.TaxCalculationService;
import com.ofps.service.TaxRegimeChangeRequestService;
import com.ofps.service.TaxRegimeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/tax-declaration")
public class TaxDeclarationController {

    @Autowired private TaxDeclarationRepository taxRepo;
    @Autowired private EmployeeRepository empRepo;
    @Autowired private TaxCalculationService taxService;
    @Autowired private com.ofps.service.PayrollService payrollService;
    @Autowired private TaxRegimeService taxRegimeService;
    @Autowired private TaxRegimeChangeRequestService regimeRequests;
    @Autowired private AuditLogService auditLogService;
    @Autowired private com.ofps.service.InvestmentProofService investmentProofService;
    @Autowired(required = false) private com.ofps.service.EmployeePayNews payNews;
    @Autowired private com.ofps.security.AuthorizationService authz;

    // ── GET /api/tax-declaration/{employeeId}?fy=2025-26 ─────────────────────
    @GetMapping("/{employeeId}")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<?> getDeclaration(
            @PathVariable String employeeId,
            @RequestParam(name = "fy", required = false) String fy) {

        String financialYear = resolveFinancialYear(fy);
        Optional<TaxDeclaration> decl =
                taxRepo.findByEmployeeIdAndFinancialYear(employeeId, financialYear);

        if (decl.isPresent()) {
            return ResponseEntity.ok(shownWithCurrentRegime(decl.get()));
        }

        // Return a fresh default declaration so the UI always has a record to display
        TaxDeclaration blank = new TaxDeclaration();
        blank.setEmployeeId(employeeId);
        blank.setFinancialYear(financialYear);
        blank.setRegime(resolveEmployeeRegime(employeeId));
        return ResponseEntity.ok(blank);
    }

    // ── PUT /api/tax-declaration/{employeeId} ─────────────────────────────────
    @PutMapping("/{employeeId}")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId)")
    public ResponseEntity<?> saveDeclaration(
            @PathVariable String employeeId,
            @RequestBody TaxDeclaration incoming) {

        String fy = incoming.getFinancialYear() != null
                ? incoming.getFinancialYear()
                : resolveFinancialYear(null);

        TaxDeclaration decl = taxRepo
                .findByEmployeeIdAndFinancialYear(employeeId, fy)
                .orElse(new TaxDeclaration());

        // ── Regime guardrail: self-service regime changes are not accepted
        // here — a switch goes through a request that HR approves (or HR/Admin's
        // direct override below), at any time of the year, and is stamped in the
        // regime history. Deduction amounts (80C etc.) stay employee-editable any
        // time; only an actual regime switch is blocked on this path.
        String currentRegime = resolveEmployeeRegime(employeeId);
        String requestedRegime;
        if (incoming.getRegime() == null || incoming.getRegime().isBlank()) {
            requestedRegime = currentRegime;
        } else {
            try {
                requestedRegime = TaxRegimeService.normalize(incoming.getRegime());
            } catch (IllegalArgumentException e) {
                return ResponseEntity.badRequest().body(Map.of("message", "regime must be OLD_REGIME or NEW_REGIME"));
            }
        }
        boolean regimeChanging = !requestedRegime.equals(currentRegime);
        if (regimeChanging) {
            // Say which regime the employee is on and which one this save used: they never typed a regime (the page shows
            // it read-only), so a page opened before HR's change, or a stale copy, must not read as "you asked for a switch".
            return ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT).body(Map.of(
                "message", "Your tax regime is currently the " + regimeWord(currentRegime) + " Regime, and only HR can change it. "
                    + "This save used the " + regimeWord(requestedRegime) + " Regime, so nothing was saved. "
                    + "Refresh this page to see your current regime. To switch, use \"Request a regime change\" on this page at any time; "
                    + "it applies from your next payroll run once HR approves."));
        }

        // An amount above its section's limit (or a negative one) is refused, not trimmed: the employee is told which box and what the
        // limit is, and nothing is saved. (The tax engine still counts at most the limit, as a safety net for older rows.)
        Map<String, String> amountErrors = validateAmounts(employeeId, currentRegime, incoming);
        if (!amountErrors.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                "message", String.join(" ", amountErrors.values()) + " Nothing was saved.",
                "errors", amountErrors));
        }

        decl.setEmployeeId(employeeId);
        decl.setFinancialYear(fy);
        decl.setRegime(requestedRegime);
        // QA bug found 2026-08-21: Money.nz() only null-coalesces/rescales — it never
        // floors a negative value, and the only floor was a client-side HTML min={0} on
        // the input, trivially bypassed via a direct API call. A negative declared amount
        // flows straight into TaxCalculationService's deduction totals uncapped-below,
        // corrupting the computed preview/TDS with garbage input.
        decl.setSection80c(nonNegative(incoming.getSection80c()));
        decl.setSection80d(nonNegative(incoming.getSection80d()));
        decl.setHraRentPaid(nonNegative(incoming.getHraRentPaid()));
        decl.setIsMetroCity(Boolean.TRUE.equals(incoming.getIsMetroCity()));
        decl.setNps80ccd(nonNegative(incoming.getNps80ccd()));
        decl.setHomeLoanInterest24b(nonNegative(incoming.getHomeLoanInterest24b()));
        decl.setSection80e(nonNegative(incoming.getSection80e()));
        decl.setOtherDeductions(nonNegative(incoming.getOtherDeductions()));
        decl.setEmployerNps80ccd2(nonNegative(incoming.getEmployerNps80ccd2()));

        // The employee record is not touched here: payroll reads the regime from it, and it changes only through
        // TaxRegimeService.switchRegime (history, timestamp, payroll recompute). Writing it from a declaration save
        // would also quietly turn a legacy "Old" into NEW_REGIME with no history entry.

        // Stamp every confirmed save. @PreUpdate only fires when Hibernate sees a changed column,
        // so re-saving identical values used to leave "Last saved" on the old time even though
        // the save succeeded (BUG-006). This runs only after validation passed, just before the
        // write; a failed request never reaches it, so the stamp still moves only on a real save.
        decl.setUpdatedAt(java.time.LocalDateTime.now());
        TaxDeclaration saved = taxRepo.save(decl);
        return ResponseEntity.ok(saved);
    }

    // ── PUT /api/tax-declaration/{employeeId}/regime-override ─────────────────
    // HR/Admin direct switch, at any time of the year and in any financial year.
    // A reason is required; the switch is stamped in the regime history and
    // recorded in the audit log. Employee self-service cannot change the regime
    // (see saveDeclaration above) — it goes through a request that HR approves,
    // or through this endpoint.
    @PutMapping("/{employeeId}/regime-override")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<?> overrideRegime(
            @PathVariable String employeeId,
            @RequestBody Map<String, String> body,
            Authentication auth) {

        String regime = body.getOrDefault("regime", "").trim().toUpperCase();
        String reason = body.getOrDefault("reason", "").trim();
        if (!"OLD_REGIME".equals(regime) && !"NEW_REGIME".equals(regime)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "regime must be OLD_REGIME or NEW_REGIME"));
        }
        if (reason.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "reason is required for a regime override"));
        }
        if (reason.length() > com.ofps.service.TaxRegimeChangeRequestService.MAX_NOTE_LENGTH) {
            return ResponseEntity.badRequest().body(Map.of("message", "The reason must be "
                    + com.ofps.service.TaxRegimeChangeRequestService.MAX_NOTE_LENGTH + " characters or fewer (it is " + reason.length() + ")."));
        }
        if (empRepo.findByEmployeeId(employeeId).isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        String previousRegime = resolveEmployeeRegime(employeeId);
        String actor = auth != null ? auth.getName() : "system";
        TaxRegimeHistory change = taxRegimeService.switchRegime(employeeId, regime, actor,
                TaxRegimeHistory.SOURCE_HR_OVERRIDE, reason, null, null,
                LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        if (change == null) {
            return ResponseEntity.badRequest().body(Map.of("message",
                    "The employee is already on the " + regimeWord(regime) + " Regime — pick the other regime to switch."));
        }

        auditLogService.log(actor, "TAX_REGIME_OVERRIDDEN", "EMPLOYEE",
                employeeId + ": regime override " + previousRegime + " → " + regime + ". Reason: " + reason);

        return ResponseEntity.ok(Map.of(
                "employeeId", employeeId,
                "regime", regime,
                "changedAt", change.getChangedAt(),
                "message", "Tax regime changed to the " + regimeWord(regime)
                        + " Regime. It applies from the next payroll run; a run that is already computed but not yet approved"
                        + " has been recomputed on it. Months already paid are not changed."));
    }

    // ── POST /api/tax-declaration/calculate — live preview without saving ─────
    @PostMapping("/calculate")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<?> calculate(
            @RequestBody Map<String, Object> body,
            Authentication authentication) {

        String employeeId = (String) body.get("employeeId");
        String regime     = (String) body.getOrDefault("regime", "NEW_REGIME");
        double annualGross = toDouble(body.get("annualGross"));

        // QA bug found 2026-08-21 (Employee Tax Declaration sub-area): unlike every other
        // endpoint in this controller, this live-preview endpoint only required
        // isAuthenticated() — any logged-in employee could POST an arbitrary employeeId
        // (these are sequential, e.g. EMP-2024-001, so trivially enumerable) and get that
        // other employee's exact annual gross salary + TDS breakdown back in the response.
        // Same isSelf-or-HR/ADMIN gate as getDeclaration()/regimeStatus() above.
        if (employeeId != null && !employeeId.isBlank()
                && !authz.isSelf(authentication, employeeId)
                && !authz.hasAnyRole(authentication, "HR", "ADMIN")) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "You can only preview your own tax calculation."));
        }

        // Pull declaration fields from the request body for live preview
        TaxDeclaration d = new TaxDeclaration();
        d.setRegime(regime);
        d.setSection80c(money(body.get("section80c")));
        d.setSection80d(money(body.get("section80d")));
        d.setHraRentPaid(money(body.get("hraRentPaid")));
        d.setIsMetroCity(Boolean.TRUE.equals(body.get("isMetroCity")));
        d.setNps80ccd(money(body.get("nps80ccd")));
        d.setHomeLoanInterest24b(money(body.get("homeLoanInterest24b")));
        d.setSection80e(money(body.get("section80e")));
        d.setOtherDeductions(money(body.get("otherDeductions")));
        d.setEmployerNps80ccd2(money(body.get("employerNps80ccd2")));

        // Derive basic and HRA from employee's configured salary (40% and 20%)
        double annualBasic = annualGross * 0.40;
        double annualHRA   = annualGross * 0.20;

        // Override with actual employee data if available
        if (employeeId != null) {
            Optional<Employee> emp = empRepo.findByEmployeeId(employeeId);
            if (emp.isPresent() && emp.get().getSalary() != null) {
                // the gross of the latest payslip, so a raise not yet paid is not given away by the projection (2026-12-10)
                double monthly = com.ofps.common.Money.dbl(payNews != null ? payNews.monthlyGrossShown(emp.get()) : emp.get().getSalary());
                annualGross  = monthly * 12;
                annualBasic  = annualGross * 0.40;
                annualHRA    = annualGross * 0.20;
            }
        }

        TaxCalculationResult result =
                taxService.calculate(annualGross, regime, d, annualBasic, annualHRA);
        return ResponseEntity.ok(result);
    }

    // ── GET /api/tax-declaration/{employeeId}/regime-status ───────────────────
    // Drives the employee's read-only view and the HR/Admin profile: which regime
    // applies, the timestamped history of every switch (newest first - the first
    // entry is "since when" for the current regime), and the employee's undecided
    // request if they have one. The regime is not tied to a financial year, so
    // there is no per-year lock or window here.
    @GetMapping("/{employeeId}/regime-status")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<Map<String, Object>> regimeStatus(@PathVariable String employeeId, Authentication authentication) {
        String regime = resolveEmployeeRegime(employeeId);

        // HR's reason for a direct switch is an internal note: the employee sees when and by whom, not that text.
        // (On an approved request the reason is the employee's own and the note was addressed to them.)
        boolean hrView = authz.hasAnyRole(authentication, "HR", "ADMIN");
        List<Map<String, Object>> history = new ArrayList<>();
        for (TaxRegimeHistory h : taxRegimeService.history(employeeId)) {
            boolean internal = !hrView && TaxRegimeHistory.SOURCE_HR_OVERRIDE.equals(h.getSource());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.getId());
            m.put("fromRegime", h.getFromRegime());
            m.put("toRegime", h.getToRegime());
            m.put("changedAt", h.getChangedAt());
            m.put("changedBy", h.getChangedBy());
            m.put("source", h.getSource());
            m.put("reason", internal ? null : h.getReason());
            m.put("note", internal ? null : h.getNote());
            history.add(m);
        }

        Map<String, Object> pending = regimeRequests.pendingFor(employeeId).map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("requestedRegime", r.getRequestedRegime());
            m.put("createdAt", r.getCreatedAt());
            return m;
        }).orElse(null);

        Map<String, Object> resp = new HashMap<>();
        resp.put("regime", regime);
        resp.put("isDefault", !"OLD_REGIME".equals(regime));
        resp.put("history", history);
        resp.put("pendingRequest", pending);
        resp.put("message", "Your tax regime is the " + regimeWord(regime) + " Regime. To switch, send HR a request at any "
                + "time — once approved it applies from your next payroll run; months already paid are not changed.");
        return ResponseEntity.ok(resp);
    }

    // ── GET /api/tax-declaration/{employeeId}/limits ──────────────────────────
    // The most each box accepts, for the screen to show and check as the employee types - the very ceilings the save enforces
    // (ceilingFor), so the two cannot differ. A null means "no ceiling" (no pay on record to measure against). "salaryBased" names the
    // boxes whose ceiling is the employee's own salary rather than a tax limit: MONTHLY (rent) or YEARLY (80E, other deductions).
    @GetMapping("/{employeeId}/limits")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<Map<String, Object>> limits(@PathVariable String employeeId) {
        Map<String, Object> limits = new LinkedHashMap<>();
        Map<String, String> salaryBased = new LinkedHashMap<>();
        for (String box : CEILING_BOXES) {
            Ceiling c = ceilingFor(employeeId, box);
            limits.put(box, c == null ? null : c.max().doubleValue());
            if (c != null && !"LIMIT".equals(c.basis())) salaryBased.put(box, c.basis());
        }
        return ResponseEntity.ok(Map.of("limits", limits, "salaryBased", salaryBased,
                "employerNpsPctOfBasic", (int) Math.round(TaxCalculationService.EMPLOYER_NPS_SHARE_OF_BASIC * 100)));
    }

    // ── GET /api/tax-declaration/{employeeId}/investment-proofs?fy=2025-26 ────
    // Read-only visibility for HR/Admin into the proofs the employee attached to
    // this declaration. TaxDeclarationController has no verification workflow to
    // hook into today, so this is view-only — see InvestmentProofController for
    // the employee-owned upload/download/delete endpoints.
    @GetMapping("/{employeeId}/investment-proofs")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<?> getInvestmentProofs(
            @PathVariable String employeeId,
            @RequestParam(name = "fy", required = false) String fy) {
        String financialYear = resolveFinancialYear(fy);
        return ResponseEntity.ok(investmentProofService.listForHr(employeeId, financialYear).stream()
                .map(d -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("id", d.getId());
                    m.put("financialYear", d.getFinancialYear());
                    m.put("section", d.getSection());
                    m.put("originalFilename", d.getOriginalFilename());
                    m.put("contentType", d.getContentType());
                    m.put("fileSizeBytes", d.getFileSizeBytes());
                    m.put("status", d.getStatus());
                    m.put("createdAt", d.getCreatedAt());
                    return m;
                }).toList());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String regimeWord(String regime) {
        return "OLD_REGIME".equals(regime) ? "Old" : "New";
    }

    private String resolveFinancialYear(String fy) {
        if (fy != null && !fy.isBlank()) return fy;
        int month = LocalDate.now().getMonthValue();
        int year  = LocalDate.now().getYear();
        if (month >= 4) {
            return year + "-" + String.valueOf(year + 1).substring(2);
        }
        return (year - 1) + "-" + String.valueOf(year).substring(2);
    }

    /**
     * The regime payroll applies for the employee, always {@code OLD_REGIME} or {@code NEW_REGIME}: a value typed on the
     * employee form such as "Old" is taxed as New, so it is shown and compared as New (the same rule as the pay run).
     */
    private String resolveEmployeeRegime(String employeeId) {
        return empRepo.findByEmployeeId(employeeId)
                .map(e -> TaxRegimeService.effectiveRegime(e.getTaxRegime()))
                .orElse(TaxRegimeService.NEW_REGIME);
    }

    /**
     * The declaration as the screen should show it. The regime stored on a declaration is only what was in force when it
     * was last saved - HR may have switched the employee since (and before regime changes were stamped, nothing updated
     * it) - so for the financial year in progress it is shown under the regime the employee is on today. A copy is
     * returned, nothing is written; an earlier year keeps what was filed then.
     */
    private TaxDeclaration shownWithCurrentRegime(TaxDeclaration stored) {
        if (!resolveFinancialYear(null).equals(stored.getFinancialYear())) return stored;
        String current = resolveEmployeeRegime(stored.getEmployeeId());
        if (current.equals(stored.getRegime())) return stored;
        TaxDeclaration copy = new TaxDeclaration();
        org.springframework.beans.BeanUtils.copyProperties(stored, copy);
        copy.setRegime(current);
        return copy;
    }

    /**
     * What the tax will count as employer NPS for this employee: the engine's share of the basic salary the pay run works out for
     * them. Whole rupees rounded down; null when they have no pay on record (nothing to take a share of - the engine still caps it).
     */
    private Double employerNpsLimit(String employeeId) {
        return empRepo.findByEmployeeId(employeeId)
                .map(payrollService::annualBasicFor)
                .map(taxService::employerNpsLimit)
                .orElse(null);
    }

    /** The monthly gross the pay run works from for this employee, or null when there is no pay on record. */
    private BigDecimal monthlyGross(String employeeId) {
        return empRepo.findByEmployeeId(employeeId)
                .map(payrollService::monthlyGrossFor)
                .filter(g -> g.signum() > 0)
                .orElse(null);
    }

    /**
     * The most a box accepts: {@code max}, and what that figure is - a tax LIMIT, or (for the boxes the law gives no ceiling)
     * the employee's own MONTHLY or YEARLY salary, above which an amount cannot be right.
     */
    private record Ceiling(BigDecimal max, String basis) {
        static Ceiling limit(Double max) {
            return max == null ? null : new Ceiling(BigDecimal.valueOf(max), "LIMIT");
        }
        static Ceiling salary(BigDecimal gross, String basis) {
            return gross == null ? null : new Ceiling(gross, basis);
        }
        /** The lower of two ceilings (the first when they are equal); either may be null. */
        static Ceiling stricter(Ceiling a, Ceiling b) {
            if (a == null) return b;
            if (b == null) return a;
            return b.max().compareTo(a.max()) < 0 ? b : a;
        }
        /** Said after the box's name when an amount is above this ceiling. */
        String exceededBy(BigDecimal entered) {
            String shown = rupees(max);
            return switch (basis) {
                case "MONTHLY" -> "cannot be more than your monthly salary of " + shown + " - you entered " + rupees(entered)
                        + ". Enter one month's rent.";
                case "YEARLY" -> "cannot be more than your yearly salary of " + shown + " - you entered " + rupees(entered) + ".";
                default -> "can be at most " + shown + " - you entered " + rupees(entered) + ".";
            };
        }
    }

    /** Every box that has a ceiling, in page order. */
    private static final List<String> CEILING_BOXES = List.of("section80c", "section80d", "hraRentPaid", "nps80ccd",
            "homeLoanInterest24b", "section80e", "otherDeductions", "employerNps80ccd2");

    /**
     * The ceiling for a box, or null for none. 80C, 80D, NPS 80CCD(1B), 24(b) and employer NPS are tax limits. Rent, 80E and "other
     * deductions" have no limit in the law, so an amount is held to the employee's own salary instead - rent to one month's (it is
     * a monthly box; a year's rent typed into it is the usual slip), the other two to a year's - which stops a typo, never a real
     * claim. 80E is also held to the cap the admin sets for it in the tax configuration, if there is one, whichever is lower.
     */
    private Ceiling ceilingFor(String employeeId, String box) {
        return switch (box) {
            case "section80c" -> Ceiling.limit(taxService.declarationLimit("80C"));
            case "section80d" -> Ceiling.limit(taxService.declarationLimit("80D"));
            case "nps80ccd" -> Ceiling.limit(taxService.declarationLimit("80CCD1B"));
            case "homeLoanInterest24b" -> Ceiling.limit(taxService.declarationLimit("24B"));
            case "employerNps80ccd2" -> Ceiling.limit(employerNpsLimit(employeeId));
            case "hraRentPaid" -> Ceiling.salary(monthlyGross(employeeId), "MONTHLY");
            case "otherDeductions" -> Ceiling.salary(yearlyGross(employeeId), "YEARLY");
            case "section80e" -> Ceiling.stricter(Ceiling.limit(taxService.declarationLimit("80E")),
                    Ceiling.salary(yearlyGross(employeeId), "YEARLY"));
            default -> null;
        };
    }

    private BigDecimal yearlyGross(String employeeId) {
        BigDecimal monthly = monthlyGross(employeeId);
        return monthly == null ? null : monthly.multiply(BigDecimal.valueOf(12));
    }

    /**
     * The boxes that apply under the regime the employee is on, checked as the screen checks them: not negative, and not above the
     * box's ceiling. A box that does not apply to the regime (the Old regime's 80C under the New, or the other way round) is not
     * checked - the tax ignores it and the screen does not show it. One entry per offending box, keyed by the form field, each a
     * sentence saying which box, what the most is and what was entered.
     */
    private Map<String, String> validateAmounts(String employeeId, String regime, TaxDeclaration in) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (TaxRegimeService.OLD_REGIME.equals(regime)) {
            checkAmount(errors, employeeId, "section80c", "Section 80C", in.getSection80c());
            checkAmount(errors, employeeId, "section80d", "Section 80D (health insurance)", in.getSection80d());
            checkAmount(errors, employeeId, "hraRentPaid", "Monthly rent paid", in.getHraRentPaid());
            checkAmount(errors, employeeId, "nps80ccd", "NPS - Section 80CCD(1B)", in.getNps80ccd());
            checkAmount(errors, employeeId, "homeLoanInterest24b", "Home loan interest - 24(b)", in.getHomeLoanInterest24b());
            checkAmount(errors, employeeId, "section80e", "Education loan interest - 80E", in.getSection80e());
            checkAmount(errors, employeeId, "otherDeductions", "Other deductions", in.getOtherDeductions());
        } else {
            checkAmount(errors, employeeId, "employerNps80ccd2", "Employer NPS contribution - 80CCD(2)", in.getEmployerNps80ccd2());
        }
        return errors;
    }

    /** An amount in a sentence: the rupee sign, Indian grouping, and a minus in front of it when negative ("-\u20b95,000"). */
    private static String rupees(BigDecimal amount) {
        return (amount.signum() < 0 ? "-" : "") + "\u20b9" + Money.inr(amount.abs());
    }

    /** The ceiling is looked up only for an amount above zero - a blank, zero or negative box needs none. */
    private void checkAmount(Map<String, String> errors, String employeeId, String field, String label, BigDecimal amount) {
        if (amount == null) return;
        if (amount.signum() < 0) {
            errors.put(field, label + ": Investment amount cannot be negative - you entered " + rupees(amount) + ".");
            return;
        }
        if (amount.signum() == 0) return;
        Ceiling ceiling = ceilingFor(employeeId, field);
        if (ceiling != null && amount.compareTo(ceiling.max()) > 0) {
            errors.put(field, label + " " + ceiling.exceededBy(amount));
        }
    }

    private double toDouble(Object o) {
        if (o == null) return 0.0;
        if (o instanceof Number) return ((Number) o).doubleValue();
        try { return Double.parseDouble(o.toString()); } catch (Exception e) { return 0.0; }
    }

    /** Parse a request-body value into a scale-2 money BigDecimal (null/garbage → 0.00). */
    private BigDecimal money(Object o) {
        return Money.of(BigDecimal.valueOf(toDouble(o)));
    }

    /** Money.nz(), floored at zero — a declared deduction can never be negative. */
    private BigDecimal nonNegative(BigDecimal v) {
        BigDecimal n = Money.nz(v);
        return n.signum() < 0 ? Money.zero() : n;
    }
}
