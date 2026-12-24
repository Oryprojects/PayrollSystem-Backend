package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.IncomeTaxConfig;
import com.ofps.model.IncomeTaxSlab;
import com.ofps.service.IncomeTaxConfigService;
import com.ofps.service.PtSlabService;
import com.ofps.service.TaxAuditService;
import com.ofps.service.TaxYearLockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Taxes feature's API — every statutory rate an admin may need to change when a new
 * Finance Act lands, in one place.
 *
 * <p>Reads are open to any authenticated user (the page is reference material for
 * everyone); writes are ADMIN-only. Rejected edits come back as 422 with a message naming
 * the offending slab, and nothing is written — see {@link IncomeTaxConfigService} for the
 * validate-before-write contract that makes QA bug TAX-003 impossible.
 */
@RestController
@RequestMapping("/api/v1/taxes")
public class TaxConfigController {

    @Autowired private IncomeTaxConfigService incomeTax;
    @Autowired private PtSlabService ptSlabService;
    @Autowired private TaxYearLockService yearLock;
    @Autowired private TaxAuditService taxAudit;
    @Autowired private com.ofps.repository.CompanySettingsRepository companySettingsRepo;
    @Autowired private com.ofps.service.NetPayExplainerService netPayExplainer;

    private String fyOrDefault(String fy) {
        return (fy == null || fy.isBlank())
                ? IncomeTaxConfigService.financialYearOf(LocalDate.now())
                : fy.trim();
    }

    /**
     * Whether this year has already been paid, and the detail of what was paid.
     *
     * <p>Note this is {@code locked}, not {@code editable} — a paid year is still editable,
     * it just requires the caller to confirm first (see
     * {@link TaxYearLockService#assertEditable}). An earlier build sent {@code editable} and
     * the UI hid every Edit button when it was false, which made the whole feature read-only
     * the moment any payroll had run. The field says what is true — this year has been paid —
     * and leaves the UI to warn rather than forbid.
     */
    private void putEditability(Map<String, Object> out, String fy) {
        String reason = yearLock.lockReason(fy);
        out.put("locked", reason != null);
        out.put("lockReason", reason);
    }

    // ── GET /api/v1/taxes/salary-structure-policy ────────────────────────────
    // What the salary structure shows beside the CTC (employer PF and the health insurance, both on top of it), from Settings,
    // so the Add / Edit Employee forms and the raise dialogs show the same figures as the server works out.
    @GetMapping("/salary-structure-policy")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> salaryStructurePolicy() {
        com.ofps.common.SalaryStructure.Policy p = com.ofps.common.SalaryStructure.policy();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("pfCeiling", p.pfCeiling());
        out.put("pfForInterns", p.pfForInterns());
        out.put("healthInsuranceMonthly", com.ofps.common.SalaryStructure.HEALTH_INSURANCE_MONTHLY);
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    // ── GET /api/v1/taxes/overview ───────────────────────────────────────────
    // Everything the Taxes landing needs in one call: the four taxes with their
    // headline figure, so the page can show them side by side without four round trips.
    @GetMapping("/overview")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> overview(
            @RequestParam(required = false) String financialYear) {
        String fy = fyOrDefault(financialYear);
        // Resolved through effectiveYear so every headline matches what payroll actually
        // applies for this year, inherited or not.
        String itEff = incomeTax.effectiveYear(fy);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("financialYear", fy);
        out.put("availableYears", incomeTax.availableYears());
        out.put("defaultRegime", incomeTax.defaultRegime(itEff));
        putEditability(out, fy);

        Map<String, Object> it = new LinkedHashMap<>();
        it.put("effectiveYear", itEff);
        it.put("inherited", !itEff.equals(fy));
        it.put("newSlabCount", incomeTax.getSlabs(IncomeTaxConfigService.NEW_REGIME, itEff).size());
        it.put("oldSlabCount", incomeTax.getSlabs(IncomeTaxConfigService.OLD_REGIME, itEff).size());
        it.put("newConfig", incomeTax.getConfig(IncomeTaxConfigService.NEW_REGIME, itEff));
        it.put("oldConfig", incomeTax.getConfig(IncomeTaxConfigService.OLD_REGIME, itEff));
        it.put("topRatePercent", incomeTax.getSlabs(IncomeTaxConfigService.NEW_REGIME, itEff).stream()
                .map(com.ofps.model.IncomeTaxSlab::getRatePercent)
                .filter(java.util.Objects::nonNull)
                .max(java.math.BigDecimal::compareTo).orElse(null));
        out.put("incomeTax", it);

        // Professional tax. effectiveYear is sent because it may differ from the selected
        // year: a year with no ladder of its own inherits the last configured one, and the
        // page has to say so rather than presenting inherited rates as this year's.
        Map<String, Object> pt = new LinkedHashMap<>();
        pt.put("state", "Andhra Pradesh");
        pt.put("slabs", ptSlabService.getActiveSlabs(fy));
        pt.put("effectiveYear", ptSlabService.effectiveYear(fy));
        out.put("professionalTax", pt);

        // PF and ESI are company-policy backed
        var settings = companySettingsRepo.findFirstByOrderByIdDesc().orElse(null);
        boolean esiEnabled = settings != null && Boolean.TRUE.equals(settings.getEsiEnabled());
        out.put("providentFund", Map.of(
                "employeeRatePct", 12,
                "monthlyCap", 1800,
                "basisNote", "12% of Basic, capped at the ₹15,000 statutory wage ceiling"));
        out.put("esi", Map.of(
                "enabled", esiEnabled,
                "employeeRatePct", 0.75,
                "employerRatePct", 3.25,
                "eligibilityGross", 21000,
                // The distinction that matters: the rates are real, the deduction is off by
                // policy. A rate of zero and a disabled deduction are different things.
                "note", esiEnabled
                        ? "ESI is deducted per the rates below."
                        : "Not deducted — disabled by company policy. Payslips show ESI ₹0.00."));

        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    // ── GET /api/v1/taxes/net-pay-example ────────────────────────────────────
    // Worked example for Settings > Statutory > "How net pay is calculated": runs the real payroll
    // engine for a hypothetical employee (nothing is read from or written to any real record).
    @GetMapping("/net-pay-example")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> netPayExample(
            @RequestParam(defaultValue = "50000") java.math.BigDecimal monthlyGross,
            @RequestParam(defaultValue = "FULL_TIME") String employmentType,
            @RequestParam(defaultValue = "false") boolean probation,
            @RequestParam(defaultValue = "0") java.math.BigDecimal lopDays) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(netPayExplainer.explain(
                    monthlyGross, "INTERN".equalsIgnoreCase(employmentType), probation, lopDays, LocalDate.now())));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    // ── GET /api/v1/taxes/income-tax ─────────────────────────────────────────
    @GetMapping("/income-tax")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> incomeTaxDetail(
            @RequestParam(defaultValue = "NEW") String regime,
            @RequestParam(required = false) String financialYear) {
        String fy = fyOrDefault(financialYear);
        // Show what is actually IN FORCE, not what happens to be stored under this exact
        // year. A year with no ladder of its own inherits the last configured one — that is
        // what the payroll engine computes from (IncomeTaxConfigService.effectiveYear), so
        // showing an empty table here would put the page and the engine at odds again.
        String eff = incomeTax.effectiveYear(fy);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("regime", IncomeTaxConfigService.normaliseRegime(regime));
        out.put("financialYear", fy);
        out.put("effectiveYear", eff);
        out.put("inherited", !eff.equals(fy));
        out.put("slabs", incomeTax.getSlabs(regime, eff));
        out.put("config", incomeTax.getConfig(regime, eff));
        out.put("defaultRegime", incomeTax.defaultRegime(eff));
        putEditability(out, fy);
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    // ── PUT /api/v1/taxes/income-tax/slabs ───────────────────────────────────
    @PutMapping("/income-tax/slabs")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> replaceSlabs(
            @RequestParam(defaultValue = "NEW") String regime,
            @RequestParam(required = false) String financialYear,
            @RequestParam(defaultValue = "false") boolean acknowledgePaidYear,
            @RequestBody List<IncomeTaxSlab> slabs,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            List<IncomeTaxSlab> saved =
                    incomeTax.replaceSlabs(regime, fyOrDefault(financialYear), slabs, actor, acknowledgePaidYear);
            return ResponseEntity.ok(ApiResponse.ok("Tax slabs updated", saved));
        } catch (ResponseStatusException e) {
            // Pass the 422 and its specific message through — the UI needs to say WHICH
            // slab is wrong. Nothing was written; validation runs before the delete.
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to update slabs: " + e.getMessage()));
        }
    }

    // ── PUT /api/v1/taxes/income-tax/config ──────────────────────────────────
    @PutMapping("/income-tax/config")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> saveConfig(
            @RequestParam(defaultValue = "NEW") String regime,
            @RequestParam(required = false) String financialYear,
            @RequestParam(defaultValue = "false") boolean acknowledgePaidYear,
            @RequestBody IncomeTaxConfig config,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            IncomeTaxConfig saved =
                    incomeTax.saveConfig(regime, fyOrDefault(financialYear), config, actor, acknowledgePaidYear);
            return ResponseEntity.ok(ApiResponse.ok("Tax rules updated", saved));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to update tax rules: " + e.getMessage()));
        }
    }

    // ── GET/PUT /api/v1/taxes/deductions ─────────────────────────────────────
    // Old-Regime deduction limits. These were Java literals inside TaxCalculationService
    // AND a second hardcoded copy in the Taxes page; they are Finance Act figures the
    // engine applies, so they belong here with the rest of the editable rates.
    @GetMapping("/deductions")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> deductions(
            @RequestParam(required = false) String financialYear) {
        String fy = fyOrDefault(financialYear);
        String eff = incomeTax.effectiveDeductionYear(fy);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("financialYear", fy);
        out.put("effectiveYear", eff);
        out.put("inherited", !eff.equals(fy));
        out.put("deductions", incomeTax.getDeductions(fy));
        putEditability(out, fy);
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PutMapping("/deductions")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> replaceDeductions(
            @RequestParam(required = false) String financialYear,
            @RequestParam(defaultValue = "false") boolean acknowledgePaidYear,
            @RequestBody List<com.ofps.model.IncomeTaxDeduction> deductions,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            var saved = incomeTax.replaceDeductions(
                    fyOrDefault(financialYear), deductions, actor, acknowledgePaidYear);
            return ResponseEntity.ok(ApiResponse.ok("Deduction limits updated", saved));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to update deduction limits: " + e.getMessage()));
        }
    }

    // ── GET/PUT /api/v1/taxes/professional-tax ───────────────────────────────
    // PT already had endpoints under /api/settings/pt-slabs, which stay for existing
    // callers. These exist so the Taxes page talks to one API with one envelope and one
    // error shape for all four taxes — the settings pair returns bare bodies and reports
    // rejections under an "error" key instead of ApiResponse's "message".
    @GetMapping("/professional-tax")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> professionalTax(
            @RequestParam(required = false) String financialYear) {
        String fy = fyOrDefault(financialYear);
        String eff = ptSlabService.effectiveYear(fy);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", "Andhra Pradesh");
        out.put("financialYear", fy);
        out.put("effectiveYear", eff);
        out.put("inherited", !eff.equals(fy));
        out.put("slabs", ptSlabService.getActiveSlabs(fy));
        out.put("availableYears", ptSlabService.availableYears());
        putEditability(out, fy);
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PutMapping("/professional-tax/slabs")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> replacePtSlabs(
            @RequestParam(required = false) String financialYear,
            @RequestParam(defaultValue = "false") boolean acknowledgePaidYear,
            @RequestBody List<com.ofps.model.PtSlab> slabs,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            var saved = ptSlabService.replaceAllSlabs(slabs, fyOrDefault(financialYear), actor, acknowledgePaidYear);
            return ResponseEntity.ok(ApiResponse.ok("Professional tax slabs updated", saved));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to update PT slabs: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/taxes/history ────────────────────────────────────────────
    // Who changed which rate, and when. Reads the shared audit_log under the TAXES
    // category rather than a bespoke table — see TaxAuditService.
    @GetMapping("/history")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> history() {
        List<Map<String, Object>> rows = taxAudit.recentChanges().stream()
                .map(a -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", a.getId());
                    m.put("timestamp", a.getTimestamp());
                    m.put("username", a.getUsername());
                    m.put("action", a.getAction());
                    m.put("details", a.getDetails());
                    return m;
                })
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(rows));
    }

    // ── POST /api/v1/taxes/income-tax/default-regime ─────────────────────────
    @PostMapping("/income-tax/default-regime")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> setDefaultRegime(
            @RequestParam String regime,
            @RequestParam(required = false) String financialYear,
            @RequestParam(defaultValue = "false") boolean acknowledgePaidYear,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            incomeTax.setDefaultRegime(regime, fyOrDefault(financialYear), actor, acknowledgePaidYear);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Default regime set to " + IncomeTaxConfigService.normaliseRegime(regime)
                            + " — employees who already declared a regime keep theirs.", null));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to set default regime: " + e.getMessage()));
        }
    }
}
