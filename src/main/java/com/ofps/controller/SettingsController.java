package com.ofps.controller;

import com.ofps.model.CompanyHoliday;
import com.ofps.model.CompanySettings;
import com.ofps.model.WorkLocation;
import com.ofps.repository.CompanyHolidayRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.WorkLocationRepository;
import com.ofps.service.AuditLogService;
import com.ofps.service.CycleCalculatorService;
import com.ofps.service.EmailService;
import com.ofps.model.PtSlab;
import com.ofps.model.SalaryComponent;
import com.ofps.service.PtSlabService;
import com.ofps.service.SalaryComponentService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.List;

import java.security.Principal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@RestController
@RequestMapping("/api/settings")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN','MANAGER')")
public class SettingsController {

    @org.springframework.beans.factory.annotation.Autowired
    private com.ofps.service.PayPeriodCalculator payPeriodCalculator;


    @Autowired
    private CompanySettingsRepository settingsRepository;

    @Autowired
    private CompanyHolidayRepository holidayRepository;

    @Autowired
    private WorkLocationRepository workLocationRepository;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private EmailService emailService;

    @Autowired
    private CycleCalculatorService cycleCalculatorService;

    @Autowired
    private SalaryComponentService salaryComponentService;

    @Autowired
    private PtSlabService ptSlabService;

    @Autowired
    private com.ofps.service.PayCycleService payCycleService;

    // ─── Startup Backfill ───────────────────────────────────────────────────

    @PostConstruct
    public void backfillOnStartup() {
        try {
            int updated = settingsRepository.backfillLopMethod();
            if (updated > 0) {
                System.out.println("[SettingsController] Backfilled " + updated + " row(s) with lopCalculationMethod=CALENDAR_DAYS");
            }
        } catch (Exception e) {
            System.err.println("[SettingsController] backfill failed: " + e.getMessage());
        }

        // Seed 2026 holidays if none exist
        try {
            if (holidayRepository.findByYearAndDeletedAtIsNullOrderByDateAsc(2026).isEmpty()) {
                seedDefaultHolidays2026();
            }
        } catch (Exception e) {
            System.err.println("[SettingsController] Holiday seeding failed: " + e.getMessage());
        }

        // Seed default WorkLocation
        try {
            if (workLocationRepository.count() == 0) {
                WorkLocation loc = new WorkLocation();
                loc.setName("Nellore HQ");
                loc.setAddressLine1("D.No 25/11/123, Savithri Nagar 3rd Street");
                loc.setAddressLine2("Vedayapalem");
                loc.setCity("Nellore");
                loc.setState("Andhra Pradesh");
                loc.setPincode("524004");
                loc.setDefault(true);
                workLocationRepository.save(loc);
                System.out.println("[SettingsController] Seeded default Work Location");
            }
        } catch (Exception e) {
            System.err.println("[SettingsController] WorkLocation seeding failed: " + e.getMessage());
        }
    }

    private void seedDefaultHolidays2026() {
        List<Object[]> holidays = Arrays.asList(
            new Object[]{ LocalDate.of(2026, 1, 14), "Bhogi", "REGIONAL" },
            new Object[]{ LocalDate.of(2026, 1, 15), "Makar Sankranti", "NATIONAL" },
            new Object[]{ LocalDate.of(2026, 1, 26), "Republic Day", "NATIONAL" },
            new Object[]{ LocalDate.of(2026, 3, 19), "Ugadi", "REGIONAL" },
            new Object[]{ LocalDate.of(2026, 4,  3), "Good Friday", "NATIONAL" },
            new Object[]{ LocalDate.of(2026, 5,  1), "Labour Day", "NATIONAL" },
            new Object[]{ LocalDate.of(2026, 5, 27), "Id-ul-Adha", "NATIONAL" },
            new Object[]{ LocalDate.of(2026, 9, 14), "Vinayaka Chavithi", "REGIONAL" },
            new Object[]{ LocalDate.of(2026, 10, 2), "Gandhi Jayanti", "NATIONAL" },
            new Object[]{ LocalDate.of(2026, 10, 20), "Dussehra", "NATIONAL" },
            new Object[]{ LocalDate.of(2026, 12, 25), "Christmas", "NATIONAL" }
        );

        for (Object[] h : holidays) {
            CompanyHoliday holiday = new CompanyHoliday();
            LocalDate date = (LocalDate) h[0];
            holiday.setDate(date);
            holiday.setName((String) h[1]);
            holiday.setType((String) h[2]);
            holiday.setYear(date.getYear());
            holidayRepository.save(holiday);
            payPeriodCalculator.clearHolidayCache();
        }
        System.out.println("[SettingsController] Seeded 11 default holidays for 2026");
    }

    // ─── GET /api/settings ───────────────────────────────────────────────────

    @GetMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN','MANAGER')")
    public ResponseEntity<?> getSettings() {
        try {
            // HR reads settings view-only (frontend enforces read-only; PUT stays
            // ADMIN-only). The SMTP password is write-only and never serialised.
            CompanySettings settings = getOrCreateDefaultSettings();
            return ResponseEntity.ok(settings);
        } catch (Exception e) {
            return error("Failed to fetch settings: " + e.getMessage());
        }
    }

    // ─── GET /api/settings/public ── non-sensitive branding for the whole app ─
    // Accessible to everyone (even pre-login). The single source for company
    // identity + display formats that every screen/role can read.
    @com.ofps.security.LeaverMayUse
    @GetMapping("/public")
    @PreAuthorize("permitAll()")
    public ResponseEntity<?> getPublicSettings() {
        try {
            CompanySettings s = getOrCreateDefaultSettings();
            Map<String, Object> dto = new HashMap<>();
            dto.put("companyName", s.getCompanyName());
            dto.put("legalName", s.getLegalName());
            dto.put("city", s.getCity());
            dto.put("stateName", s.getStateName());
            dto.put("country", s.getCountry());
            dto.put("currencyCode", "INR");
            dto.put("currencySymbol", "₹");
            dto.put("dateFormat", "dd MMM yyyy");
            dto.put("locale", "en-IN");
            return ResponseEntity.ok(dto);
        } catch (Exception e) {
            return error("Failed to fetch public settings: " + e.getMessage());
        }
    }

    // ─── GET /api/settings/all ───────────────────────────────────────────────

    @GetMapping("/all")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> getAllSettings() {
        try {
            CompanySettings settings = getOrCreateDefaultSettings();
            return ResponseEntity.ok(settings);
        } catch (Exception e) {
            return error("Failed to fetch settings: " + e.getMessage());
        }
    }

    // ─── /api/settings/pay-cycle ── which days a pay month covers ────────────
    // Its own endpoint, so that saving some other setting from a stale screen can never change the cycle.

    @GetMapping("/pay-cycle")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN','MANAGER')")
    public ResponseEntity<?> getPayCycle() {
        return ResponseEntity.ok(payCycleService.describe(LocalDate.now()));
    }

    /**
     * The days one pay month covers under the cycle in force for it (so a month after a cycle change shows its own,
     * possibly longer or shorter, span). The Payslip Design preview reads it to print Paid Days = cycle days - LOP.
     */
    @GetMapping("/pay-cycle/month")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN','MANAGER')")
    public ResponseEntity<?> getPayCycleMonth(@RequestParam int month, @RequestParam int year) {
        if (month < 1 || month > 12 || year < 2000 || year > 2100) {
            return ResponseEntity.badRequest().body(Map.of("message", "Choose a month from 1 to 12 and a year from 2000 to 2100."));
        }
        LocalDate start = com.ofps.service.PayPeriodCalculator.cycleStartOf(month, year);
        LocalDate end = com.ofps.service.PayPeriodCalculator.cycleEndOf(month, year);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", month);
        out.put("year", year);
        out.put("start", start.toString());
        out.put("end", end.toString());
        out.put("days", java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1);
        return ResponseEntity.ok(out);
    }

    @PutMapping("/pay-cycle")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> setPayCycle(@RequestBody Map<String, String> body,
                                         org.springframework.security.core.Authentication authentication) {
        com.ofps.service.PayCycleRule rule;
        try {
            rule = com.ofps.service.PayCycleRule.valueOf(String.valueOf(body.get("rule")));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", "Choose one of the listed pay cycles."));
        }
        payCycleService.choose(rule, authentication == null ? "admin" : authentication.getName(), LocalDate.now());
        return ResponseEntity.ok(payCycleService.describe(LocalDate.now()));
    }

    // ─── PUT /api/settings ───────────────────────────────────────────────────

    @PutMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> updateSettings(@RequestBody CompanySettings req) {
        try {
            // Server-side format gate (SET-002) — reject BEFORE anything is applied,
            // so an invalid identifier can never overwrite the stored value.
            String violation = validateSettingsPayload(req);
            if (violation != null) {
                return ResponseEntity.badRequest().body(Map.of("message", violation));
            }
            normalizeIdentifiers(req);
            CompanySettings s = getOrCreateDefaultSettings();
            applyAllFields(s, req);
            CompanySettings saved = settingsRepository.save(s);
            Map<String, Object> resp = new HashMap<>();
            resp.put("message", "Settings updated successfully");
            resp.put("settings", saved);
            return ResponseEntity.ok(resp);
        } catch (Exception e) {
            return error("Failed to update settings: " + e.getMessage());
        }
    }

    // ─── PUT /api/settings/all ───────────────────────────────────────────────

    @PutMapping("/all")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> updateAllSettings(@RequestBody CompanySettings req) {
        return updateSettings(req);
    }

    // ─── PUT /api/settings/company ───────────────────────────────────────────

    @PutMapping("/company")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> updateCompanyProfile(@RequestBody CompanySettings req) {
        try {
            String violation = validateSettingsPayload(req);
            if (violation != null) {
                return ResponseEntity.badRequest().body(Map.of("message", violation));
            }
            CompanySettings s = getOrCreateDefaultSettings();
            if (req.getCompanyName() != null) s.setCompanyName(req.getCompanyName());
            if (req.getLegalName() != null) s.setLegalName(req.getLegalName());
            if (req.getIndustry() != null) s.setIndustry(req.getIndustry());
            if (req.getAddress() != null) s.setAddress(req.getAddress());
            if (req.getAddressLine2() != null) s.setAddressLine2(req.getAddressLine2());
            if (req.getCity() != null) s.setCity(req.getCity());
            if (req.getStateName() != null) s.setStateName(req.getStateName());
            if (req.getPincode() != null) s.setPincode(req.getPincode());
            if (req.getCountry() != null) s.setCountry(req.getCountry());
            if (req.getPhone() != null) s.setPhone(req.getPhone());
            if (req.getEmail() != null) s.setEmail(req.getEmail());
            if (req.getWebsite() != null) s.setWebsite(req.getWebsite());
            CompanySettings saved = settingsRepository.save(s);
            return ResponseEntity.ok(Map.of("message", "Company profile updated", "settings", saved));
        } catch (Exception e) {
            return error("Failed to update company profile: " + e.getMessage());
        }
    }

    // ─── PUT /api/settings/tax ───────────────────────────────────────────────

    @PutMapping("/tax")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> updateTaxIdentifiers(@RequestBody CompanySettings req) {
        try {
            String violation = validateSettingsPayload(req);
            if (violation != null) {
                return ResponseEntity.badRequest().body(Map.of("message", violation));
            }
            normalizeIdentifiers(req);
            CompanySettings s = getOrCreateDefaultSettings();
            if (req.getPanNumber() != null) s.setPanNumber(req.getPanNumber());
            if (req.getTanNumber() != null) s.setTanNumber(req.getTanNumber());
            if (req.getGstin() != null) s.setGstin(req.getGstin());
            if (req.getCin() != null) s.setCin(req.getCin());
            CompanySettings saved = settingsRepository.save(s);
            return ResponseEntity.ok(Map.of("message", "Tax identifiers updated", "settings", saved));
        } catch (Exception e) {
            return error("Failed to update tax identifiers: " + e.getMessage());
        }
    }

    // ─── LOP Method Endpoint ─────────────────────────────────────────────────
    // Fixed to CALENDAR_DAYS by management decision 2026-07-22 — no longer
    // admin-configurable. WORKING_DAYS/FIXED_30 are retired project-wide; this
    // is read-only info, not a setting. See com.ofps.service.calc.LopCalculator.
    // 2026-09-02: the CALENDAR_DAYS formula itself now divides by the
    // attendance CYCLE span (prev month 21st → this month 20th), not the pay
    // month's own calendar length — see LopCalculator's class javadoc.

    private static final Map<String, String> LOP_METHOD = Map.of(
        "label", "Calendar Days",
        "description", "LOP = Gross ÷ days of the pay cycle × LOP days");

    @GetMapping("/lop-method")
    public ResponseEntity<?> getLopMethod() {
        Map<String, Object> resp = new HashMap<>();
        resp.put("method", "CALENDAR_DAYS");
        resp.put("label", LOP_METHOD.get("label"));
        resp.put("description", LOP_METHOD.get("description"));
        resp.put("isDefault", true);
        resp.put("configurable", false);
        return ResponseEntity.ok(resp);
    }

    // ─── Holiday CRUD Endpoints ──────────────────────────────────────────────

    private static final Set<String> VALID_HOLIDAY_TYPES = Set.of("NATIONAL", "REGIONAL", "COMPANY");

    @GetMapping("/holidays")
    public ResponseEntity<?> getHolidays(@RequestParam(defaultValue = "2026") int year) {
        try {
            List<CompanyHoliday> holidays = holidayRepository.findByYearAndDeletedAtIsNullOrderByDateAsc(year);
            return ResponseEntity.ok(holidays);
        } catch (Exception e) {
            return error("Failed to fetch holidays: " + e.getMessage());
        }
    }

    @PostMapping("/holidays")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> addHoliday(@RequestBody CompanyHoliday holiday, Principal principal) {
        try {
            if (holiday.getDate() == null || holiday.getName() == null || holiday.getName().isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "Date and name are required"));
            }
            if (holiday.getType() == null || holiday.getType().isBlank()) {
                holiday.setType("NATIONAL");
            } else if (!VALID_HOLIDAY_TYPES.contains(holiday.getType())) {
                return ResponseEntity.badRequest().body(Map.of("error", "Type must be one of NATIONAL, REGIONAL, COMPANY"));
            }
            if (holidayRepository.existsByDateAndDeletedAtIsNull(holiday.getDate())) {
                return ResponseEntity.badRequest().body(Map.of("error", "A holiday is already recorded on " + holiday.getDate()));
            }
            holiday.setId(null);
            holiday.setYear(holiday.getDate().getYear());
            holiday.setCreatedBy(principal != null ? principal.getName() : null);
            holiday.setUpdatedBy(principal != null ? principal.getName() : null);
            CompanyHoliday saved = holidayRepository.save(holiday);
            payPeriodCalculator.clearHolidayCache();

            // Recalculate working days for all upcoming unlocked attendance cycles
            triggerCycleRecalculation("Holiday added: " + saved.getName());

            return ResponseEntity.ok(Map.of("message", "Holiday added", "holiday", saved));
        } catch (Exception e) {
            return error("Failed to add holiday: " + e.getMessage());
        }
    }

    @PutMapping("/holidays/{id}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> updateHoliday(@PathVariable Long id, @RequestBody CompanyHoliday req, Principal principal) {
        try {
            CompanyHoliday holiday = holidayRepository.findById(id)
                    .filter(h -> h.getDeletedAt() == null)
                    .orElseThrow(() -> new RuntimeException("Holiday not found"));
            if (req.getDate() != null && !req.getDate().equals(holiday.getDate())
                    && holidayRepository.existsByDateAndDeletedAtIsNull(req.getDate())) {
                return ResponseEntity.badRequest().body(Map.of("error", "A holiday is already recorded on " + req.getDate()));
            }
            if (req.getType() != null && !VALID_HOLIDAY_TYPES.contains(req.getType())) {
                return ResponseEntity.badRequest().body(Map.of("error", "Type must be one of NATIONAL, REGIONAL, COMPANY"));
            }
            if (req.getDate() != null) {
                holiday.setDate(req.getDate());
                holiday.setYear(req.getDate().getYear());
            }
            if (req.getName() != null && !req.getName().isBlank()) holiday.setName(req.getName());
            if (req.getType() != null) holiday.setType(req.getType());
            holiday.setUpdatedBy(principal != null ? principal.getName() : null);
            CompanyHoliday saved = holidayRepository.save(holiday);
            payPeriodCalculator.clearHolidayCache();

            triggerCycleRecalculation("Holiday updated: " + saved.getName());

            return ResponseEntity.ok(Map.of("message", "Holiday updated", "holiday", saved));
        } catch (Exception e) {
            return error("Failed to update holiday: " + e.getMessage());
        }
    }

    @DeleteMapping("/holidays/{id}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> deleteHoliday(@PathVariable Long id, Principal principal) {
        try {
            // Soft delete — company_holidays feeds LOP/pay-date math for locked payroll
            // cycles (LopCalculator, SalaryDayCalculator); a hard delete would erase the
            // basis for a historical calculation with no way to explain it later.
            CompanyHoliday holiday = holidayRepository.findById(id)
                    .filter(h -> h.getDeletedAt() == null)
                    .orElseThrow(() -> new RuntimeException("Holiday not found"));
            holiday.setDeletedAt(LocalDateTime.now());
            holiday.setUpdatedBy(principal != null ? principal.getName() : null);
            holidayRepository.save(holiday);
            payPeriodCalculator.clearHolidayCache();

            // Recalculate working days for all upcoming unlocked attendance cycles
            triggerCycleRecalculation("Holiday deleted id=" + id);

            return ResponseEntity.ok(Map.of("message", "Holiday deleted"));
        } catch (Exception e) {
            return error("Failed to delete holiday: " + e.getMessage());
        }
    }

    /**
     * Recalculates working days for all upcoming (unlocked) attendance cycles.
     * Called whenever public holidays are added or removed.
     */
    private void triggerCycleRecalculation(String reason) {
        try {
            // Fetch all future holidays to pass to the calculator
            int currentYear = LocalDate.now().getYear();
            List<CompanyHoliday> upcomingHolidays = holidayRepository
                .findByYearAndDeletedAtIsNullOrderByDateAsc(currentYear);
            List<java.time.LocalDate> holidayDates = upcomingHolidays.stream()
                .map(CompanyHoliday::getDate)
                .collect(java.util.stream.Collectors.toList());

            // Re-compute working days for the current and next month
            LocalDate today = LocalDate.now();
            int currentMonth = today.getMonthValue();
            int currentYr    = today.getYear();

            int wdThisMonth = cycleCalculatorService.calculateWorkingDays(currentMonth, currentYr, holidayDates);
            int wdNextMonth = cycleCalculatorService.calculateWorkingDays(
                currentMonth == 12 ? 1 : currentMonth + 1,
                currentMonth == 12 ? currentYr + 1 : currentYr,
                holidayDates);

            System.out.println("[SettingsController] Cycle recalculation triggered: " + reason);
            System.out.println("[SettingsController] Working days this month: " + wdThisMonth
                + ", next month: " + wdNextMonth);
        } catch (Exception e) {
            System.err.println("[SettingsController] Cycle recalculation failed: " + e.getMessage());
        }
    }

    // ─── Work Location CRUD ──────────────────────────────────────────────────

    @GetMapping("/locations")
    public ResponseEntity<?> getLocations() {
        try {
            return ResponseEntity.ok(workLocationRepository.findAll());
        } catch (Exception e) {
            return error("Failed to fetch locations: " + e.getMessage());
        }
    }

    @PostMapping("/locations")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> addLocation(@RequestBody WorkLocation location) {
        try {
            if (location.isDefault()) {
                List<WorkLocation> existing = workLocationRepository.findAll();
                for (WorkLocation loc : existing) {
                    if (loc.isDefault()) {
                        loc.setDefault(false);
                        workLocationRepository.save(loc);
                    }
                }
            }
            WorkLocation saved = workLocationRepository.save(location);
            return ResponseEntity.ok(Map.of("message", "Location added", "location", saved));
        } catch (Exception e) {
            return error("Failed to add location: " + e.getMessage());
        }
    }

    @PutMapping("/locations/{id}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> updateLocation(@PathVariable Long id, @RequestBody WorkLocation req) {
        try {
            WorkLocation loc = workLocationRepository.findById(id)
                    .orElseThrow(() -> new RuntimeException("Location not found"));
            if (req.getName() != null) loc.setName(req.getName());
            if (req.getAddressLine1() != null) loc.setAddressLine1(req.getAddressLine1());
            if (req.getAddressLine2() != null) loc.setAddressLine2(req.getAddressLine2());
            if (req.getCity() != null) loc.setCity(req.getCity());
            if (req.getState() != null) loc.setState(req.getState());
            if (req.getPincode() != null) loc.setPincode(req.getPincode());
            
            WorkLocation saved = workLocationRepository.save(loc);
            return ResponseEntity.ok(Map.of("message", "Location updated", "location", saved));
        } catch (Exception e) {
            return error("Failed to update location: " + e.getMessage());
        }
    }

    @DeleteMapping("/locations/{id}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> deleteLocation(@PathVariable Long id) {
        try {
            workLocationRepository.deleteById(id);
            return ResponseEntity.ok(Map.of("message", "Location deleted"));
        } catch (Exception e) {
            return error("Failed to delete location: " + e.getMessage());
        }
    }

    @PutMapping("/locations/{id}/set-default")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> setDefaultLocation(@PathVariable Long id) {
        try {
            List<WorkLocation> existing = workLocationRepository.findAll();
            for (WorkLocation loc : existing) {
                if (loc.getId().equals(id)) {
                    loc.setDefault(true);
                } else if (loc.isDefault()) {
                    loc.setDefault(false);
                }
                workLocationRepository.save(loc);
            }
            return ResponseEntity.ok(Map.of("message", "Default location updated"));
        } catch (Exception e) {
            return error("Failed to update default location: " + e.getMessage());
        }
    }

    // ─── Audit Log ───────────────────────────────────────────────────────────

    @GetMapping("/audit-log")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> getAuditLogs(@RequestParam(defaultValue = "ALL") String category) {
        try {
            if ("ALL".equalsIgnoreCase(category)) {
                return ResponseEntity.ok(auditLogService.getRecentLogs(50));
            } else {
                return ResponseEntity.ok(auditLogService.getRecentLogsByCategory(category.toUpperCase(), 50));
            }
        } catch (Exception e) {
            return error("Failed to fetch audit logs: " + e.getMessage());
        }
    }

    // ─── SMTP Test ───────────────────────────────────────────────────────────

    /**
     * POST /api/settings/test-smtp
     * Attempts a REAL SMTP connection via JavaMailSender. Not mocked.
     * Body: { "toEmail": "admin@oryfolks.com" }  (optional — defaults to admin)
     * Returns: { "success": true/false, "message": "detail" }
     */
    @PostMapping("/test-smtp")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> testSmtp(@RequestBody(required = false) Map<String, String> body) {
        String toEmail = (body != null && body.containsKey("toEmail"))
            ? body.get("toEmail") : "admin@oryfolks.com";
        if (toEmail == null || toEmail.isBlank()) {
            return ResponseEntity.badRequest()
                .body(Map.of("success", false, "message", "toEmail is required"));
        }
        try {
            // Optional inline overrides let the admin test SMTP values just typed into
            // the Integrations form, not only what's already saved (QA bug SET-007
            // residual — the button always tested the persisted config, never unsaved
            // edits). Absent from the body → identical to the legacy {toEmail}-only call.
            Integer smtpPort = null;
            String portStr = body != null ? body.get("smtpPort") : null;
            if (portStr != null && !portStr.isBlank()) {
                try { smtpPort = Integer.parseInt(portStr.trim()); } catch (NumberFormatException ignored) {}
            }
            emailService.sendTestEmail(toEmail.trim(),
                body != null ? body.get("smtpHost") : null,
                smtpPort,
                body != null ? body.get("smtpUsername") : null,
                body != null ? body.get("smtpPassword") : null,
                body != null ? body.get("fromEmail") : null);
            return ResponseEntity.ok(Map.of(
                "success", true,
                "message", "Test email sent to: " + toEmail
            ));
        } catch (Exception e) {
            return ResponseEntity.ok(Map.of(
                "success", false,
                "message", "SMTP failed: " + e.getMessage()
            ));
        }
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────


    private CompanySettings getOrCreateDefaultSettings() {
        CompanySettings s = settingsRepository.findFirstByOrderByIdDesc()
                .orElseGet(() -> {
                    CompanySettings defaultSettings = new CompanySettings();
                    defaultSettings.setCompanyName("OryFolks");
                    defaultSettings.setLegalName("OryFolks Technologies Pvt. Ltd.");
                    defaultSettings.setIndustry("IT/Software");
                    defaultSettings.setAddress("D.No 25/11/123, Savithri Nagar 3rd Street");
                    defaultSettings.setAddressLine2("Vedayapalem");
                    defaultSettings.setCity("Nellore");
                    defaultSettings.setStateName("Andhra Pradesh");
                    defaultSettings.setPincode("524004");
                    defaultSettings.setCountry("India");
                    defaultSettings.setEmail("hr@oryfolks.com");
                    defaultSettings.setPhone("+91 0861-4500024");
                    defaultSettings.setWebsite("https://www.oryfolks.com");
                    defaultSettings.setPanNumber("AACCO1234P");
                    defaultSettings.setTanNumber("HYDB12345E");
                    defaultSettings.setPayFrequency("Monthly");
                    defaultSettings.setPayDay("Last working day of month");
                    defaultSettings.setLopCalculationMethod("CALENDAR_DAYS");
                    defaultSettings.setHrAlertEmail("hr@oryfolks.com");
                    defaultSettings.setAdminAlertEmail("admin@oryfolks.com");
                    defaultSettings.setSyncFailureAlertEmail("admin@oryfolks.com");
                    defaultSettings.setSmtpHost("smtp.gmail.com");
                    defaultSettings.setSmtpPort(587);
                    return settingsRepository.save(defaultSettings);
                });

        boolean changed = false;
        if (s.getAddress() == null || s.getAddress().isBlank()) {
            s.setAddress("D.No 25/11/123, Savithri Nagar 3rd Street");
            changed = true;
        }
        if (s.getAddressLine2() == null || s.getAddressLine2().isBlank()) {
            s.setAddressLine2("Vedayapalem");
            changed = true;
        }
        if (s.getCity() == null || s.getCity().isBlank()) {
            s.setCity("Nellore");
            changed = true;
        }
        if (s.getStateName() == null || s.getStateName().isBlank()) {
            s.setStateName("Andhra Pradesh");
            changed = true;
        }
        if (s.getPincode() == null || s.getPincode().isBlank()) {
            s.setPincode("524004");
            changed = true;
        }
        if (s.getCountry() == null || s.getCountry().isBlank()) {
            s.setCountry("India");
            changed = true;
        }
        if (changed) {
            s = settingsRepository.save(s);
        }
        return s;
    }

    private void applyAllFields(CompanySettings s, CompanySettings req) {
        // Company Profile
        if (req.getCompanyName() != null) s.setCompanyName(req.getCompanyName());
        if (req.getLegalName() != null) s.setLegalName(req.getLegalName());
        if (req.getIndustry() != null) s.setIndustry(req.getIndustry());
        if (req.getAddress() != null) s.setAddress(req.getAddress());
        if (req.getAddressLine2() != null) s.setAddressLine2(req.getAddressLine2());
        if (req.getCity() != null) s.setCity(req.getCity());
        if (req.getStateName() != null) s.setStateName(req.getStateName());
        if (req.getPincode() != null) s.setPincode(req.getPincode());
        if (req.getCountry() != null) s.setCountry(req.getCountry());
        if (req.getPhone() != null) s.setPhone(req.getPhone());
        if (req.getEmail() != null) s.setEmail(req.getEmail());
        if (req.getWebsite() != null) s.setWebsite(req.getWebsite());

        // Tax Identifiers
        if (req.getPanNumber() != null) s.setPanNumber(req.getPanNumber().toUpperCase());
        if (req.getTanNumber() != null) s.setTanNumber(req.getTanNumber().toUpperCase());
        if (req.getGstin() != null) s.setGstin(req.getGstin().toUpperCase());
        if (req.getCin() != null) s.setCin(req.getCin().toUpperCase());

        // Payroll
        if (req.getPayFrequency() != null) s.setPayFrequency(req.getPayFrequency());
        if (req.getPayDay() != null) s.setPayDay(req.getPayDay());
        if (req.getAutoTaxCalculation() != null) s.setAutoTaxCalculation(req.getAutoTaxCalculation());
        if (req.getIncludePerformanceBonus() != null) s.setIncludePerformanceBonus(req.getIncludePerformanceBonus());
        if (req.getProRataForNewJoiners() != null) s.setProRataForNewJoiners(req.getProRataForNewJoiners());
        if (req.getLopCalculationMethod() != null) s.setLopCalculationMethod(req.getLopCalculationMethod());
        if (req.getAttendanceCutoffDay() != null) s.setAttendanceCutoffDay(req.getAttendanceCutoffDay());
        if (req.getHrReviewDays() != null) s.setHrReviewDays(req.getHrReviewDays());
        if (req.getAutoSyncEnabled() != null) s.setAutoSyncEnabled(req.getAutoSyncEnabled());
        if (req.getSyncRetryAttempts() != null) s.setSyncRetryAttempts(req.getSyncRetryAttempts());
        if (req.getSyncRetryGapHours() != null) s.setSyncRetryGapHours(req.getSyncRetryGapHours());
        if (req.getPayrollAlertEmail() != null) s.setPayrollAlertEmail(req.getPayrollAlertEmail());
        if (req.getTaxWindowStart() != null) s.setTaxWindowStart(req.getTaxWindowStart());
        if (req.getTaxWindowEnd() != null) s.setTaxWindowEnd(req.getTaxWindowEnd());

        // Work hours
        if (req.getWorkStartTime() != null) s.setWorkStartTime(req.getWorkStartTime());
        if (req.getWorkEndTime() != null) s.setWorkEndTime(req.getWorkEndTime());
        if (req.getLateArrivalAfter() != null) s.setLateArrivalAfter(req.getLateArrivalAfter());

        // Probation
        if (req.getProbationMonths() != null) s.setProbationMonths(req.getProbationMonths());
        if (req.getPfDuringProbation() != null) s.setPfDuringProbation(req.getPfDuringProbation());
        if (req.getPfForInterns() != null) s.setPfForInterns(req.getPfForInterns());
        if (req.getPtDuringProbation() != null) s.setPtDuringProbation(req.getPtDuringProbation());
        if (req.getAutoConfirmAfterProbation() != null) s.setAutoConfirmAfterProbation(req.getAutoConfirmAfterProbation());

        // Approvals
        if (req.getAttendanceApprovalRequired() != null) s.setAttendanceApprovalRequired(req.getAttendanceApprovalRequired());
        if (req.getLockAfterPayroll() != null) s.setLockAfterPayroll(req.getLockAfterPayroll());
        if (req.getAllowCorrectionsAfterLock() != null) s.setAllowCorrectionsAfterLock(req.getAllowCorrectionsAfterLock());

        // Notifications
        if (req.getEmailNotifications() != null) s.setEmailNotifications(req.getEmailNotifications());
        if (req.getPayRunCompletionAlerts() != null) s.setPayRunCompletionAlerts(req.getPayRunCompletionAlerts());
        if (req.getApprovalRequests() != null) s.setApprovalRequests(req.getApprovalRequests());
        if (req.getTaxFilingReminders() != null) s.setTaxFilingReminders(req.getTaxFilingReminders());
        if (req.getNotifyAttendanceSynced() != null) s.setNotifyAttendanceSynced(req.getNotifyAttendanceSynced());
        if (req.getNotifyAttendanceApproved() != null) s.setNotifyAttendanceApproved(req.getNotifyAttendanceApproved());
        if (req.getNotifyPayslipGenerated() != null) s.setNotifyPayslipGenerated(req.getNotifyPayslipGenerated());
        if (req.getNotifySyncFailure() != null) s.setNotifySyncFailure(req.getNotifySyncFailure());
        if (req.getNotifyPayrollProcessed() != null) s.setNotifyPayrollProcessed(req.getNotifyPayrollProcessed());
        if (req.getDailyReminders() != null) s.setDailyReminders(req.getDailyReminders());

        // Alert Recipients
        if (req.getHrAlertEmail() != null) s.setHrAlertEmail(req.getHrAlertEmail());
        if (req.getAdminAlertEmail() != null) s.setAdminAlertEmail(req.getAdminAlertEmail());
        if (req.getSyncFailureAlertEmail() != null) s.setSyncFailureAlertEmail(req.getSyncFailureAlertEmail());

        // SMTP
        if (req.getSmtpHost() != null) s.setSmtpHost(req.getSmtpHost());
        if (req.getSmtpPort() != null) s.setSmtpPort(req.getSmtpPort());
        if (req.getSmtpUsername() != null) s.setSmtpUsername(req.getSmtpUsername());
        // A BLANK password must never overwrite a stored one — the form submits ""
        // when the admin saves without re-typing it, and writing that through
        // silently destroyed the working SMTP credential (QA bug SET-007: every
        // later send failed with "Authentication Failed").
        if (req.getSmtpPassword() != null && !req.getSmtpPassword().isBlank()) {
            s.setSmtpPassword(req.getSmtpPassword());
        }
        if (req.getFromEmail() != null) s.setFromEmail(req.getFromEmail());
        if (req.getFromName()  != null) s.setFromName(req.getFromName());

        // Tax
        if (req.getTaxRegime() != null) s.setTaxRegime(req.getTaxRegime());

        // Security
        if (req.getTwoFactorAuth() != null) s.setTwoFactorAuth(req.getTwoFactorAuth());
        if (req.getSessionTimeout() != null) s.setSessionTimeout(req.getSessionTimeout());
        if (req.getAuditLogging() != null) s.setAuditLogging(req.getAuditLogging());
    }

    // ─── Salary Components ───────────────────────────────────────────────────

    @GetMapping("/salary-components")
    public ResponseEntity<?> getSalaryComponents() {
        try {
            return ResponseEntity.ok(salaryComponentService.getAllComponents());
        } catch (Exception e) {
            return error("Failed to fetch salary components: " + e.getMessage());
        }
    }

    @PutMapping("/salary-components/{id}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> updateSalaryComponent(
            @PathVariable Long id,
            @RequestBody SalaryComponent req) {
        try {
            SalaryComponent updated = salaryComponentService.updateComponent(id, req);
            return ResponseEntity.ok(Map.of(
                "message", "Component updated successfully",
                "component", updated
            ));
        } catch (Exception e) {
            return error("Failed to update salary component: " + e.getMessage());
        }
    }

    @PostMapping("/salary-components/{id}/toggle")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> toggleSalaryComponent(@PathVariable Long id) {
        try {
            salaryComponentService.toggleActive(id);
            return ResponseEntity.ok(Map.of("message", "Component toggled successfully"));
        } catch (Exception e) {
            return error("Failed to toggle salary component: " + e.getMessage());
        }
    }

    @GetMapping("/salary-components/history")
    public ResponseEntity<?> getSalaryComponentHistory() {
        try {
            return ResponseEntity.ok(
                salaryComponentService.getRecentHistory()
            );
        } catch (Exception e) {
            return error("Failed to fetch history: " + e.getMessage());
        }
    }

    // ─── PT Slabs ─────────────────────────────────────────────────────────────

    @GetMapping("/pt-slabs")
    public ResponseEntity<?> getPtSlabs() {
        try {
            return ResponseEntity.ok(ptSlabService.getActiveSlabs());
        } catch (Exception e) {
            return error("Failed to fetch PT slabs: " + e.getMessage());
        }
    }

    @PutMapping("/pt-slabs")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> replacePtSlabs(@RequestBody List<PtSlab> slabs,
                                            org.springframework.security.core.Authentication auth) {
        try {
            // Named actor rather than "system" so the Taxes change history attributes an
            // edit made from Settings the same way as one made from the Taxes page.
            String actor = auth != null ? auth.getName() : "system";
            // false: this legacy endpoint has no confirmation UI, so a paid year is still
            // refused here. The Taxes page is where a deliberate paid-year change is made.
            List<PtSlab> saved = ptSlabService.replaceAllSlabs(slabs, null, actor, false);
            return ResponseEntity.ok(Map.of(
                "message", "PT slabs updated successfully",
                "slabs", saved
            ));
        } catch (org.springframework.web.server.ResponseStatusException e) {
            // A rejected ladder (overlap, gap, inverted band…) is the admin's input problem,
            // not a server fault — pass the 422 and its specific message straight through so
            // the UI can say WHICH slab is wrong. The blanket catch below used to turn these
            // into a 500 "internal error", hiding the one detail that makes them fixable.
            // Nothing was written: validation runs before the delete inside a transaction.
            return ResponseEntity.status(e.getStatusCode())
                    .body(Map.of("error", e.getReason() != null ? e.getReason() : "Invalid tax slabs"));
        } catch (Exception e) {
            return error("Failed to update PT slabs: " + e.getMessage());
        }
    }

    @GetMapping("/pt-slabs/compute")
    public ResponseEntity<?> computePt(@RequestParam BigDecimal salary) {
        try {
            BigDecimal pt = ptSlabService.computePtForSalary(salary);
            return ResponseEntity.ok(Map.of(
                "grossSalary", salary,
                "monthlyPt", pt
            ));
        } catch (Exception e) {
            return error("Failed to compute PT: " + e.getMessage());
        }
    }

    private ResponseEntity<?> error(String msg) {
        return ResponseEntity.internalServerError().body(Map.of("error", msg));
    }

    // ── Settings payload validation (QA bugs SET-002 / SET-UI-001 / SET-UI-005
    //    / SET-UI-010) ──────────────────────────────────────────────────────
    // Server-side is the authority: an invalid PAN/TAN/GSTIN/CIN/pincode, a
    // blanked-out required field, or a malformed e-mail is rejected with 400 +
    // a message naming the problem, and the stored value stays untouched.
    //
    // Patch semantics matter here (see applyAllFields): a null field means "not
    // supplied — leave it alone", while "" means "the user cleared this box".
    // So required fields are checked for *explicit blank* only, which keeps the
    // partial PUT /company and PUT /tax payloads working unchanged.

    private static final java.util.regex.Pattern PAN_RE =
            java.util.regex.Pattern.compile("[A-Z]{5}[0-9]{4}[A-Z]");
    private static final java.util.regex.Pattern TAN_RE =
            java.util.regex.Pattern.compile("[A-Z]{4}[0-9]{5}[A-Z]");
    private static final java.util.regex.Pattern GSTIN_RE =
            java.util.regex.Pattern.compile("[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]");
    private static final java.util.regex.Pattern CIN_RE =
            java.util.regex.Pattern.compile("[LU][0-9]{5}[A-Z]{2}[0-9]{4}[A-Z]{3}[0-9]{6}");
    private static final java.util.regex.Pattern PINCODE_RE =
            java.util.regex.Pattern.compile("[1-9][0-9]{5}");
    // Deliberately permissive: one @, a dot-bearing domain, no whitespace. Anything
    // stricter starts rejecting addresses that are legal per RFC 5322.
    private static final java.util.regex.Pattern EMAIL_RE =
            java.util.regex.Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}");

    /** True when the field was supplied but is blank — i.e. the user cleared it. */
    private static boolean clearedToBlank(String value) {
        return value != null && value.trim().isEmpty();
    }

    /** Format violation for an optional e-mail field, or null when blank/valid. */
    private static String emailViolation(String value, String label) {
        if (value == null) return null;                 // not supplied — no change
        String v = value.trim();
        if (v.isEmpty()) return null;                   // cleared — allowed, it's optional
        return EMAIL_RE.matcher(v).matches()
                ? null
                : "Please enter a valid email address for " + label + ".";
    }

    /** First violation in the request payload, or null when everything is valid. */
    private String validateSettingsPayload(CompanySettings req) {
        // Required text fields — reject only an EXPLICIT blank (see note above).
        if (clearedToBlank(req.getCompanyName()))
            return "Company Name is required.";

        // E-mail formats. `email` is the company's official address; the rest are
        // notification targets configured on the Integrations tab.
        String emailErr = emailViolation(req.getEmail(), "Official Email");
        if (emailErr != null) return emailErr;
        emailErr = emailViolation(req.getFromEmail(), "From Email");
        if (emailErr != null) return emailErr;
        emailErr = emailViolation(req.getHrAlertEmail(), "HR Alert Email");
        if (emailErr != null) return emailErr;
        emailErr = emailViolation(req.getAdminAlertEmail(), "Admin Alert Email");
        if (emailErr != null) return emailErr;
        emailErr = emailViolation(req.getSyncFailureAlertEmail(), "Sync Failure Alert Email");
        if (emailErr != null) return emailErr;

        String pan = normalizeId(req.getPanNumber());
        if (pan != null && !PAN_RE.matcher(pan).matches())
            return "PAN must follow format: 5 uppercase letters + 4 digits + 1 uppercase letter (e.g. AACCO1234P).";
        String tan = normalizeId(req.getTanNumber());
        if (tan != null && !TAN_RE.matcher(tan).matches())
            return "TAN must follow format: 4 uppercase letters + 5 digits + 1 uppercase letter (e.g. HYDO81234E).";
        String gstin = normalizeId(req.getGstin());
        if (gstin != null && !GSTIN_RE.matcher(gstin).matches())
            return "GSTIN must be 15 characters: 2-digit state code + PAN + entity digit + 'Z' + check character (e.g. 22AAAAA0000A1Z5).";
        String cin = normalizeId(req.getCin());
        if (cin != null && !CIN_RE.matcher(cin).matches())
            return "CIN must be 21 characters: L/U + 5-digit industry code + 2-letter state + 4-digit year + 3-letter ownership + 6-digit number (e.g. L17100MH2011PLC222820).";
        String pin = req.getPincode() != null ? req.getPincode().trim() : null;
        if (pin != null && !pin.isEmpty() && !PINCODE_RE.matcher(pin).matches())
            return "Pincode must be a 6-digit number that does not start with 0.";

        // The UI only ever offers 15-20 via a <select>, but nothing stopped a direct API
        // call from setting an out-of-range value — PayPeriodCalculator.getEffectiveCutoffDate()
        // does LocalDate.withDayOfMonth(cutoffDay), which throws DateTimeException (not a
        // clean validation error) for anything outside 1-31. Found 2026-08-21.
        if (req.getAttendanceCutoffDay() != null
                && (req.getAttendanceCutoffDay() < 1 || req.getAttendanceCutoffDay() > 28))
            return "Attendance Cutoff Day must be between 1 and 28.";

        if (req.getHrReviewDays() != null && (req.getHrReviewDays() < 0 || req.getHrReviewDays() > 2))
            return "HR Review Period must be 2 days, 1 day or none.";

        // No ordering check previously existed — an admin could save a start date after
        // the end date via the two independent date pickers, silently producing a
        // permanently-closed declaration window with no error. Found 2026-08-21.
        if (req.getTaxWindowStart() != null && req.getTaxWindowEnd() != null
                && req.getTaxWindowStart().isAfter(req.getTaxWindowEnd()))
            return "Tax declaration window start date must not be after the end date.";

        return null;
    }

    /**
     * Trim + uppercase the identifier fields in place so storage is canonical.
     * Blank stays "" (not null) — the apply helpers use patch semantics where
     * null means "no change", while "" means "clear the optional field".
     */
    private void normalizeIdentifiers(CompanySettings req) {
        if (req.getPanNumber() != null) req.setPanNumber(req.getPanNumber().trim().toUpperCase());
        if (req.getTanNumber() != null) req.setTanNumber(req.getTanNumber().trim().toUpperCase());
        if (req.getGstin() != null)     req.setGstin(req.getGstin().trim().toUpperCase());
        if (req.getCin() != null)       req.setCin(req.getCin().trim().toUpperCase());
    }

    /** Trimmed uppercase value, or null when null/blank (blank = "not provided"). */
    private static String normalizeId(String v) {
        if (v == null) return null;
        String t = v.trim().toUpperCase();
        return t.isEmpty() ? null : t;
    }
}
